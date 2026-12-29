package com.AccountReceivableManagement.dto.collections;

import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Contracts of Payment Reminder Management. Persistence entities are never exposed. */
public final class ReminderDtos {

    private ReminderDtos() {
    }

    // ------------------------------------------------------------------ policy (Finance Manager)

    /** One email template; placeholders are listed by {@code GET /policy} ({@code placeholders}). */
    public record Template(@NotBlank @Size(max = 255) String subject, @NotBlank @Size(max = 20000) String body) {
    }

    /**
     * The whole policy, replaced at once. {@code reminderOffsetsDays}: reminder points relative to the due date
     * (negative = before, 0 = on the due date, positive = overdue), e.g. [-7, 0, 3, 7, 15].
     */
    public record PolicyRequest(@NotNull Boolean automaticEnabled,
                                @NotEmpty @Size(max = 20) List<@NotNull @Min(-90) @Max(365) Integer> reminderOffsetsDays,
                                @NotNull @Min(0) @Max(90) Integer minIntervalDays,
                                @NotNull @Min(1) @Max(50) Integer maxRemindersPerInvoice,
                                @NotNull @Min(1) @Max(10) Integer maxSendAttempts,
                                @NotNull Boolean pauseWhileCommitmentActive,
                                @NotNull Boolean escalationEnabled,
                                @NotNull @Min(1) @Max(365) Integer escalationDaysOverdue,
                                Long escalationAssigneeUserId,
                                @Size(max = 100) String escalationAssigneeName,
                                @NotNull Template upcoming, @NotNull Template dueToday, @NotNull Template overdue) {
    }

    /** {@code saved}: false while the built-in defaults apply (nothing configured yet; automatic sending off). */
    public record PolicyView(boolean saved, boolean automaticEnabled, List<Integer> reminderOffsetsDays,
                             int minIntervalDays, int maxRemindersPerInvoice, int maxSendAttempts,
                             boolean pauseWhileCommitmentActive, boolean escalationEnabled, int escalationDaysOverdue,
                             Long escalationAssigneeUserId, String escalationAssigneeName, Template upcoming,
                             Template dueToday, Template overdue, List<String> placeholders, String updatedBy,
                             LocalDateTime updatedAt) {
    }

    // ------------------------------------------------------------------ reminders (Finance Executive / Manager)

    /**
     * Schedules a reminder for {@code scheduledDate} (today or later); the scheduler sends it on that date after
     * re-checking eligibility. {@code subject}/{@code body} optional: the policy template is used otherwise.
     */
    public record ScheduleRequest(@NotNull UUID invoiceId, @NotNull LocalDate scheduledDate,
                                  @Size(max = 255) String subject, @Size(max = 20000) String body,
                                  @Size(max = 100) String idempotencyKey) {
    }

    /**
     * Sends a reminder now. An active commitment or the minimum interval normally blocks it; {@code overrideReason}
     * lets Finance send anyway (recorded). A fully paid or invalid invoice is never reminded.
     */
    public record SendRequest(@NotNull UUID invoiceId, @Size(max = 255) String subject,
                              @Size(max = 20000) String body, @Size(max = 500) String overrideReason,
                              @Size(max = 100) String idempotencyKey) {
    }

    public record RescheduleRequest(@NotNull LocalDate scheduledDate, @NotBlank @Size(max = 1000) String reason) {
    }

    public record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    /** {@code deliveryStatus} is always UNKNOWN: SMTP acceptance is not inbox delivery. */
    public record ReminderView(UUID reminderId, UUID invoiceId, String invoiceNumber, UUID customerId,
                               String customerName, ReminderEnums.ReminderTrigger trigger,
                               ReminderEnums.ReminderStage stage, Integer offsetDays,
                               ReminderEnums.ReminderStatus status, LocalDate scheduledDate, LocalDate dueDate,
                               String recipient, String subject, String body, String currency,
                               BigDecimal outstandingAtSend, String messageId, int attempts,
                               LocalDateTime lastAttemptAt, LocalDateTime sentAt, String deliveryStatus,
                               String failureReason, ReminderEnums.IneligibleReason skipReason, String overrideReason,
                               LocalDateTime cancelledAt, String cancelledBy, String cancelReason, String createdBy,
                               LocalDateTime createdAt) {
    }

