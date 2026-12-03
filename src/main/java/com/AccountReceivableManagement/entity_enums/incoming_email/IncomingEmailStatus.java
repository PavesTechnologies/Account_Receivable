package com.AccountReceivableManagement.entity_enums.incoming_email;

/** Processing state of one incoming email. Only PROCESSED, MANUAL_REVIEW and IGNORED are final. */
public enum IncomingEmailStatus {
    RECEIVED, PROCESSING, PROCESSED, MANUAL_REVIEW, FAILED, IGNORED
}
