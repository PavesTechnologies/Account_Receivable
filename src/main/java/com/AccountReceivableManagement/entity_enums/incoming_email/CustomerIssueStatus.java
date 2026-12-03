package com.AccountReceivableManagement.entity_enums.incoming_email;

/** Investigation state of an invoice-linked customer issue. RESOLVED, RESPONSE_SENT and CLOSED are set only by their own actions. */
public enum CustomerIssueStatus {
    OPEN, ASSIGNED, UNDER_REVIEW, ACTION_REQUIRED, RESOLVED, RESPONSE_SENT, CLOSED
}