    public record EventView(String eventType, UUID reminderId, UUID escalationId, String note, String actorName,
                            LocalDateTime occurredAt) {
    }

    // ------------------------------------------------------------------ invoices

    /**
     * An outstanding sent invoice and its reminder position today. {@code eligible}: a reminder may be sent now
     * (otherwise {@code ineligibleReason}); {@code currentRuleOffsetDays}: the latest reminder point reached.
     */
    public record EligibleInvoice(UUID invoiceId, String invoiceNumber, UUID customerId, String customerName,
                                  String recipient, String currency, BigDecimal invoiceAmount,
                                  BigDecimal outstandingAmount, String paymentStatus, LocalDate invoiceDate,
                                  LocalDate dueDate, long daysOverdue, ReminderEnums.ReminderStage stage,
                                  Integer currentRuleOffsetDays, boolean eligible,
                                  ReminderEnums.IneligibleReason ineligibleReason, long remindersSent,
                                  LocalDateTime lastReminderAt, LocalDate nextReminderDate,
                                  PromiseStatus commitmentStatus, LocalDate commitmentNextDate,
                                  ReminderEnums.EscalationStatus escalationStatus,
                                  // additive. outstandingAmount stays the accounting outstanding (Payment Tracking);
                                  // tdsClaimUnderReview = evidenced customer TDS claims awaiting Finance acceptance
                                  // (still outstanding, but no ordinary reminder asks for them); remindableAmount =
                                  // outstandingAmount - tdsClaimUnderReview, what a payment reminder asks for.
                                  BigDecimal tdsClaimUnderReview, BigDecimal remindableAmount) {

        /** Without the TDS claim split (the contract before reminder suppression for claims under review). */
        public EligibleInvoice(UUID invoiceId, String invoiceNumber, UUID customerId, String customerName,
                               String recipient, String currency, BigDecimal invoiceAmount,
                               BigDecimal outstandingAmount, String paymentStatus, LocalDate invoiceDate,
                               LocalDate dueDate, long daysOverdue, ReminderEnums.ReminderStage stage,
                               Integer currentRuleOffsetDays, boolean eligible,
                               ReminderEnums.IneligibleReason ineligibleReason, long remindersSent,
                               LocalDateTime lastReminderAt, LocalDate nextReminderDate,
                               PromiseStatus commitmentStatus, LocalDate commitmentNextDate,
                               ReminderEnums.EscalationStatus escalationStatus) {
            this(invoiceId, invoiceNumber, customerId, customerName, recipient, currency, invoiceAmount,
                    outstandingAmount, paymentStatus, invoiceDate, dueDate, daysOverdue, stage, currentRuleOffsetDays,
                    eligible, ineligibleReason, remindersSent, lastReminderAt, nextReminderDate, commitmentStatus,
                    commitmentNextDate, escalationStatus, BigDecimal.ZERO, outstandingAmount);
        }
    }

    /** Invoice-wise reminder history and current status. */
    public record InvoiceHistory(EligibleInvoice current, List<ReminderView> reminders,
                                 List<EscalationView> escalations, List<EventView> history) {
    }

    // ------------------------------------------------------------------ escalation

    public record EscalateRequest(@NotNull UUID invoiceId, @NotBlank @Size(max = 1000) String reason,
                                  Long assigneeUserId, @Size(max = 100) String assigneeName) {
    }

    public record AssignRequest(@NotNull Long assigneeUserId, @NotBlank @Size(max = 100) String assigneeName,
                                @Size(max = 1000) String note) {
    }

    public record ResolveRequest(@NotBlank @Size(max = 2000) String resolutionNote) {
    }

