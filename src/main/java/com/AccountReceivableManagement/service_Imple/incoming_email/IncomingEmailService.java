package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmailAttachment;
import com.AccountReceivableManagement.entity.incoming_email.MailboxSyncState;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailMatchOutcome;
import com.AccountReceivableManagement.entity_enums.incoming_email.IgnoreReason;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceDeliveryStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.incoming_email.MailboxSyncStateRepository;
import com.AccountReceivableManagement.repo.incoming_email.PaymentConfirmationRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDeliveryRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Finance-facing operations on incoming client emails: monitoring, browsing, attachments, retry and manual review. */
@Slf4j
@Service
@RequiredArgsConstructor
public class IncomingEmailService {

    private static final int MAX_LIMIT = 200;
    private static final Set<InvoiceDeliveryStatus> DELIVERED = Set.of(
            InvoiceDeliveryStatus.SENT, InvoiceDeliveryStatus.UNCERTAIN, InvoiceDeliveryStatus.SIMULATED);

    private final ImapProperties properties;
    private final ImapMailboxClient mailboxClient;
    private final MailboxPollingService pollingService;
    private final MailboxSyncStateRepository syncStateRepository;
    private final IncomingEmailRepository incomingEmailRepository;
    private final IncomingEmailAttachmentRepository attachmentRepository;
    private final PaymentConfirmationRepository paymentConfirmationRepository;
    private final CustomerIssueRepository customerIssueRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceDeliveryRepository invoiceDeliveryRepository;
    private final IncomingEmailProcessor processor;
    private final InvoiceReplyMatcher matcher;
    private final IncomingEmailViews views;
    private final FinancialActionAuthorizer authorizer;

    /** A file served through an authenticated endpoint. */
    public record StoredFile(String fileName, String contentType, byte[] content) {
    }

    // ------------------------------------------------------------------ monitoring

    @Transactional(readOnly = true)
    public IncomingEmailDtos.MailboxStatus status() {
        MailboxSyncState state = properties.isConfigured()
                ? syncStateRepository.findByMailboxAndFolder(properties.mailboxIdentity(), properties.getFolder())
                .orElse(null)
                : null;
        Map<IncomingEmailStatus, Long> counts = new EnumMap<>(IncomingEmailStatus.class);
        for (IncomingEmailStatus status : IncomingEmailStatus.values()) {
            counts.put(status, incomingEmailRepository.countByProcessingStatus(status));
        }
        return new IncomingEmailDtos.MailboxStatus(properties.isEnabled(), properties.isConfigured(),
                properties.getFolder(),
                state != null ? state.getLastSyncStartedAt() : null,
                state != null ? state.getLastSuccessfulSyncAt() : null,
                state != null ? state.getLastErrorAt() : null,
                state != null ? state.getLastError() : null,
                counts);
    }

    public IncomingEmailDtos.ConnectionTest testConnection() {
        ImapMailboxClient.ConnectionCheck check = mailboxClient.testConnection();
        return new IncomingEmailDtos.ConnectionTest(check.connected(), check.messageCount(), check.error());
    }

    public IncomingEmailDtos.SyncResult syncNow() {
        MailboxPollingService.PollSummary summary = pollingService.pollNow();
        return new IncomingEmailDtos.SyncResult(summary.ran(), summary.message(), summary.stored(),
                summary.processed(), summary.failed());
    }

    // ------------------------------------------------------------------ browsing

    @Transactional(readOnly = true)
    public List<IncomingEmailDtos.IncomingEmailSummary> list(IncomingEmailStatus status,
                                                             EmailClassification classification, UUID invoiceId,
                                                             boolean includeIgnored, int limit) {
        return incomingEmailRepository.search(status, classification, invoiceId,
                        includeIgnored || status == IncomingEmailStatus.IGNORED,
                        PageRequest.of(0, Math.max(1, Math.min(limit, MAX_LIMIT))))
                .stream().map(views::summary).toList();
    }

    @Transactional(readOnly = true)
    public IncomingEmailDtos.IncomingEmailDetail detail(UUID id) {
        IncomingEmail e = load(id);
        UUID confirmationId = paymentConfirmationRepository.findByIncomingEmailId(id)
                .map(p -> p.getPaymentConfirmationId()).orElse(null);
        UUID issueId = customerIssueRepository.findByIncomingEmailId(id)
                .map(i -> i.getCustomerIssueId()).orElse(null);
        String text = e.getBodyText() != null ? e.getBodyText() : ReplyClassifier.htmlToText(e.getBodyHtml());
        return new IncomingEmailDtos.IncomingEmailDetail(e.getIncomingEmailId(), e.getFromAddress(), e.getFromName(),
                e.getToAddresses(), e.getCcAddresses(), e.getSubject(), e.getReceivedAt(), text,
                e.getBodyHtml() != null, Boolean.TRUE.equals(e.getBodyTruncated()), e.getProcessingStatus(),
                e.getIgnoreReason(), e.getMatchOutcome(), e.getMatchDetail(), e.getClassification(),
                e.getClassificationReason(), e.getClassifiedBy(), e.getProcessingAttempts(), e.getProcessingError(),
                e.getProcessedAt(), views.invoiceRef(e.getMatchedInvoiceId()), views.attachments(id, false),
                confirmationId, issueId, views.followUpReply(e));
    }

