package com.AccountReceivableManagement.entity_enums.collections;

/** Audit history entry of a customer follow-up. */
public enum FollowUpEventType {
    CREATED, UPDATED, RESCHEDULED, ASSIGNED, STARTED, COMPLETED, CANCELLED,
    // Email communication (names fit the VARCHAR(20) event_type column)
    EMAIL_SEND_REQUESTED, EMAIL_SENT, EMAIL_SEND_FAILED, REPLY_RECEIVED,
    // an overdue internal task (TDS acceptance review) escalated to a Finance Manager
    ESCALATED
}