    public record EscalationView(UUID escalationId, UUID invoiceId, String invoiceNumber, UUID customerId,
                                 String customerName, ReminderEnums.EscalationStatus status, boolean automatic,
                                 String reason, int daysOverdue, BigDecimal outstandingAmount, String currency,
                                 int remindersSent, Long assignedToUserId, String assignedToName,
                                 LocalDateTime escalatedAt, String escalatedBy, LocalDateTime acknowledgedAt,
                                 String acknowledgedBy, LocalDateTime resolvedAt, String resolvedBy,
                                 String resolutionNote) {
    }

    // ------------------------------------------------------------------ calendar

    /**
     * One reminder placed on the calendar by its {@code scheduledDate} (reminders are scheduled by date; there is no
     * time of day). {@code outstandingAmount}/{@code currency}: the invoice's current balance from its receivable
     * (Payment Tracking); {@code outstandingAtSend}: the balance quoted in the email, once sent. {@code recipient}
     * is only known once a send was attempted. {@code status} SENT means accepted by the mail provider
     * ({@code deliveryStatus} stays UNKNOWN). {@code escalationId}/{@code escalationStatus}: the invoice's open
     * escalation; {@code promiseToPayStatus}: its open commitment's derived status. {@code paused}: a PENDING/FAILED
     * reminder held back by an active commitment (policy "pause while commitment active"); sending it then needs an
     * override reason ({@code sendRequiresOverride}). The {@code can*} flags reflect the reminder's state only; the
     * action endpoints re-check permissions and eligibility.
     */
    public record CalendarItem(UUID reminderId, UUID invoiceId, String invoiceNumber, UUID customerId,
                               String customerName, String recipient, BigDecimal outstandingAmount,
                               BigDecimal outstandingAtSend, String currency, LocalDate scheduledDate,
                               LocalDate dueDate, LocalDateTime sentAt, LocalDateTime lastAttemptAt,
                               ReminderEnums.ReminderStatus status, String deliveryStatus,
                               ReminderEnums.ReminderStage stage, ReminderEnums.ReminderTrigger trigger,
                               Integer offsetDays, int attempts, int maxAttempts, String failureReason,
                               ReminderEnums.IneligibleReason skipReason, LocalDateTime cancelledAt,
                               String cancelReason, UUID escalationId, ReminderEnums.EscalationStatus escalationStatus,
                               PromiseStatus promiseToPayStatus, LocalDate promiseNextDate, boolean paused,
                               ReminderEnums.IneligibleReason pauseReason, boolean canReschedule, boolean canCancel,
                               boolean canSend, boolean sendRequiresOverride) {
    }

    /**
     * Counts for the reminders scheduled in [{@code startDate}, {@code endDate}] (same semantics as the calendar),
     * each reminder counted once by its persisted status. {@code scheduled} = PENDING; {@code sent} = accepted by
     * the mail provider; {@code simulated} = local-demo only; {@code paused} = the PENDING/FAILED ones currently held
     * by an active commitment (a subset of scheduled + failed); {@code escalated} = escalations raised in the range.
     */
    public record CalendarSummary(LocalDate startDate, LocalDate endDate, UUID customerId, long total,
                                  long scheduled, long sending, long sent, long simulated, long failed, long skipped,
                                  long cancelled, long paused, long escalated) {
    }

    // ------------------------------------------------------------------ dashboard / scheduler

    public record Summary(LocalDate asOfDate, boolean automaticEnabled, long outstandingInvoices,
                          long eligibleNow, long suppressedByCommitment, long pendingDue, long pendingUpcoming,
                          long sentLast30Days, long failed, long cancelled, long skipped, long escalationsOpen,
                          long escalationsAcknowledged, Map<String, Long> eligibleByStage) {
    }

    /** Outcome of one scheduler run (also returned by the manual run endpoint). */
    public record RunResult(int scheduled, int sent, int failed, int skipped, int escalated, int escalationsResolved,
                            int notClaimed) {
    }
}
