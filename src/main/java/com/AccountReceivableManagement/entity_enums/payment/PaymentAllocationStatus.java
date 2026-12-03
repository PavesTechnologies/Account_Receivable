package com.AccountReceivableManagement.entity_enums.payment;

/** ACTIVE allocations reduce the invoice balance; UNALLOCATED and REVERSED ones are kept as history only. */
public enum PaymentAllocationStatus {
    ACTIVE, UNALLOCATED, REVERSED
}
