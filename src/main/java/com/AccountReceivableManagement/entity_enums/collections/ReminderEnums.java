package com.AccountReceivableManagement.entity_enums.collections;

/** Enumerations of Payment Reminder Management. */
public final class ReminderEnums {

    private ReminderEnums() {
    }

    /**
     * Sending state of one reminder. PENDING: scheduled, waiting for its date. SENDING: claimed by one sender (manual
     * or scheduler) - never claimed twice. SENT: accepted by the mail provider (inbox delivery is NOT confirmed).
     * FAILED: rejected by the provider; retried by the scheduler until the policy's attempt limit. CANCELLED: by a
     * Finance user. SKIPPED: no longer eligible when it was due (paid, active commitment, interval, limit...).
     * SIMULATED: local-demo only - nothing left the machine (counts like SENT for frequency limits).
     */
    public enum ReminderStatus {
        PENDING, SENDING, SENT, SIMULATED, FAILED, CANCELLED, SKIPPED
    }

    /** Position of the reminder relative to the invoice due date when it was scheduled/sent. */
    public enum ReminderStage {
        BEFORE_DUE, DUE_TODAY, OVERDUE
    }

    /** Who created the reminder. */
    public enum ReminderTrigger {
        AUTOMATIC, MANUAL
    }

    /** Escalation of a long-overdue invoice to a Finance Manager. */
    public enum EscalationStatus {
        OPEN, ACKNOWLEDGED, RESOLVED
    }

    /** Audit history of reminders, escalations and the policy (append-only). */
    public enum ReminderEventType {
        POLICY_UPDATED, SCHEDULED, RESCHEDULED, CANCELLED, SEND_REQUESTED, SENT, SEND_FAILED, SKIPPED,
        ESCALATED, ESCALATION_ASSIGNED, ESCALATION_ACKNOWLEDGED, ESCALATION_RESOLVED
    }

    /** Why an invoice is not eligible for a reminder now. */
    public enum IneligibleReason {
        INVOICE_NOT_SENT, NO_DUE_DATE, FULLY_PAID, COMMITMENT_ACTIVE, MAX_REMINDERS_REACHED, TOO_SOON,
        NO_RECIPIENT,
        /**
         * Everything still owed is covered by customer TDS claims with supporting evidence awaiting Finance acceptance:
         * no ordinary payment reminder for the claimed amount while Finance reviews it. Ends when the claim is accepted
         * (it then settles the invoice) or rejected (the amount is owed again).
         */
        TDS_CLAIM_UNDER_REVIEW
    }
}
