package com.AccountReceivableManagement.entity_enums.collections;

/**
 * Sending state of one email sent from a customer follow-up. SENT means the SMTP provider accepted the message - never
 * that it reached the inbox (there is no delivery-status evidence). SENDING is recorded, with the Message-ID, before
 * the SMTP call; a row left SENDING (the outcome was lost) may or may not have been sent and is never re-sent
 * automatically. SIMULATED is the local-demo outcome (nothing left the machine). FAILED was rejected and may be retried.
 */
public enum FollowUpEmailStatus {
    SENDING, SENT, SIMULATED, FAILED
}
