package com.AccountReceivableManagement.entity_enums.incoming_email;

/** Rule-based classification of a client reply; UNCLASSIFIED always goes to manual review. */
public enum EmailClassification {
    PAYMENT_COMPLETED, PAYMENT_NOT_COMPLETED, UNCLASSIFIED
}
