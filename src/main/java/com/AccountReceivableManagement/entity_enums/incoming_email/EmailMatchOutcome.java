package com.AccountReceivableManagement.entity_enums.incoming_email;

/** Result of matching an incoming email to an AR invoice. Anything but EXACT_MATCH goes to manual review. */
public enum EmailMatchOutcome {
    EXACT_MATCH, UNMATCHED, AMBIGUOUS_MATCH, INVALID_CUSTOMER_MATCH
}
