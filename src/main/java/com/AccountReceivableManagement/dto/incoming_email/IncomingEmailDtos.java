package com.AccountReceivableManagement.dto.incoming_email;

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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Request/response contracts of the incoming client email, payment confirmation and customer issue APIs. Responses
 * carry business data only - never mailbox internals (UIDs, UIDVALIDITY), credentials or storage details.
 */
public final class IncomingEmailDtos {

    private IncomingEmailDtos() {
    }

    // ------------------------------------------------------------------ mailbox monitoring

    public record MailboxStatus(boolean enabled, boolean configured, String folder,
                                LocalDateTime lastSyncStartedAt, LocalDateTime lastSuccessfulSyncAt,
                                LocalDateTime lastErrorAt, String lastError,
                                Map<IncomingEmailStatus, Long> countsByStatus) {
    }

    public record ConnectionTest(boolean connected, Integer messageCount, String error) {
    }

    public record SyncResult(boolean ran, String message, int stored, int processed, int failed) {
    }

    // ------------------------------------------------------------------ incoming emails

    public record InvoiceRef(UUID invoiceId, String invoiceNumber, UUID clientId, String clientName,
                             String currencyCode, BigDecimal grandTotal, LocalDate dueDate, String status) {
    }

    public record Attachment(UUID attachmentId, String fileName, String contentType, Long sizeBytes,
                             boolean accepted, String rejectionReason, boolean inline) {
    }

    /**
     * The customer follow-up email this incoming email replies to (null when it is not such a reply). Set only when the
     * email's In-Reply-To/References name exactly one follow-up email and the sender is registered for that customer;
     * it never changes the classification or bypasses manual review. {@code conversationId} = the Message-ID of the
     * follow-up email that started the thread ({@code matchedOutgoingMessageId}).
     */
    public record FollowUpReply(UUID communicationId, String matchedOutgoingMessageId, String conversationId,
                                UUID relatedFollowUpId, UUID relatedCustomerId, String relatedCustomerName,
                                UUID relatedInvoiceId, String relatedInvoiceNumber, UUID relatedPaymentPromiseId,
                                String outgoingSubject, LocalDateTime outgoingSentAt) {
    }

    public record IncomingEmailSummary(UUID incomingEmailId, String fromAddress, String fromName, String subject,
                                       LocalDateTime receivedAt, IncomingEmailStatus processingStatus,
                                       EmailClassification classification, EmailMatchOutcome matchOutcome,
                                       UUID matchedInvoiceId, String matchedInvoiceNumber,
                                       int acceptedAttachmentCount, FollowUpReply followUp) {
    }

    public record IncomingEmailDetail(UUID incomingEmailId, String fromAddress, String fromName,
                                      String toAddresses, String ccAddresses, String subject,
                                      LocalDateTime receivedAt, String bodyText, boolean hasHtmlBody,
                                      boolean bodyTruncated, IncomingEmailStatus processingStatus,
                                      IgnoreReason ignoreReason, EmailMatchOutcome matchOutcome, String matchDetail,
                                      EmailClassification classification, String classificationReason,
                                      String classifiedBy, Integer processingAttempts, String processingError,
                                      LocalDateTime processedAt, InvoiceRef invoice, List<Attachment> attachments,
                                      UUID paymentConfirmationId, UUID customerIssueId, FollowUpReply followUp) {
    }

    /**
     * Finance's manual review of an email in MANUAL_REVIEW (or FAILED): confirm/choose the invoice and set the
     * classification. PAYMENT_COMPLETED / PAYMENT_NOT_COMPLETED create the business record; {@code dismiss} marks
     * the email as not an AR reply.
     */
    public record ReviewRequest(EmailClassification classification, UUID invoiceId, boolean dismiss,
                                @Size(max = 500) String note) {
    }

    // ------------------------------------------------------------------ payment confirmations

    public record PaymentConfirmationSummary(UUID paymentConfirmationId, UUID invoiceId, String invoiceNumber,
                                             UUID clientId, BigDecimal reportedAmount, String reportedCurrency,
                                             LocalDate reportedPaymentDate, String transactionReference,
                                             int receiptCount, boolean evidenceMissing,
                                             PaymentConfirmationStatus status, LocalDateTime createdAt) {
    }

    /**
     * {@code missingInformation}: what the client did not state (Finance must establish it from the bank).
     * {@code paymentId}: the payment recorded when the confirmation was verified.
     */
    public record PaymentConfirmationDetail(PaymentConfirmationSummary confirmation, String paymentMethod,
                                            String bankReference, String clientRemarks, InvoiceRef invoice,
                                            IncomingEmailSummary email, List<Attachment> receipts,
                                            List<String> missingInformation, UUID paymentId, String verifiedBy,
                                            LocalDateTime verifiedAt, String verificationRemarks,
                                            String rejectedBy, LocalDateTime rejectedAt, String rejectionReason) {
    }

    // ------------------------------------------------------------------ customer issues

    public record CustomerIssueSummary(UUID customerIssueId, UUID invoiceId, String invoiceNumber, UUID clientId,
                                       CustomerIssueCategory category, IssuePriority priority,
                                       CustomerIssueStatus status, IssueResolutionStatus resolutionStatus,
                                       Long assignedToUserId, String assignedToName, LocalDateTime createdAt,
                                       LocalDateTime updatedAt) {
    }

    public record IssueEvent(CustomerIssueEventType eventType, CustomerIssueStatus fromStatus,
                             CustomerIssueStatus toStatus, String note, String actorName, LocalDateTime occurredAt) {
    }

    public record IssueDocument(UUID documentId, String fileName, String contentType, Long sizeBytes,
                                boolean includeInResponse, String uploadedBy, LocalDateTime createdAt) {
    }

    public record CustomerIssueDetail(CustomerIssueSummary issue, String reportedReason, String resolutionText,
                                      String resolutionRecordedBy, LocalDateTime resolutionRecordedAt,
                                      String resolutionApprovedBy, LocalDateTime resolutionApprovedAt,
                                      String responseRecipient, LocalDateTime responseSentAt,
                                      String responseFailureReason, Integer responseAttempts,
                                      LocalDateTime closedAt, String closedBy, boolean approvalRequired,
                                      InvoiceRef invoice, IncomingEmailSummary email,
                                      List<Attachment> clientAttachments, List<IssueDocument> documents,
                                      List<IssueEvent> history) {
    }

    public record AssignRequest(@NotNull Long assigneeUserId, @NotBlank @Size(max = 100) String assigneeName,
                                @Size(max = 2000) String note) {
    }

    /** Investigation status (OPEN, ASSIGNED, UNDER_REVIEW, ACTION_REQUIRED) and/or priority and category. */
    public record UpdateRequest(CustomerIssueStatus status, IssuePriority priority, CustomerIssueCategory category,
                                @Size(max = 2000) String note) {
    }

    public record NoteRequest(@NotBlank @Size(max = 4000) String note) {
    }

    public record ResolutionRequest(@NotBlank @Size(max = 4000) String resolutionText) {
    }

    public record CloseRequest(@Size(max = 2000) String note) {
    }
}
