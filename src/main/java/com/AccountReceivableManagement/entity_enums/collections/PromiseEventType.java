package com.AccountReceivableManagement.entity_enums.collections;

/** Audit history entry of a payment commitment. {@code STATUS_CHANGED}: a derived status transition was observed. */
public enum PromiseEventType {
    CREATED, UPDATED, ASSIGNED, CANCELLED, CLOSED, STATUS_CHANGED
}
