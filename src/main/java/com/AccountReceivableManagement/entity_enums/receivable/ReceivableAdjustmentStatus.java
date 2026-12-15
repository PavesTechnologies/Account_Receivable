package com.AccountReceivableManagement.entity_enums.receivable;

/**
 * Maker-checker lifecycle of a receivable adjustment. Only APPROVED adjustments change a balance; CANCELLED is an
 * approved adjustment taken back (kept as history, never deleted).
 */
public enum ReceivableAdjustmentStatus {
    PENDING_APPROVAL, APPROVED, REJECTED, CANCELLED
}
