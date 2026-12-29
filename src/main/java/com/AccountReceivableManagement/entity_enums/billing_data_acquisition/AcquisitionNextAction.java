package com.AccountReceivableManagement.entity_enums.billing_data_acquisition;

/**
 * The one thing the console should offer for a configuration's current billing
 * period. Derived from {@link AcquisitionViewStatus}; never stored.
 *
 * <p>Sent so the frontend does not have to re-implement the status-to-button
 * mapping and drift from the backend's idea of the workflow.
 */
public enum AcquisitionNextAction {

    /** Acquire a snapshot for the current period. */
    ACQUIRE,

    /** Look at the validation/approval issues before invoicing. */
    REVIEW,

    /** Generate the invoice from the acquired snapshot. */
    GENERATE_INVOICE,

    /** Send the generated invoice to the client. */
    SEND_INVOICE,

    /** Nothing to do: the current period is billed and delivered. */
    NONE;

    public static AcquisitionNextAction of(AcquisitionViewStatus status) {
        if (status == null) {
            return NONE;
        }
        return switch (status) {
            case NOT_ACQUIRED -> ACQUIRE;
            case READY -> GENERATE_INVOICE;
            case PARTIALLY_READY -> REVIEW;
            case INVOICED -> SEND_INVOICE;
            case SENT, PERIOD_UNAVAILABLE -> NONE;
        };
    }
}
