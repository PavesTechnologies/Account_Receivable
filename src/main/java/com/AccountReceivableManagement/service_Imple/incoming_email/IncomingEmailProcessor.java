package com.AccountReceivableManagement.service_Imple.incoming_email;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssue;
import com.AccountReceivableManagement.entity.incoming_email.CustomerIssueEvent;
import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity.incoming_email.PaymentConfirmation;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueCategory;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueEventType;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailMatchOutcome;
import com.AccountReceivableManagement.entity_enums.incoming_email.IgnoreReason;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.IssuePriority;
import com.AccountReceivableManagement.entity_enums.incoming_email.IssueResolutionStatus;
import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueEventRepository;
import com.AccountReceivableManagement.repo.incoming_email.CustomerIssueRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.incoming_email.PaymentConfirmationRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Business processing of one stored incoming email: duplicate check, invoice matching, classification, then exactly
 * one outcome - IGNORED (unrelated / duplicate), MANUAL_REVIEW (no reliable match, or unclassified), or PROCESSED
 * with one payment confirmation (PAYMENT_COMPLETED) or one customer issue (PAYMENT_NOT_COMPLETED).
 * <p>
 * The email is first claimed by a conditional UPDATE, so a poll and a manual retry never process it concurrently;
 * the processing then runs in one transaction (record + email status commit together, the unique keys on
 * {@code incoming_email_id} are the last line of defence). A failure rolls that back and marks the email FAILED with
 * a retry time. Nothing here touches an invoice, a receivable or any balance.
 */
@Slf4j
@Service
public class IncomingEmailProcessor {

    private static final List<IncomingEmailStatus> CLAIMABLE =
            List.of(IncomingEmailStatus.RECEIVED, IncomingEmailStatus.FAILED);

    private final IncomingEmailRepository incomingEmailRepository;
    private final IncomingEmailAttachmentRepository attachmentRepository;
    private final PaymentConfirmationRepository paymentConfirmationRepository;
    private final CustomerIssueRepository customerIssueRepository;
    private final CustomerIssueEventRepository customerIssueEventRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceReplyMatcher matcher;
    private final ImapProperties properties;
    private final TransactionTemplate transactionTemplate;
    /** Relates replies to customer follow-up emails; null where no follow-up email can exist. */
    private final FollowUpReplyLinker followUpReplyLinker;

