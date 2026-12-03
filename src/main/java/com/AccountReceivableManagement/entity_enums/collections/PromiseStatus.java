package com.AccountReceivableManagement.entity_enums.collections;

/**
 * Derived fulfilment status of a commitment (schedule or installment), computed from posted allocations and the
 * business date. {@code FULFILLED_LATE}: fully paid, but only after the promised date had been missed - the broken
 * promise is kept on record instead of being overwritten by {@code FULFILLED}.
 */
public enum PromiseStatus {
    PENDING, PARTIALLY_FULFILLED, FULFILLED, FULFILLED_LATE, BROKEN_PROMISE, CANCELLED
}
