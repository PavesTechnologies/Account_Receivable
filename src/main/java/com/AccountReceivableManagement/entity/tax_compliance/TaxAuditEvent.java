package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Append-only audit history of every tax configuration, LUT, customer tax profile, TDS deduction / reconciliation and
 * GST return action: who did what, when, from which state to which, with the business remark. Never updated.
 */
@Entity
@Table(
        name = "tax_audit_event",
        indexes = @Index(name = "idx_tax_audit_record", columnList = "record_type, record_id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaxAuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "tax_audit_event_id")
    private UUID taxAuditEventId;

    @Enumerated(EnumType.STRING)
    @Column(name = "record_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private TaxRecordType recordType;

    @Column(name = "record_id", nullable = false)
    private UUID recordId;

    @Column(name = "action", nullable = false, length = 40)
    private String action;

    @Column(name = "from_state", length = 40)
    private String fromState;

    @Column(name = "to_state", length = 40)
    private String toState;

    @Column(name = "note", length = 2000)
    private String note;

    @Column(name = "actor_user_id")
    private Long actorUserId;

    @Column(name = "actor_name", length = 100)
    private String actorName;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    @PrePersist
    void prePersist() {
        if (occurredAt == null) {
            occurredAt = LocalDateTime.now();
        }
    }
}
