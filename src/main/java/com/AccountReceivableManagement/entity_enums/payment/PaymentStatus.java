package com.AccountReceivableManagement.entity_enums.payment;

/** Lifecycle of a recorded payment. Only POSTED payments can be allocated and affect outstanding balances; REVERSED keeps the record. */
public enum PaymentStatus {
    DRAFT, PENDING_APPROVAL, APPROVED, POSTED, REJECTED, REVERSED
}
