package com.AccountReceivableManagement.entity.projectbilling_config;

import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingAuditAction;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Append-only audit trail for everything that belongs to a billing configuration: the configuration row
 * itself and its child records (T&amp;M rate cards, discount periods, ...). One row per changed field, plus
 * one field-less row per whole-record action (create, supersede, deactivate), so a reviewer can read what
 * changed, who changed it and when, without diffing anything.
 *
 * <p>Deliberately generic: {@code entityType} + {@code entityId} name the audited record and
 * {@code billingConfigurationId} always names the configuration it belongs to, so the whole history of one
 * billing setup is a single indexed read. References are plain ids, not JPA relationships - the same
 * convention {@code InvoiceApprovalHistory} and {@code SoftwareBillingHistory} use: this table only records
 * history, it never owns or cascades with the rows it describes, and a superseded or deleted child must not
 * take its audit trail with it.</p>
 *
 * <p>This is NOT {@code BillingConfigurationSnapshot}, which keeps the single latest pre-edit state so a
 * rejected edit can be restored. That one is working state and is overwritten and restored; this one is
 * permanent and never updated.</p>
 */
@Entity
@Table(
        name = "billing_configuration_audit",
        indexes = {
                @Index(
                        name = "idx_billing_config_audit_config",
                        columnList = "billing_configuration_id, performed_at"
                ),
                @Index(
                        name = "idx_billing_config_audit_entity",
                        columnList = "entity_type, entity_id"
                )
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BillingConfigurationAudit {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "audit_id")
    private UUID auditId;

    /** The billing configuration the audited record belongs to; never null, including for child records. */
    @Column(name = "billing_configuration_id", nullable = false)
    private UUID billingConfigurationId;

    /** Which table the audited record lives in, e.g. {@code BILLING_CONFIGURATION}, {@code BILLING_TM_RATE_CARD}. */
    @Column(name = "entity_type", nullable = false, length = 60)
    private String entityType;

    /** Primary key of the audited record. Equals {@code billingConfigurationId} for the configuration itself. */
    @Column(name = "entity_id", nullable = false)
    private UUID entityId;

    /*
     * columnDefinition forced to VARCHAR for the same reason as Invoice.status: Hibernate 6's MySQLDialect
     * otherwise maps @Enumerated(STRING) to a native MySQL ENUM(...) frozen to the constants that existed when
     * the table was created, which breaks the instant a new action is added.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private BillingAuditAction action;

    /** The changed property, e.g. {@code effectiveFrom}. Null on a whole-record row (created, superseded, ...). */
    @Column(name = "field_name", length = 100)
    private String fieldName;

    @Column(name = "old_value", length = 1000)
    private String oldValue;

    @Column(name = "new_value", length = 1000)
    private String newValue;

    /** Free-text context, e.g. which rate card superseded which. */
    @Column(name = "remarks", length = 500)
    private String remarks;

    /** Readable label of who acted; {@code SYSTEM} for automatic billing. */
    @Column(name = "performed_by", nullable = false, length = 150)
    private String performedBy;

    /** Stable UMS id of the user who acted; null when the system acted. */
    @Column(name = "performed_by_user_id")
    private Long performedByUserId;

    @Column(name = "performed_at", nullable = false)
    private LocalDateTime performedAt;
}
