package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUp;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUpCommunication;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUpEvent;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpEmailStatus;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpEventType;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpCommunicationRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpEventRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDeliveryRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.email.EmailDeliveryException;
import com.AccountReceivableManagement.service_interface.email.EmailService;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Customer emails sent from a customer follow-up through the existing SMTP {@link EmailService} - only on an explicit
 * request by Finance (FE/FM, {@link FinancialAction#CUSTOMER_COMMUNICATION}), never automatically.
 * <p>
 * <b>Sending</b>: (1) in one transaction, with the follow-up row locked, the request is validated (open follow-up,
 * registered customer email, CC limited to addresses registered for the customer, idempotency) and the email is
 * recorded as SENDING with a Message-ID generated in advance; (2) the SMTP call is made outside any transaction;
 * (3) the outcome is recorded (SENT/SIMULATED, or FAILED - retried with the same idempotency key on the same record).
 * Because the Message-ID is committed before the SMTP call, a customer reply can be matched even if step 3 is lost.
 * <p>
 * <b>Never</b>: completes or reschedules the follow-up, changes a payment commitment, creates a payment or touches any
 * balance, ledger or aging figure. Customer replies arrive through the existing IMAP processing and are handled on the
 * Email Response page; they are only related to the follow-up email (see {@code FollowUpReplyLinker}).
 */
@Slf4j
@Service
public class FollowUpEmailService {

    private static final Set<FollowUpStatus> SENDABLE = EnumSet.of(FollowUpStatus.PENDING, FollowUpStatus.IN_PROGRESS);
    /** Without an idempotency key, the identical email to the same customer is refused for this long (double clicks). */
    static final Duration DUPLICATE_WINDOW = Duration.ofMinutes(2);
    private static final int MAX_CC = 10;
    static final String DELIVERY_STATUS = "UNKNOWN";

    private final CustomerFollowUpRepository followUpRepository;
    private final CustomerFollowUpEventRepository eventRepository;
    private final CustomerFollowUpCommunicationRepository communicationRepository;
    private final ClientRepository clientRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceDeliveryRepository deliveryRepository;
    private final ReceivableRepository receivableRepository;
    private final PaymentPromiseService promiseService;
    private final IncomingEmailRepository incomingEmailRepository;
    private final EmailService emailService;
    private final FinancialActionAuthorizer authorizer;
    private final TransactionTemplate tx;
    private final Clock clock;

    @Autowired
    public FollowUpEmailService(CustomerFollowUpRepository followUpRepository,
                                CustomerFollowUpEventRepository eventRepository,
                                CustomerFollowUpCommunicationRepository communicationRepository,
                                ClientRepository clientRepository, InvoiceRepository invoiceRepository,
                                InvoiceDeliveryRepository deliveryRepository, ReceivableRepository receivableRepository,
                                PaymentPromiseService promiseService, IncomingEmailRepository incomingEmailRepository,
                                EmailService emailService, FinancialActionAuthorizer authorizer,
                                PlatformTransactionManager transactionManager) {
        this(followUpRepository, eventRepository, communicationRepository, clientRepository, invoiceRepository,
                deliveryRepository, receivableRepository, promiseService, incomingEmailRepository, emailService,
                authorizer, transactionManager, Clock.systemDefaultZone());
    }

    public FollowUpEmailService(CustomerFollowUpRepository followUpRepository,
                                CustomerFollowUpEventRepository eventRepository,
                                CustomerFollowUpCommunicationRepository communicationRepository,
                                ClientRepository clientRepository, InvoiceRepository invoiceRepository,
                                InvoiceDeliveryRepository deliveryRepository, ReceivableRepository receivableRepository,
                                PaymentPromiseService promiseService, IncomingEmailRepository incomingEmailRepository,
                                EmailService emailService, FinancialActionAuthorizer authorizer,
                                PlatformTransactionManager transactionManager, Clock clock) {
        this.followUpRepository = followUpRepository;
        this.eventRepository = eventRepository;
        this.communicationRepository = communicationRepository;
        this.clientRepository = clientRepository;
        this.invoiceRepository = invoiceRepository;
        this.deliveryRepository = deliveryRepository;
        this.receivableRepository = receivableRepository;
        this.promiseService = promiseService;
        this.incomingEmailRepository = incomingEmailRepository;
        this.emailService = emailService;
        this.authorizer = authorizer;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    // ================================================================ compose

    /** Composer data from persisted records only; never sends anything. */
    public CollectionsDtos.EmailContext context(UUID followUpId) {
        return tx.execute(s -> {
            CustomerFollowUp f = followUpRepository.findById(followUpId)
                    .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Follow-up not found."));
            Client client = clientRepository.findById(f.getClientId()).orElse(null);
            String email = client != null ? validAddress(client.getEmail()) : null;
            Invoice invoice = f.getInvoiceId() != null ? invoiceRepository.findById(f.getInvoiceId()).orElse(null) : null;
            Receivable receivable = invoice != null ? receivableRepository.findByInvoiceId(invoice.getInvoiceId()).orElse(null) : null;
            CollectionsDtos.PromiseDetail promise = f.getPaymentPromiseId() != null
                    ? promiseService.detail(f.getPaymentPromiseId()) : null;

            String cannotSend = !SENDABLE.contains(f.getStatus()) ? "The follow-up is " + f.getStatus() + "."
                    : email == null ? "The customer has no valid registered email address." : null;
            String currency = receivable != null ? receivable.getCurrencyCode()
                    : invoice != null ? invoice.getCurrencyCode() : null;
            BigDecimal outstanding = receivable != null ? receivable.getOutstandingBalance() : null;
            String customerName = client != null ? client.getClientName() : f.getClientName();
            return new CollectionsDtos.EmailContext(f.getCustomerFollowUpId(), f.getStatus(), cannotSend == null,
                    cannotSend, f.getClientId(), customerName, email, f.getInvoiceId(), f.getInvoiceNumber(), currency,
                    invoice != null ? invoice.getGrandTotal() : null, outstanding,
                    invoice != null ? invoice.getDueDate() : null, f.getPaymentPromiseId(),
                    promise != null ? promise.promise().status() : null,
                    promise != null ? promise.installments() : List.of(), f.getSubject(), f.getNotes(),
                    allowedCc(email, invoice), suggestedSubject(f), suggestedBody(customerName, f, currency,
                    outstanding, invoice, promise));
        });
    }

    // ================================================================ send

    /**
     * Sends the email Finance composed. Returns the recorded communication with its sending outcome - an SMTP
     * rejection is returned as FAILED (with a reason), never reported as sent.
     */
    public CollectionsDtos.CommunicationView send(UUID followUpId, CollectionsDtos.SendEmailRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION);
        String subject = subject(request.subject());
        String body = body(request.body());
        if (request.attachmentIds() != null && !request.attachmentIds().isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("Attachments are not supported for follow-up emails.");
        }
        String key = blank(request.idempotencyKey());

        Prepared prepared = tx.execute(s -> prepare(followUpId, subject, body, request.cc(), key, actor));
        if (prepared.sendNow()) {
            deliver(prepared, subject, body, actor);
        }
        return tx.execute(s -> view(communicationRepository.findById(prepared.communicationId()).orElseThrow()));
    }

    private record Prepared(UUID communicationId, UUID followUpId, String messageId, String recipient,
                            List<String> cc, boolean sendNow) {
    }

    private Prepared prepare(UUID followUpId, String subject, String body, List<String> requestedCc, String key,
                             Actor actor) {
        CustomerFollowUp f = followUpRepository.findByIdForUpdate(followUpId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Follow-up not found."));
        if (f.getCategory() == com.AccountReceivableManagement.entity_enums.collections.FollowUpCategory.TDS_ACCEPTANCE_REVIEW) {
            // the customer is not chased while Finance reviews its TDS claim (no reminder for the claimed amount)
            throw new GlobalExceptionHandler.ValidationException("This is an internal Finance task (review of a customer "
                    + "TDS claim); no customer email is sent from it. Accept or reject the claim instead.");
        }

        // Idempotent replay: the first result, re-attempted only if that attempt FAILED.
        CustomerFollowUpCommunication previous = key != null ? communicationRepository.findByIdempotencyKey(key).orElse(null) : null;
        if (previous != null) {
            if (!previous.getCustomerFollowUpId().equals(followUpId)
                    || !previous.getSubject().equals(subject) || !previous.getBody().equals(body)) {
                throw new GlobalExceptionHandler.DuplicateResourceException(
                        "This idempotency key was already used for a different email.");
            }
            if (previous.getSendingStatus() != FollowUpEmailStatus.FAILED) {
                return new Prepared(previous.getCustomerFollowUpCommunicationId(), followUpId, previous.getMessageId(),
                        previous.getRecipientEmail(), splitCc(previous.getCcAddresses()), false);
            }
        }

        if (!SENDABLE.contains(f.getStatus())) {
            throw new GlobalExceptionHandler.ValidationException("An email can only be sent from a PENDING or "
                    + "IN_PROGRESS follow-up (this one is " + f.getStatus() + ").");
        }
        Client client = clientRepository.findById(f.getClientId())
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("The follow-up's customer no longer exists."));
        String recipient = validAddress(client.getEmail());
        if (recipient == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The customer has no valid registered email address; update the customer record first.");
        }
        Invoice invoice = null;
        if (f.getInvoiceId() != null) {
            invoice = invoiceRepository.findById(f.getInvoiceId())
                    .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("The follow-up's invoice no longer exists."));
            if (!f.getClientId().equals(invoice.getClientId())) {
                throw new GlobalExceptionHandler.ValidationException("The follow-up's invoice belongs to another customer.");
            }
        }
        if (f.getPaymentPromiseId() != null && !f.getClientId().equals(promiseService.customerOf(f.getPaymentPromiseId()))) {
            throw new GlobalExceptionHandler.ValidationException("The follow-up's payment commitment belongs to another customer.");
        }
        List<String> cc = cc(requestedCc, recipient, invoice);

        LocalDateTime now = LocalDateTime.now(clock);
        CustomerFollowUpCommunication c;
        if (previous != null) {
            c = previous; // FAILED retry: same record, same Message-ID (the provider never accepted it)
            c.setAttempts(c.getAttempts() + 1);
            c.setRecipientEmail(recipient);
            c.setCcAddresses(cc.isEmpty() ? null : String.join(",", cc));
            c.setFailureReason(null);
        } else {
            refuseDuplicate(followUpId, subject, body, now);
            c = CustomerFollowUpCommunication.builder()
                    .customerFollowUpId(followUpId)
                    .clientId(f.getClientId())
                    .clientName(client.getClientName())
                    .invoiceId(f.getInvoiceId())
                    .invoiceNumber(f.getInvoiceNumber())
                    .paymentPromiseId(f.getPaymentPromiseId())
                    .recipientEmail(recipient)
                    .ccAddresses(cc.isEmpty() ? null : String.join(",", cc))
                    .subject(subject)
                    .body(body)
                    .messageId(emailService.newMessageId())
                    .attempts(1)
                    .idempotencyKey(key)
                    .requestedBy(actor.label())
                    .requestedByUserId(actor.userId())
                    .build();
        }
        c.setSendingStatus(FollowUpEmailStatus.SENDING);
        c.setLastAttemptAt(now);
        c = communicationRepository.saveAndFlush(c);
        event(followUpId, FollowUpEventType.EMAIL_SEND_REQUESTED, "To " + recipient
                + (cc.isEmpty() ? "" : " (cc " + cc.size() + ")") + ", subject \"" + subject + "\", attempt "
                + c.getAttempts() + ", Message-ID " + c.getMessageId(), actor);
        return new Prepared(c.getCustomerFollowUpCommunicationId(), followUpId, c.getMessageId(), recipient, cc, true);
    }

    /** The SMTP call (outside any transaction), then the outcome in its own transaction. */
    private void deliver(Prepared p, String subject, String body, Actor actor) {
        try {
            String sentId = emailService.sendMessage(p.messageId(), p.recipient(), p.cc(), subject, body);
            boolean simulated = emailService.isSimulated();
            tx.executeWithoutResult(s -> {
                CustomerFollowUpCommunication c = communicationRepository.findById(p.communicationId()).orElseThrow();
                if (sentId != null && !sentId.equals(c.getMessageId())) {
                    log.warn("[FollowUpEmail] provider used a different Message-ID for communication {}", p.communicationId());
                    c.setMessageId(sentId);
                }
                c.setSendingStatus(simulated ? FollowUpEmailStatus.SIMULATED : FollowUpEmailStatus.SENT);
                c.setSentAt(LocalDateTime.now(clock));
                c.setFailureReason(null);
                communicationRepository.save(c);
                event(p.followUpId(), FollowUpEventType.EMAIL_SENT, simulated
                        ? "SIMULATED (local-demo): nothing left the machine. Message-ID " + c.getMessageId()
                        : "Accepted by the mail provider (inbox delivery is not confirmed). Message-ID " + c.getMessageId(),
                        actor);
            });
        } catch (EmailDeliveryException | UnsupportedOperationException ex) {
            log.warn("[FollowUpEmail] communication {} of follow-up {} was not sent: {}", p.communicationId(),
                    p.followUpId(), ex.getClass().getSimpleName());
            tx.executeWithoutResult(s -> {
                CustomerFollowUpCommunication c = communicationRepository.findById(p.communicationId()).orElseThrow();
                c.setSendingStatus(FollowUpEmailStatus.FAILED);
                c.setFailureReason("The mail provider did not accept the email; it can be sent again with the same "
                        + "idempotency key.");
                communicationRepository.save(c);
                event(p.followUpId(), FollowUpEventType.EMAIL_SEND_FAILED, "Not sent (" + ex.getClass().getSimpleName()
                        + "), attempt " + c.getAttempts() + ".", actor);
            });
        }
    }

    // ================================================================ history

    /** Every email sent from the follow-up (newest first) with the customer replies linked to it. */
    public List<CollectionsDtos.CommunicationView> communications(UUID followUpId) {
        return tx.execute(s -> {
            if (!followUpRepository.existsById(followUpId)) {
                throw new GlobalExceptionHandler.ResourceNotFoundException("Follow-up not found.");
            }
            List<CustomerFollowUpCommunication> sent = communicationRepository.findByCustomerFollowUpIdOrderByCreatedAtDesc(followUpId);
            Map<UUID, List<IncomingEmail>> replies = sent.isEmpty() ? Map.of()
                    : incomingEmailRepository.findByRelatedFollowUpCommunicationIdInOrderByReceivedAtAsc(
                            sent.stream().map(CustomerFollowUpCommunication::getCustomerFollowUpCommunicationId).toList())
                    .stream().collect(Collectors.groupingBy(IncomingEmail::getRelatedFollowUpCommunicationId,
                            LinkedHashMap::new, Collectors.toList()));
            return sent.stream().map(c -> view(c, replies.getOrDefault(c.getCustomerFollowUpCommunicationId(), List.of())))
                    .toList();
        });
    }

    private CollectionsDtos.CommunicationView view(CustomerFollowUpCommunication c) {
        return view(c, incomingEmailRepository.findByRelatedFollowUpCommunicationIdInOrderByReceivedAtAsc(
                List.of(c.getCustomerFollowUpCommunicationId())));
    }

    private static CollectionsDtos.CommunicationView view(CustomerFollowUpCommunication c, List<IncomingEmail> replies) {
        return new CollectionsDtos.CommunicationView(c.getCustomerFollowUpCommunicationId(), c.getCustomerFollowUpId(),
                c.getClientId(), c.getClientName(), c.getInvoiceId(), c.getInvoiceNumber(), c.getPaymentPromiseId(),
                c.getMessageId(), c.getMessageId(), c.getRecipientEmail(), splitCc(c.getCcAddresses()), c.getSubject(),
                c.getBody(), c.getSendingStatus().name(), DELIVERY_STATUS, c.getFailureReason(),
                c.getAttempts() != null ? c.getAttempts() : 0, c.getRequestedBy(), c.getCreatedAt(),
                c.getLastAttemptAt(), c.getSentAt(),
                replies.stream().map(IncomingEmail::getIncomingEmailId).toList(),
                replies.stream().map(r -> new CollectionsDtos.ReplyView(r.getIncomingEmailId(), r.getFromAddress(),
                        r.getSubject(), r.getReceivedAt(),
                        r.getProcessingStatus() != null ? r.getProcessingStatus().name() : null,
                        r.getClassification() != null ? r.getClassification().name() : null)).toList());
    }

    // ================================================================ validation

    private void refuseDuplicate(UUID followUpId, String subject, String body, LocalDateTime now) {
        LocalDateTime since = now.minus(DUPLICATE_WINDOW);
        boolean recent = communicationRepository.findByCustomerFollowUpIdOrderByCreatedAtDesc(followUpId).stream()
                .anyMatch(c -> c.getSendingStatus() != FollowUpEmailStatus.FAILED
                        && c.getLastAttemptAt() != null && c.getLastAttemptAt().isAfter(since)
                        && c.getSubject().equals(subject) && c.getBody().equals(body));
        if (recent) {
            throw new GlobalExceptionHandler.DuplicateResourceException("The same email was sent from this follow-up "
                    + "less than " + DUPLICATE_WINDOW.toMinutes() + " minutes ago.");
        }
    }

    /** CC: only addresses already registered for this customer's invoice (invoice email, invoice recipients). */
    private List<String> cc(List<String> requested, String recipient, Invoice invoice) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        if (requested.size() > MAX_CC) {
            throw new GlobalExceptionHandler.ValidationException("At most " + MAX_CC + " CC addresses are allowed.");
        }
        Set<String> allowed = allowedCc(recipient, invoice).stream()
                .map(a -> a.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        Set<String> result = new LinkedHashSet<>();
        for (String raw : requested) {
            String address = validAddress(raw);
            if (address == null) {
                throw new GlobalExceptionHandler.ValidationException("CC address '" + raw + "' is not a valid email address.");
            }
            if (address.equalsIgnoreCase(recipient)) {
                continue;
            }
            if (!allowed.contains(address.toLowerCase(Locale.ROOT))) {
                throw new GlobalExceptionHandler.ValidationException("CC address " + address
                        + " is not registered for this customer.");
            }
            result.add(address);
        }
        return new ArrayList<>(result);
    }

    private List<String> allowedCc(String recipient, Invoice invoice) {
        Map<String, String> allowed = new LinkedHashMap<>(); // lower-case -> as registered
        if (invoice != null) {
            List<String> candidates = new ArrayList<>();
            candidates.add(invoice.getEmail());
            deliveryRepository.findByInvoiceIdOrderByCreatedAtDesc(invoice.getInvoiceId())
                    .forEach(d -> candidates.add(d.getRecipientEmail()));
            for (String candidate : candidates) {
                String address = validAddress(candidate);
                if (address != null && !address.equalsIgnoreCase(recipient)) {
                    allowed.putIfAbsent(address.toLowerCase(Locale.ROOT), address);
                }
            }
        }
        return new ArrayList<>(allowed.values());
    }

    /** One syntactically valid address (no display name, no list), trimmed; null otherwise. */
    static String validAddress(String raw) {
        if (raw == null || raw.isBlank() || raw.contains(",") || raw.contains(";")) {
            return null;
        }
        try {
            InternetAddress address = new InternetAddress(raw.trim(), true);
            address.validate();
            return address.getPersonal() == null ? address.getAddress() : null;
        } catch (AddressException ex) {
            return null;
        }
    }

    static String subject(String raw) {
        String s = blank(raw);
        if (s == null) {
            throw new GlobalExceptionHandler.ValidationException("The subject is required.");
        }
        if (s.chars().anyMatch(Character::isISOControl)) {
            throw new GlobalExceptionHandler.ValidationException("The subject must be a single line of text.");
        }
        if (s.length() > 255) {
            throw new GlobalExceptionHandler.ValidationException("The subject may have at most 255 characters.");
        }
        return s;
    }

    static String body(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new GlobalExceptionHandler.ValidationException("The message is required.");
        }
        if (raw.chars().anyMatch(ch -> Character.isISOControl(ch) && ch != '\n' && ch != '\r' && ch != '\t')) {
            throw new GlobalExceptionHandler.ValidationException("The message contains control characters.");
        }
        if (raw.length() > 20000) {
            throw new GlobalExceptionHandler.ValidationException("The message may have at most 20000 characters.");
        }
        return raw.strip();
    }

    // ================================================================ suggestions (editable by Finance)

    private static String suggestedSubject(CustomerFollowUp f) {
        return f.getInvoiceNumber() != null ? "Payment follow-up - Invoice " + f.getInvoiceNumber()
                : "Payment follow-up - " + f.getSubject();
    }

    private static String suggestedBody(String customerName, CustomerFollowUp f, String currency,
                                        BigDecimal outstanding, Invoice invoice,
                                        CollectionsDtos.PromiseDetail promise) {
        StringBuilder b = new StringBuilder("Dear ").append(customerName != null ? customerName : "Customer").append(",\n\n");
        if (invoice != null) {
            b.append("We are following up regarding invoice ").append(invoice.getInvoiceNumber());
            if (invoice.getDueDate() != null) {
                b.append(" (due ").append(invoice.getDueDate()).append(')');
            }
            b.append('.');
            if (outstanding != null && currency != null) {
                b.append(" Our records show an outstanding balance of ").append(currency).append(' ')
                        .append(outstanding.toPlainString()).append('.');
            }
            b.append("\n\n");
        } else {
            b.append("We are following up regarding: ").append(f.getSubject()).append(".\n\n");
        }
        if (promise != null) {
            List<CollectionsDtos.InstallmentView> open = promise.installments().stream()
                    .filter(i -> i.remainingAmount() != null && i.remainingAmount().signum() > 0).toList();
            if (!open.isEmpty()) {
                b.append("As agreed, the following payment(s) are scheduled:\n");
                open.forEach(i -> b.append("  - ").append(i.promisedDate()).append(": ")
                        .append(promise.promise().currency()).append(' ').append(i.remainingAmount().toPlainString())
                        .append('\n'));
                b.append('\n');
            }
        }
        b.append("Kindly confirm the payment status and share the transaction reference if the payment has already "
                + "been made.\n\nRegards,\nFinance Team");
        return b.toString();
    }

    // ================================================================ helpers

    private void event(UUID followUpId, FollowUpEventType type, String note, Actor actor) {
        eventRepository.save(CustomerFollowUpEvent.builder().customerFollowUpId(followUpId).eventType(type)
                .note(note != null && note.length() > 4000 ? note.substring(0, 4000) : note)
                .actorUserId(actor.userId()).actorName(actor.label()).build());
    }

    private static List<String> splitCc(String cc) {
        return cc == null || cc.isBlank() ? List.of()
                : Arrays.stream(cc.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
