package com.AccountReceivableManagement.entity_enums.payment;

/** Audit history entry of a payment. */
public enum PaymentEventType {
    CREATED, UPDATED, SUBMITTED, APPROVED, REJECTED, POSTED, ALLOCATED, UNALLOCATED, REVERSAL_REQUESTED, REVERSAL_REJECTED, REVERSED, DOCUMENT_ADDED, TDS_RECORDED, TDS_REVERSED
}
