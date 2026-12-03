package com.AccountReceivableManagement.dto.collections;

import com.AccountReceivableManagement.entity_enums.collections.CommunicationChannel;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpDue;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpStatus;
import com.AccountReceivableManagement.entity_enums.collections.PromiseState;
import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Contracts of Promise-to-Pay and customer follow-ups. Persistence entities are never exposed. */
public final class CollectionsDtos {

    private CollectionsDtos() {
    }

    // ------------------------------------------------------------------ requests

    public record InstallmentRequest(@NotNull LocalDate promisedDate,
                                     @NotNull @DecimalMin("0.01") BigDecimal promisedAmount) {
    }

    /**
     * A new commitment schedule. {@code assigneeUserId}/{@code assigneeName} default to the current user;
     * {@code idempotencyKey} makes a repeated request return the first result.
     */
    public record PromiseRequest(@NotNull UUID customerId, @NotNull UUID invoiceId,
                                 @NotBlank @Size(max = 10) String currency,
                                 @NotEmpty @Size(max = 24) @Valid List<InstallmentRequest> installments,
                                 @NotNull CommunicationChannel commitmentSource, UUID incomingEmailId,
                                 @Size(max = 255) String communicationReference, @Size(max = 2000) String notes,
                                 Long assigneeUserId, @Size(max = 100) String assigneeName,
                                 @Size(max = 100) String idempotencyKey) {
    }

    /** Replaces the installments (previous ones are kept as superseded) and the descriptive fields. */
    public record PromiseUpdateRequest(@NotEmpty @Size(max = 24) @Valid List<InstallmentRequest> installments,
                                       CommunicationChannel commitmentSource,
                                       @Size(max = 255) String communicationReference,
                                       @Size(max = 2000) String notes, Long assigneeUserId,
                                       @Size(max = 100) String assigneeName) {
    }

    public record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    public record FollowUpRequest(@NotNull UUID customerId, UUID invoiceId, UUID paymentPromiseId,
                                  @NotNull LocalDate scheduledDate, @NotNull CommunicationChannel communicationChannel,
                                  @NotBlank @Size(max = 255) String subject, @Size(max = 4000) String notes,
                                  Long assigneeUserId, @Size(max = 100) String assigneeName,
                                  @Size(max = 100) String idempotencyKey) {
    }

    /** Every field optional; {@code scheduledDate} reschedules; {@code start=true} moves PENDING to IN_PROGRESS. */
    public record FollowUpUpdateRequest(LocalDate scheduledDate, CommunicationChannel communicationChannel,
                                        @Size(max = 255) String subject, @Size(max = 4000) String notes,
                                        Long assigneeUserId, @Size(max = 100) String assigneeName, Boolean start) {
    }

    public record CompleteRequest(@NotBlank @Size(max = 4000) String outcome) {
    }

    // ------------------------------------------------------------------ responses

    public record EventView(String eventType, String note, String actorName, LocalDateTime occurredAt) {
    }

    /**
     * {@code fulfilledOn}: the payment date that completed the installment; {@code missed}: its promised date was
     * missed (BROKEN_PROMISE, or FULFILLED_LATE once paid) - kept even after a late payment.
     */
    public record InstallmentView(int sequence, LocalDate promisedDate, BigDecimal promisedAmount,
                                  BigDecimal fulfilledAmount, BigDecimal remainingAmount, PromiseStatus status,
                                  LocalDate fulfilledOn, boolean missed) {
    }

    public record PromiseRow(UUID promiseId, UUID customerId, String customerName, UUID invoiceId,
                             String invoiceNumber, String currency, BigDecimal promisedAmount,
                             BigDecimal fulfilledAmount, BigDecimal remainingAmount, PromiseStatus status,
                             PromiseState state, LocalDate nextPromisedDate, Long assignedToUserId,
                             String assignedToName, LocalDateTime createdAt, int missedInstallments,
                             LocalDate statusSince) {
    }

    /**
     * {@code capturedOutstanding}: the invoice balance when the schedule was created (the ceiling of its installments);
     * {@code baselineAllocated}: posted allocations already on the invoice then (informational - only allocations made
     * while the schedule is open count towards it); {@code currentInvoiceOutstanding}: the balance now, maintained only
     * by Payment Tracking; {@code statusAtClose}: the status recorded when the schedule was cancelled or superseded.
     */
    public record PromiseDetail(PromiseRow promise, BigDecimal capturedOutstanding, BigDecimal baselineAllocated,
                                BigDecimal currentInvoiceOutstanding, CommunicationChannel commitmentSource,
                                UUID incomingEmailId, String communicationReference, String notes, String createdBy,
                                LocalDateTime closedAt, String closedBy, String closeReason, PromiseStatus statusAtClose,
                                List<InstallmentView> installments, List<EventView> history) {
    }

