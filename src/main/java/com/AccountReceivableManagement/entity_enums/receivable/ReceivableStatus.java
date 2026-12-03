package com.AccountReceivableManagement.entity_enums.receivable;

/**
 * Payment state of one {@code Receivable} - i.e. of its invoice, kept apart from the invoice's approval and delivery
 * status. Starts OUTSTANDING when the invoice is dispatched (open: nothing posted). Payment Tracking recomputes it
 * from the ACTIVE allocations of POSTED payments: PARTIALLY_PAID while a balance remains, SETTLED (paid) at zero,
 * back to OUTSTANDING/PARTIALLY_PAID when an allocation is undone or its payment reversed. Whether a receivable is
 * outstanding is still decided by its balance.
 */
public enum ReceivableStatus {
    OUTSTANDING,
    PARTIALLY_PAID,
    SETTLED
}