    public IncomingEmailProcessor(IncomingEmailRepository incomingEmailRepository,
                                  IncomingEmailAttachmentRepository attachmentRepository,
                                  PaymentConfirmationRepository paymentConfirmationRepository,
                                  CustomerIssueRepository customerIssueRepository,
                                  CustomerIssueEventRepository customerIssueEventRepository,
                                  InvoiceRepository invoiceRepository,
                                  InvoiceReplyMatcher matcher,
                                  ImapProperties properties,
                                  PlatformTransactionManager transactionManager) {
        this(incomingEmailRepository, attachmentRepository, paymentConfirmationRepository, customerIssueRepository,
                customerIssueEventRepository, invoiceRepository, matcher, properties, transactionManager, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public IncomingEmailProcessor(IncomingEmailRepository incomingEmailRepository,
                                  IncomingEmailAttachmentRepository attachmentRepository,
                                  PaymentConfirmationRepository paymentConfirmationRepository,
                                  CustomerIssueRepository customerIssueRepository,
                                  CustomerIssueEventRepository customerIssueEventRepository,
                                  InvoiceRepository invoiceRepository,
                                  InvoiceReplyMatcher matcher,
                                  ImapProperties properties,
                                  PlatformTransactionManager transactionManager,
                                  FollowUpReplyLinker followUpReplyLinker) {
        this.followUpReplyLinker = followUpReplyLinker;
        this.incomingEmailRepository = incomingEmailRepository;
        this.attachmentRepository = attachmentRepository;
        this.paymentConfirmationRepository = paymentConfirmationRepository;
        this.customerIssueRepository = customerIssueRepository;
        this.customerIssueEventRepository = customerIssueEventRepository;
        this.invoiceRepository = invoiceRepository;
        this.matcher = matcher;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** Claims and processes one email; returns its final status, or null when another process holds it. */
    public IncomingEmailStatus process(UUID incomingEmailId) {
        Integer claimed = transactionTemplate.execute(status -> incomingEmailRepository.claim(
                incomingEmailId, IncomingEmailStatus.PROCESSING, CLAIMABLE, LocalDateTime.now()));
        if (claimed == null || claimed == 0) {
            return null;
        }
        try {
            return transactionTemplate.execute(status -> processClaimed(incomingEmailId));
        } catch (RuntimeException ex) {
            String reason = sanitize(ex);
            log.warn("[IncomingEmail] processing of {} failed: {}", incomingEmailId, reason);
            transactionTemplate.executeWithoutResult(status -> incomingEmailRepository.findById(incomingEmailId)
                    .ifPresent(email -> {
                        email.setProcessingStatus(IncomingEmailStatus.FAILED);
                        email.setProcessingError(reason);
                        email.setNextRetryAt(LocalDateTime.now().plus(
                                properties.getRetryBackoff().multipliedBy(Math.max(1, email.getProcessingAttempts()))));
                        incomingEmailRepository.save(email);
                    }));
            return IncomingEmailStatus.FAILED;
        }
    }

    private IncomingEmailStatus processClaimed(UUID id) {
        IncomingEmail email = incomingEmailRepository.findById(id).orElseThrow();

        if (email.getMessageId() != null && incomingEmailRepository.existsEarlierCopy(
                email.getMailbox(), email.getMessageId(), email.getIncomingEmailId(), email.getCreatedAt())) {
            return ignore(email, IgnoreReason.DUPLICATE_MESSAGE_ID);
        }

        int receipts = (int) attachmentRepository.countByIncomingEmailIdAndAcceptedTrue(id);
        InvoiceReplyMatcher.Match match = matcher.match(email);
        ReplyClassifier.Result classification = ReplyClassifier.classify(email.getBodyText(), email.getBodyHtml(), receipts);

        email.setMatchOutcome(match.outcome());
        email.setMatchDetail(truncate(match.detail(), 500));
        email.setMatchedInvoiceId(match.invoiceId());
        email.setMatchedClientId(match.clientId());
        email.setClassification(classification.classification());
        email.setClassificationReason(classification.explanation());
        email.setClassifiedBy("SYSTEM");
        email.setProcessingError(null);
        email.setNextRetryAt(null);

        // A reply to a customer follow-up email: relationship only - classification and review below are unchanged.
        String followUp = followUpReplyLinker != null ? followUpReplyLinker.link(email) : null;
        if (followUp != null) {
            email.setMatchDetail(truncate(match.detail() == null ? followUp : match.detail() + " " + followUp, 500));
        }

        if (match.outcome() == EmailMatchOutcome.UNMATCHED
                && email.getRelatedFollowUpCommunicationId() == null
                && !matcher.isAnyKnownClientAddress(email.getFromAddress())
                && !matcher.mentionsInvoiceNumber(email)) {
            return ignore(email, IgnoreReason.UNRELATED);
        }
        if (match.outcome() != EmailMatchOutcome.EXACT_MATCH
                || classification.classification() == EmailClassification.UNCLASSIFIED) {
            return finish(email, IncomingEmailStatus.MANUAL_REVIEW);
        }

        createBusinessRecord(email, classification.classification(), classification);
        return finish(email, IncomingEmailStatus.PROCESSED);
    }

    /**
     * Creates the single business record of a matched, classified email (also used after a Finance manual review).
     * Idempotent: an email that already has its record gets no second one.
     */
    public void createBusinessRecord(IncomingEmail email, EmailClassification classification,
                                     ReplyClassifier.Result rules) {
        if (email.getMatchedInvoiceId() == null) {
            throw new GlobalExceptionHandler.ValidationException("The email is not matched to an invoice.");
        }
        Invoice invoice = invoiceRepository.findById(email.getMatchedInvoiceId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Matched invoice not found."));
        UUID emailId = email.getIncomingEmailId();
        if (paymentConfirmationRepository.existsByIncomingEmailId(emailId)
                || customerIssueRepository.existsByIncomingEmailId(emailId)) {
            return;
        }

        if (classification == EmailClassification.PAYMENT_COMPLETED) {
            ReplyClassifier.PaymentDetails details = rules != null && rules.paymentDetails() != null
                    ? rules.paymentDetails()
                    : ReplyClassifier.extractDetails(clientText(email).replaceAll("\\s+", " "));
            int receipts = (int) attachmentRepository.countByIncomingEmailIdAndAcceptedTrue(emailId);
            paymentConfirmationRepository.saveAndFlush(PaymentConfirmation.builder()
                    .invoiceId(invoice.getInvoiceId())
                    .invoiceNumber(invoice.getInvoiceNumber())
                    .clientId(invoice.getClientId())
                    .incomingEmailId(emailId)
                    .reportedAmount(details.amount())
                    .reportedCurrency(details.currency())
                    .reportedPaymentDate(details.paymentDate())
                    .transactionReference(details.transactionReference())
                    .paymentMethod(details.paymentMethod())
                    .bankReference(details.bankReference())
                    .clientRemarks(truncate(rules != null ? rules.clientText() : clientText(email).trim(), 2000))
                    .receiptCount(receipts)
                    .evidenceMissing(receipts == 0)
                    .status(PaymentConfirmationStatus.PENDING_VERIFICATION)
                    .build());
            log.info("[IncomingEmail] payment confirmation created for invoice {} from email {}",
                    invoice.getInvoiceNumber(), emailId);
        } else if (classification == EmailClassification.PAYMENT_NOT_COMPLETED) {
            CustomerIssueCategory category = rules != null && rules.issueCategory() != null
                    ? rules.issueCategory() : CustomerIssueCategory.OTHER;
            CustomerIssue issue = customerIssueRepository.saveAndFlush(CustomerIssue.builder()
                    .invoiceId(invoice.getInvoiceId())
                    .invoiceNumber(invoice.getInvoiceNumber())
                    .clientId(invoice.getClientId())
                    .incomingEmailId(emailId)
                    .category(category)
                    .reportedReason(truncate(rules != null ? rules.clientText() : clientText(email).trim(), 4000))
                    .priority(IssuePriority.MEDIUM)
                    .status(CustomerIssueStatus.OPEN)
                    .resolutionStatus(IssueResolutionStatus.NONE)
                    .build());
            customerIssueEventRepository.save(CustomerIssueEvent.builder()
                    .customerIssueId(issue.getCustomerIssueId())
                    .eventType(CustomerIssueEventType.CREATED)
                    .toStatus(CustomerIssueStatus.OPEN)
                    .note("Created from the client's email reply (" + category + ").")
                    .actorName(email.getClassifiedBy() != null ? email.getClassifiedBy() : "SYSTEM")
                    .actorUserId(email.getClassifiedByUserId())
                    .build());
            log.info("[IncomingEmail] customer issue created for invoice {} from email {}",
                    invoice.getInvoiceNumber(), emailId);
        } else {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only PAYMENT_COMPLETED or PAYMENT_NOT_COMPLETED emails create a business record.");
        }
    }

    static String clientText(IncomingEmail email) {
        String full = email.getBodyText() != null && !email.getBodyText().isBlank()
                ? email.getBodyText() : ReplyClassifier.htmlToText(email.getBodyHtml());
        return full == null ? "" : ReplyClassifier.stripQuoted(full);
    }

    private IncomingEmailStatus ignore(IncomingEmail email, IgnoreReason reason) {
        email.setIgnoreReason(reason);
        if (reason == IgnoreReason.UNRELATED || reason == IgnoreReason.DUPLICATE_MESSAGE_ID) {
            // Not AR's to keep: drop the content, keep the header metadata for the audit trail.
            email.setBodyText(null);
            email.setBodyHtml(null);
            email.setMatchedInvoiceId(null);
            email.setMatchedClientId(null);
            attachmentRepository.clearContent(email.getIncomingEmailId());
        }
        return finish(email, IncomingEmailStatus.IGNORED);
    }

    private IncomingEmailStatus finish(IncomingEmail email, IncomingEmailStatus status) {
        email.setProcessingStatus(status);
        email.setProcessedAt(LocalDateTime.now());
        incomingEmailRepository.save(email);
        return status;
    }

    private static String sanitize(RuntimeException ex) {
        String message = ex instanceof GlobalExceptionHandler.ValidationException
                || ex instanceof GlobalExceptionHandler.ResourceNotFoundException ? ex.getMessage() : null;
        return truncate(ex.getClass().getSimpleName() + (message != null ? ": " + message : ""), 1000);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
