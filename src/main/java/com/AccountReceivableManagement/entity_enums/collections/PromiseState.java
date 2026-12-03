package com.AccountReceivableManagement.entity_enums.collections;

/** Stored lifecycle of a payment commitment schedule. Only OPEN schedules are tracked live; CLOSED and CANCELLED keep their figures frozen as of closing. */
public enum PromiseState {
    OPEN, CLOSED, CANCELLED
}
