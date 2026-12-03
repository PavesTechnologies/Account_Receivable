package com.AccountReceivableManagement.config.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code ar.payments.*}. No Finance approval policy for payments exists in the system, so both switches are off by
 * default: the Finance Executive who verified the bank credit records and posts the payment (the agreed basic
 * workflow). Turning a switch on - a Finance decision - adds a Finance Manager approval with maker-checker before
 * posting, respectively before a reversal takes effect. No monetary thresholds are applied.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ar.payments")
public class PaymentProperties {

    /** A payment must be approved by a Finance Manager (not its recorder or verifier) before it can be posted. */
    private boolean approvalRequired = false;

    /** A payment reversal must be approved by a Finance Manager (not its requester) before it takes effect. */
    private boolean reversalApprovalRequired = false;
}
