package com.AccountReceivableManagement.entity_enums.incoming_email;

/** State of an issue's resolution response, kept separate from the issue status. */
public enum IssueResolutionStatus {
    NONE, RESOLUTION_DRAFT, RESOLUTION_APPROVED, RESPONSE_SENT, DELIVERY_FAILED
}