    /** Authenticated download of an accepted attachment; every download is recorded. */
    @Transactional
    public StoredFile downloadAttachment(UUID emailId, UUID attachmentId) {
        IncomingEmailAttachment a = attachmentRepository
                .findByIncomingEmailAttachmentIdAndIncomingEmailId(attachmentId, emailId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Attachment not found."));
        if (!Boolean.TRUE.equals(a.getAccepted()) || a.getContent() == null) {
            throw new GlobalExceptionHandler.ValidationException("This attachment was not accepted and is not stored.");
        }
        Actor actor = authorizer.currentActor();
        a.setDownloadCount((a.getDownloadCount() != null ? a.getDownloadCount() : 0) + 1);
        a.setLastDownloadedAt(LocalDateTime.now());
        a.setLastDownloadedBy(actor.label());
        attachmentRepository.save(a);
        log.info("[IncomingEmail] attachment {} of email {} downloaded by user {}", attachmentId, emailId, actor.userId());
        return new StoredFile(a.getOriginalFileName(), a.getContentType(), a.getContent());
    }

    // ------------------------------------------------------------------ retry and manual review

    /** Processes a FAILED email again now (also after its automatic attempts are used up). */
    public IncomingEmailDtos.IncomingEmailDetail retry(UUID id) {
        IncomingEmail e = load(id);
        if (e.getProcessingStatus() != IncomingEmailStatus.FAILED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only FAILED emails can be retried; this one is " + e.getProcessingStatus() + ".");
        }
        if (processor.process(id) == null) {
            throw new GlobalExceptionHandler.DuplicateResourceException("The email is being processed right now.");
        }
        return detail(id);
    }

    /**
     * Finance's decision on an email in MANUAL_REVIEW or FAILED: dismiss it as not an AR reply, or confirm the
     * invoice and classification - which creates the payment confirmation or customer issue. Allowed only while the
     * email has no business record.
     */
    @Transactional
    public IncomingEmailDtos.IncomingEmailDetail review(UUID id, IncomingEmailDtos.ReviewRequest request) {
        IncomingEmail e = load(id);
        if (e.getProcessingStatus() != IncomingEmailStatus.MANUAL_REVIEW
                && e.getProcessingStatus() != IncomingEmailStatus.FAILED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only emails in manual review (or failed) can be reviewed; this one is " + e.getProcessingStatus() + ".");
        }
        if (paymentConfirmationRepository.existsByIncomingEmailId(id) || customerIssueRepository.existsByIncomingEmailId(id)) {
            throw new GlobalExceptionHandler.ValidationException("This email already has a payment confirmation or issue.");
        }
        Actor actor = authorizer.currentActor();

        if (request.dismiss()) {
            e.setProcessingStatus(IncomingEmailStatus.IGNORED);
            e.setIgnoreReason(IgnoreReason.UNRELATED);
            e.setClassifiedBy(actor.label());
            e.setClassifiedByUserId(actor.userId());
            e.setMatchDetail(truncate("Dismissed by " + actor.label()
                    + (request.note() != null ? ": " + request.note() : "") + ".", 500));
            e.setProcessedAt(LocalDateTime.now());
            incomingEmailRepository.save(e);
            return detail(id);
        }

        if (request.classification() == null || request.classification() == EmailClassification.UNCLASSIFIED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Choose PAYMENT_COMPLETED or PAYMENT_NOT_COMPLETED, or dismiss the email.");
        }
        UUID invoiceId = request.invoiceId() != null ? request.invoiceId() : e.getMatchedInvoiceId();
        if (invoiceId == null) {
            throw new GlobalExceptionHandler.ValidationException("Select the invoice this email refers to.");
        }
        if (request.invoiceId() == null && e.getMatchOutcome() != EmailMatchOutcome.EXACT_MATCH
                && e.getMatchOutcome() != EmailMatchOutcome.INVALID_CUSTOMER_MATCH) {
            throw new GlobalExceptionHandler.ValidationException("Select the invoice this email refers to.");
        }
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        if (!invoiceDeliveryRepository.existsByInvoiceIdAndStatusIn(invoiceId, DELIVERED)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice " + invoice.getInvoiceNumber() + " was never sent to the client; a reply cannot refer to it.");
        }
        boolean senderVerified = matcher.isKnownSender(invoice, e.getFromAddress());

        e.setMatchedInvoiceId(invoice.getInvoiceId());
        e.setMatchedClientId(invoice.getClientId());
        e.setMatchOutcome(EmailMatchOutcome.EXACT_MATCH);
        e.setMatchDetail(truncate("Confirmed manually by " + actor.label() + " (sender "
                + (senderVerified ? "verified" : "NOT a registered client address") + ")"
                + (request.note() != null ? ": " + request.note() : "") + ".", 500));
        e.setClassification(request.classification());
        e.setClassificationReason(truncate("Set manually by " + actor.label() + ". Rules said: "
                + (e.getClassificationReason() != null ? e.getClassificationReason() : "-"), 1000));
        e.setClassifiedBy(actor.label());
        e.setClassifiedByUserId(actor.userId());

        ReplyClassifier.Result rules = ReplyClassifier.classify(e.getBodyText(), e.getBodyHtml(),
                (int) attachmentRepository.countByIncomingEmailIdAndAcceptedTrue(id));
        processor.createBusinessRecord(e, request.classification(), rules);

        e.setProcessingStatus(IncomingEmailStatus.PROCESSED);
        e.setProcessingError(null);
        e.setProcessedAt(LocalDateTime.now());
        incomingEmailRepository.save(e);
        return detail(id);
    }

    IncomingEmail load(UUID id) {
        return incomingEmailRepository.findById(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Incoming email not found."));
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
