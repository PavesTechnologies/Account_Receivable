package com.AccountReceivableManagement.entity_enums.billing_data_acquisition;

/**
 * What the Billing Data Acquisition console reports for a configuration's
 * <em>current</em> billing period.
 *
 * <p>Derived at read time; never stored. {@link BillingAcquisitionStatus} is the
 * persisted acquisition-level status of one batch and stays as it is - this enum
 * answers the different question the console asks: "where does this project stand
 * in the period that is open right now?". Because it is not persisted, it can grow
 * without a DDL migration of the native MySQL {@code billing_acquisition.status}
 * ENUM.
 *
 * <p>"Sent" is read from the invoice, which owns that fact
 * ({@code Invoice.status}); it is deliberately not copied onto the acquisition
 * record, so the two can never disagree.
 *
 * <pre>
 * NOT_ACQUIRED ─acquire─▶ READY ─generate invoice─▶ INVOICED ─deliver─▶ SENT
 *                 └─▶ PARTIALLY_READY (validation/approval issues to review)
 * </pre>
 * The next billing period starts as NOT_ACQUIRED again, because no acquisition
 * record exists for it yet - no reset, and last period's history is untouched.
 */
public enum AcquisitionViewStatus {

    /** No acquisition batch exists for the current billing period. */
    NOT_ACQUIRED,

    /** Acquired for the current period; all validations passed. */
    READY,

    /** Acquired, but validation or approval issues need a look before invoicing. */
    PARTIALLY_READY,

    /** An invoice exists for the current period's batch but has not been delivered. */
    INVOICED,

    /** The current period's invoice has been delivered to the client. */
    SENT,

    /**
     * The current billing period could not be derived (no frequency, no
     * Effective From, or a billing type whose periods come from Billing
     * Occurrences rather than a recurring schedule). The row is shown rather
     * than hidden; {@code currentPeriod} is null and the console should not
     * offer to acquire.
     */
    PERIOD_UNAVAILABLE
}
