package com.AccountReceivableManagement.entity_enums.incoming_email;

/** Audit history entry of a customer issue. */
public enum CustomerIssueEventType {
    CREATED, ASSIGNED, STATUS_CHANGED, NOTE_ADDED, DOCUMENT_ADDED, RESOLUTION_RECORDED, RESOLUTION_APPROVED, RESPONSE_SENT, RESPONSE_FAILED, CLOSED
}
