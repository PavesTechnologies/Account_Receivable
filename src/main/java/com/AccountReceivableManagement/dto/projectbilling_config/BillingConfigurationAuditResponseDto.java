package com.AccountReceivableManagement.dto.projectbilling_config;

import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingAuditAction;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One entry of a billing configuration's audit trail: either a single changed field
 * ({@code fieldName} set, with its old and new value) or a whole-record action
 * ({@code fieldName} null, the action and {@code remarks} carrying the meaning).
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class BillingConfigurationAuditResponseDto {

    private UUID auditId;

    /** Which table the audited record lives in, e.g. {@code BILLING_TM_RATE_CARD}. */
    private String entityType;

    /** Primary key of the audited record. Equals the configuration id for the configuration itself. */
    private UUID entityId;

    private BillingAuditAction action;

    /** The changed property, e.g. {@code effectiveFrom}; null on a whole-record entry. */
    private String fieldName;

    private String oldValue;

    private String newValue;

    private String remarks;

    /** Readable label of who acted; {@code SYSTEM} for automatic billing. */
    private String performedBy;

    /** Stable UMS id of the user who acted; null when the system acted. */
    private Long performedByUserId;

    private LocalDateTime performedAt;
}
