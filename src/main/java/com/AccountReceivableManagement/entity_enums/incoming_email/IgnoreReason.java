package com.AccountReceivableManagement.entity_enums.incoming_email;

/** Why an incoming email was not processed as a client reply. */
public enum IgnoreReason {
    BOUNCE, AUTO_REPLY, SELF_SENT, DUPLICATE_MESSAGE_ID, UNRELATED
}
