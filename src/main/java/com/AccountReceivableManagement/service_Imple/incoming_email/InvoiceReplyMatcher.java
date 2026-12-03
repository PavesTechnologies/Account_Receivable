package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUpCommunication;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssue;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceDelivery;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailMatchOutcome;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceDeliveryStatus;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpCommunicationRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDeliveryRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the AR invoice an incoming email answers, strictly in this order:
 * <ol>
 *   <li>{@code In-Reply-To} = the Message-ID of a sent invoice email ({@code invoice_delivery.provider_message_id}),
 *       or of a customer follow-up email about an invoice ({@code customer_follow_up_communication.message_id});</li>
 *   <li>{@code References} containing such a Message-ID;</li>
 *   <li>thread correlation: a resolution email AR sent for an issue, or an earlier client email already matched;</li>
 *   <li>an invoice number in the subject or body - only for invoices that were actually sent.</li>
 * </ol>
 * Then (5) the sender must be an address the invoice's client is known by (the invoice's email, the client's email,
 * or a recipient the invoice was sent to). Two different invoices from the header/thread links or the text, or a
 * header link contradicted by another invoice number in the subject, is AMBIGUOUS_MATCH; nothing is guessed.
 */
@Component
public class InvoiceReplyMatcher {

    /** AR invoice numbers ("INV-" prefix); only numbers that exist are used. */
    static final Pattern INVOICE_NUMBER = Pattern.compile("\\bINV-[A-Z0-9][A-Z0-9-]{3,40}[A-Z0-9]\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MESSAGE_ID = Pattern.compile("<[^<>\\s]+>");

    private static final Set<InvoiceDeliveryStatus> DELIVERED = Set.of(
            InvoiceDeliveryStatus.SENT, InvoiceDeliveryStatus.UNCERTAIN, InvoiceDeliveryStatus.SIMULATED);

    private final InvoiceDeliveryRepository invoiceDeliveryRepository;
    private final InvoiceRepository invoiceRepository;
    private final ClientRepository clientRepository;
    private final IncomingEmailRepository incomingEmailRepository;
    private final CustomerIssueRepository customerIssueRepository;
    /** Emails sent from customer follow-ups; null where none can exist. */
    private final CustomerFollowUpCommunicationRepository communicationRepository;

    public InvoiceReplyMatcher(InvoiceDeliveryRepository invoiceDeliveryRepository, InvoiceRepository invoiceRepository,
                               ClientRepository clientRepository, IncomingEmailRepository incomingEmailRepository,
                               CustomerIssueRepository customerIssueRepository) {
        this(invoiceDeliveryRepository, invoiceRepository, clientRepository, incomingEmailRepository,
                customerIssueRepository, null);
    }

    @Autowired
    public InvoiceReplyMatcher(InvoiceDeliveryRepository invoiceDeliveryRepository, InvoiceRepository invoiceRepository,
                               ClientRepository clientRepository, IncomingEmailRepository incomingEmailRepository,
                               CustomerIssueRepository customerIssueRepository,
                               CustomerFollowUpCommunicationRepository communicationRepository) {
        this.invoiceDeliveryRepository = invoiceDeliveryRepository;
        this.invoiceRepository = invoiceRepository;
        this.clientRepository = clientRepository;
        this.incomingEmailRepository = incomingEmailRepository;
        this.customerIssueRepository = customerIssueRepository;
        this.communicationRepository = communicationRepository;
    }

    public record Match(EmailMatchOutcome outcome, UUID invoiceId, UUID clientId, String detail) {
        static Match of(EmailMatchOutcome outcome, Invoice invoice, String detail) {
            return new Match(outcome, invoice != null ? invoice.getInvoiceId() : null,
                    invoice != null ? invoice.getClientId() : null, detail);
        }
    }

    public Match match(IncomingEmail email) {
        List<String> inReplyTo = messageIds(email.getInReplyTo());
        List<String> references = messageIds(email.getReferencesHeader());

        // 1-3: header and thread links
        String method = null;
        Set<UUID> linked = invoicesByMessageIds(inReplyTo);
        if (!linked.isEmpty()) {
            method = "IN_REPLY_TO";
        } else {
            linked = invoicesByMessageIds(references);
            if (!linked.isEmpty()) {
                method = "REFERENCES";
            } else {
                List<String> thread = new ArrayList<>(inReplyTo);
                thread.addAll(references);
                linked = invoicesByThread(thread);
                if (!linked.isEmpty()) {
                    method = "THREAD";
                }
            }
        }

        // 4: invoice numbers named in the subject/body (sent invoices only)
        Set<UUID> named = invoicesByNumber(email);

        if (linked.size() > 1) {
            return new Match(EmailMatchOutcome.AMBIGUOUS_MATCH, null, null,
                    method + " links " + linked.size() + " different invoices.");
        }
        UUID invoiceId;
        if (linked.size() == 1) {
            invoiceId = linked.iterator().next();
            if (!named.isEmpty() && !named.equals(Set.of(invoiceId))) {
                return new Match(EmailMatchOutcome.AMBIGUOUS_MATCH, null, null,
                        method + " links one invoice but the email names a different invoice number.");
            }
        } else if (named.size() == 1) {
            invoiceId = named.iterator().next();
            method = "INVOICE_NUMBER";
        } else if (named.size() > 1) {
            return new Match(EmailMatchOutcome.AMBIGUOUS_MATCH, null, null,
                    "The email names " + named.size() + " different sent invoices.");
        } else {
            return new Match(EmailMatchOutcome.UNMATCHED, null, null,
                    "No reference to a sent invoice email, thread or invoice number.");
        }

        Optional<Invoice> invoice = invoiceRepository.findById(invoiceId);
        if (invoice.isEmpty()) {
            return new Match(EmailMatchOutcome.UNMATCHED, null, null, method + " points to a missing invoice.");
        }

        // 5: the sender must belong to the invoice's client
        if (!isKnownSender(invoice.get(), email.getFromAddress())) {
            return new Match(EmailMatchOutcome.INVALID_CUSTOMER_MATCH, invoice.get().getInvoiceId(),
                    invoice.get().getClientId(),
                    "Matched by " + method + ", but the sender is not a registered address of the invoice's client.");
        }
        return Match.of(EmailMatchOutcome.EXACT_MATCH, invoice.get(), "Matched by " + method + "; sender verified.");
    }

    /** Whether {@code sender} is an address this invoice's client is known by. */
    public boolean isKnownSender(Invoice invoice, String sender) {
        if (sender == null || sender.isBlank()) {
            return false;
        }
        String address = sender.trim().toLowerCase(Locale.ROOT);
        if (equalsAddress(invoice.getEmail(), address)) {
            return true;
        }
        if (invoice.getClientId() != null) {
            Optional<Client> client = clientRepository.findById(invoice.getClientId());
            if (client.isPresent() && equalsAddress(client.get().getEmail(), address)) {
                return true;
            }
        }
        return invoiceDeliveryRepository.findByInvoiceIdOrderByCreatedAtDesc(invoice.getInvoiceId()).stream()
                .anyMatch(d -> equalsAddress(d.getRecipientEmail(), address));
    }

    /** Whether the address belongs to any client AR has invoiced (decides manual review vs. unrelated). */
    public boolean isAnyKnownClientAddress(String sender) {
        if (sender == null || sender.isBlank()) {
            return false;
        }
        String address = sender.trim();
        return invoiceDeliveryRepository.existsByRecipientEmailIgnoreCase(address)
                || invoiceRepository.existsByEmailIgnoreCase(address)
                || clientRepository.existsByEmailIgnoreCase(address);
    }

    /** Whether the subject/body names any existing invoice number (an AR-related email even if unmatched). */
    public boolean mentionsInvoiceNumber(IncomingEmail email) {
        return !invoiceNumbersIn(email).isEmpty()
                && !invoiceRepository.findByInvoiceNumberIn(invoiceNumbersIn(email)).isEmpty();
    }

    private Set<UUID> invoicesByMessageIds(List<String> ids) {
        Set<UUID> invoices = new LinkedHashSet<>();
        if (ids.isEmpty()) {
            return invoices;
        }
        for (InvoiceDelivery delivery : invoiceDeliveryRepository.findByProviderMessageIdIn(ids)) {
            if (DELIVERED.contains(delivery.getStatus())) {
                invoices.add(delivery.getInvoiceId());
            }
        }
        // A customer follow-up email about an invoice: the reply names its Message-ID, which proves it was sent.
        if (communicationRepository != null) {
            for (CustomerFollowUpCommunication sent : communicationRepository.findByMessageIdIn(ids)) {
                if (sent.getInvoiceId() != null) {
                    invoices.add(sent.getInvoiceId());
                }
            }
        }
        return invoices;
    }

    private Set<UUID> invoicesByThread(List<String> ids) {
        Set<UUID> invoices = new LinkedHashSet<>();
        if (ids.isEmpty()) {
            return invoices;
        }
        for (CustomerIssue issue : customerIssueRepository.findByResponseMessageIdIn(ids)) {
            invoices.add(issue.getInvoiceId());
        }
        for (IncomingEmail earlier : incomingEmailRepository.findByMessageIdInAndMatchedInvoiceIdIsNotNull(ids)) {
            if (earlier.getMatchOutcome() == EmailMatchOutcome.EXACT_MATCH) {
                invoices.add(earlier.getMatchedInvoiceId());
            }
        }
        return invoices;
    }

    private Set<UUID> invoicesByNumber(IncomingEmail email) {
        Set<String> numbers = invoiceNumbersIn(email);
        Set<UUID> invoices = new LinkedHashSet<>();
        if (numbers.isEmpty()) {
            return invoices;
        }
        for (Invoice invoice : invoiceRepository.findByInvoiceNumberIn(numbers)) {
            boolean sent = invoiceDeliveryRepository.existsByInvoiceIdAndStatusIn(invoice.getInvoiceId(), DELIVERED);
            if (sent) {
                invoices.add(invoice.getInvoiceId());
            }
        }
        return invoices;
    }

    static Set<String> invoiceNumbersIn(IncomingEmail email) {
        Set<String> numbers = new LinkedHashSet<>();
        String own = email.getBodyText() != null ? ReplyClassifier.stripQuoted(email.getBodyText())
                : ReplyClassifier.htmlToText(email.getBodyHtml());
        for (String source : new String[]{email.getSubject(), own}) {
            if (source == null) {
                continue;
            }
            Matcher matcher = INVOICE_NUMBER.matcher(source);
            while (matcher.find()) {
                numbers.add(matcher.group().toUpperCase(Locale.ROOT));
            }
        }
        return numbers;
    }

    static List<String> messageIds(String header) {
        List<String> ids = new ArrayList<>();
        if (header == null) {
            return ids;
        }
        Matcher matcher = MESSAGE_ID.matcher(header);
        while (matcher.find()) {
            ids.add(matcher.group());
        }
        return ids;
    }

    private static boolean equalsAddress(String candidate, String address) {
        return candidate != null && Objects.equals(candidate.trim().toLowerCase(Locale.ROOT), address);
    }
}
