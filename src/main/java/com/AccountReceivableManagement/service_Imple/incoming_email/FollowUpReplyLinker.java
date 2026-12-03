package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.entity.collections.CustomerFollowUpCommunication;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUpEvent;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpEventType;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpCommunicationRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpEventRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Relates an incoming email to the customer follow-up email it answers - a relationship only, made during the
 * existing IMAP processing. Strictly: (1) {@code In-Reply-To}, else (2) {@code References}, naming the Message-ID of a
 * follow-up email, else (3) an earlier incoming email of the same thread that was already linked. Exactly one follow-up
 * email must be named (several = ambiguous, not linked), and the sender must be a registered address of that customer
 * (the recipient or CC of the follow-up email, the customer's email, or an address the invoice is known by); otherwise
 * nothing is linked and the email follows the existing manual review. Subject lines are never used.
 * <p>
 * The link never changes the classification, never creates a payment and never touches a promise or a balance. It
 * records REPLY_RECEIVED in the follow-up history; the reply itself is handled on the Email Response page.
 */
@Component
@RequiredArgsConstructor
public class FollowUpReplyLinker {

    private final CustomerFollowUpCommunicationRepository communicationRepository;
    private final CustomerFollowUpEventRepository followUpEventRepository;
    private final IncomingEmailRepository incomingEmailRepository;
    private final ClientRepository clientRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceReplyMatcher matcher;

    /**
     * Links the email when it can be done reliably (setting {@code relatedFollowUpCommunicationId}, saved with the
     * email by the caller's transaction). Returns a short explanation for the match detail, or null when the email
     * refers to no follow-up email at all. Idempotent: an email already linked is left as it is.
     */
    public String link(IncomingEmail email) {
        if (email.getRelatedFollowUpCommunicationId() != null) {
            return null;
        }
        List<String> inReplyTo = InvoiceReplyMatcher.messageIds(email.getInReplyTo());
        List<String> references = InvoiceReplyMatcher.messageIds(email.getReferencesHeader());

        String method = "IN_REPLY_TO";
        Map<UUID, CustomerFollowUpCommunication> found = byMessageIds(inReplyTo);
        if (found.isEmpty()) {
            method = "REFERENCES";
            found = byMessageIds(references);
        }
        if (found.isEmpty()) {
            method = "THREAD";
            List<String> thread = new ArrayList<>(inReplyTo);
            thread.addAll(references);
            found = byEarlierReplies(thread);
        }
        if (found.isEmpty()) {
            return null;
        }
        if (found.size() > 1) {
            return "Follow-up: the email refers to " + found.size() + " different follow-up emails; not linked.";
        }
        CustomerFollowUpCommunication sent = found.values().iterator().next();
        if (!isRegisteredSender(sent, email.getFromAddress())) {
            return "Follow-up: replies to a follow-up email (" + method + "), but the sender is not a registered "
                    + "address of the customer; not linked.";
        }
        email.setRelatedFollowUpCommunicationId(sent.getCustomerFollowUpCommunicationId());
        followUpEventRepository.save(CustomerFollowUpEvent.builder()
                .customerFollowUpId(sent.getCustomerFollowUpId())
                .eventType(FollowUpEventType.REPLY_RECEIVED)
                .note("Customer reply received (incoming email " + email.getIncomingEmailId() + ") to the email "
                        + sent.getMessageId() + "; review it on the Email Response page.")
                .actorName("SYSTEM")
                .build());
        return "Follow-up: reply to follow-up email (" + method + "); sender verified.";
    }

    private Map<UUID, CustomerFollowUpCommunication> byMessageIds(List<String> ids) {
        Map<UUID, CustomerFollowUpCommunication> found = new LinkedHashMap<>();
        if (!ids.isEmpty()) {
            communicationRepository.findByMessageIdIn(ids)
                    .forEach(c -> found.put(c.getCustomerFollowUpCommunicationId(), c));
        }
        return found;
    }

    private Map<UUID, CustomerFollowUpCommunication> byEarlierReplies(List<String> ids) {
        Map<UUID, CustomerFollowUpCommunication> found = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return found;
        }
        for (IncomingEmail earlier : incomingEmailRepository.findByMessageIdInAndRelatedFollowUpCommunicationIdIsNotNull(ids)) {
            communicationRepository.findById(earlier.getRelatedFollowUpCommunicationId())
                    .ifPresent(c -> found.put(c.getCustomerFollowUpCommunicationId(), c));
        }
        return found;
    }

    /** Whether the sender is an address this customer is registered under. */
    boolean isRegisteredSender(CustomerFollowUpCommunication sent, String sender) {
        if (sender == null || sender.isBlank()) {
            return false;
        }
        String address = normalize(sender);
        if (address.equals(normalize(sent.getRecipientEmail()))) {
            return true;
        }
        if (sent.getCcAddresses() != null && Arrays.stream(sent.getCcAddresses().split(","))
                .map(FollowUpReplyLinker::normalize).anyMatch(address::equals)) {
            return true;
        }
        if (clientRepository.findById(sent.getClientId())
                .map(c -> address.equals(normalize(c.getEmail()))).orElse(false)) {
            return true;
        }
        return sent.getInvoiceId() != null && invoiceRepository.findById(sent.getInvoiceId())
                .filter(i -> Objects.equals(i.getClientId(), sent.getClientId()))
                .map(i -> matcher.isKnownSender(i, sender)).orElse(false);
    }

    private static String normalize(String address) {
        return address == null ? "" : address.trim().toLowerCase(Locale.ROOT);
    }
}