    public record CurrencyTotals(String currency, BigDecimal promised, BigDecimal fulfilled, BigDecimal remaining) {
    }

    /** Counts by status; money per currency over OPEN (active) schedules. */
    public record PromiseSummary(LocalDate asOfDate, long activeSchedules, long pending, long partiallyFulfilled,
                                 long fulfilled, long fulfilledLate, long brokenPromises, long cancelled,
                                 List<CurrencyTotals> activeTotalsByCurrency) {
    }

    public record FollowUpView(UUID followUpId, UUID customerId, String customerName, UUID invoiceId,
                               String invoiceNumber, UUID paymentPromiseId, Long assignedToUserId,
                               String assignedToName, LocalDate scheduledDate, CommunicationChannel communicationChannel,
                               String subject, String notes, String outcome, FollowUpStatus status, FollowUpDue due,
                               LocalDateTime completedAt, String completedBy, LocalDateTime cancelledAt,
                               String cancelledBy, String cancelReason, String createdBy, LocalDateTime createdAt) {
    }

    public record FollowUpDetail(FollowUpView followUp, List<EventView> history) {
    }

    public record FollowUpSummary(LocalDate asOfDate, long open, long dueToday, long overdue, long upcoming,
                                  long completed, long cancelled) {
    }

    // ------------------------------------------------------------------ follow-up email communication

    /**
     * An email to the customer, composed and explicitly sent by Finance. The recipient is always the customer's
     * registered email (never given by the caller); {@code cc} may only name addresses already registered for this
     * customer/invoice. Plain text only. {@code attachmentIds} is reserved and must be empty. {@code idempotencyKey}:
     * a repeated request returns the first result (and retries it only if that attempt FAILED).
     */
    public record SendEmailRequest(@NotBlank @Size(max = 255) String subject,
                                   @NotBlank @Size(max = 20000) String body,
                                   @Size(max = 10) List<@NotBlank @Size(max = 320) String> cc,
                                   List<UUID> attachmentIds,
                                   @Size(max = 100) String idempotencyKey) {
    }

    /**
     * Everything the composer needs, from persisted AR records only: the registered recipient, the invoice and its
     * current outstanding balance (maintained by Payment Tracking; null while the invoice has not been sent), the
     * linked commitment's current installments, and a suggested subject/body Finance can edit.
     */
    public record EmailContext(UUID followUpId, FollowUpStatus followUpStatus, boolean canSend, String cannotSendReason,
                               UUID customerId, String customerName, String customerEmail, UUID invoiceId,
                               String invoiceNumber, String currency, BigDecimal invoiceAmount,
                               BigDecimal outstandingAmount, LocalDate dueDate, UUID paymentPromiseId,
                               PromiseStatus promiseStatus, List<InstallmentView> promiseInstallments,
                               String followUpSubject, String followUpNotes, List<String> allowedCcAddresses,
                               String suggestedSubject, String suggestedBody) {
    }

    /** A customer reply linked to a follow-up email; it is processed on the Email Response page. */
    public record ReplyView(UUID incomingEmailId, String fromAddress, String subject, LocalDateTime receivedAt,
                            String processingStatus, String classification) {
    }

    /**
     * One email sent from a follow-up. {@code conversationId} = the Message-ID that starts the thread (customer
     * replies refer to it). {@code sendingStatus}: SENDING / SENT (accepted by the mail provider) / SIMULATED /
     * FAILED. {@code deliveryStatus} is always UNKNOWN: inbox delivery and bounces are not tracked.
     */
    public record CommunicationView(UUID communicationId, UUID followUpId, UUID customerId, String customerName,
                                    UUID invoiceId, String invoiceNumber, UUID paymentPromiseId, String conversationId,
                                    String messageId, String recipient, List<String> cc, String subject,
                                    String messageBody, String sendingStatus, String deliveryStatus,
                                    String failureReason, int attempts, String requestedBy,
                                    LocalDateTime createdAt, LocalDateTime lastAttemptAt, LocalDateTime sentAt,
                                    List<UUID> relatedIncomingEmailIds, List<ReplyView> replies) {
    }
}
