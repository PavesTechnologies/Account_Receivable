package com.AccountReceivableManagement.entity_enums.incoming_email;

/**
 * A client's payment claim. PENDING_VERIFICATION until Finance checks it against the actual bank credit:
 * VERIFIED (a payment record was created from it) or REJECTED (with a reason). The confirmation itself never changes
 * an invoice, a receivable or a balance - only a posted, allocated payment does.
 */
public enum PaymentConfirmationStatus {
    PENDING_VERIFICATION, VERIFIED, REJECTED
}
