package com.AccountReceivableManagement.entity.collections;

import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Escalation of a long-overdue invoice to a Finance Manager (automatic by the policy threshold, or raised manually).
 * At most one non-resolved escalation per invoice ({@code active_key} = invoice id while OPEN/ACKNOWLEDGED). Resolved
 * by a manager, or automatically once Payment Tracking shows the invoice fully paid. Never deleted.
 */
@Entity
@Table(
        name = "payment_reminder_escalation",
        uniqueConstraints = @UniqueConstraint(name = "uk_payment_reminder_escalation_active", columnNames = "active_key"),
        indexes = {
                @Index(name = "idx_payment_reminder_escalation_invoice", columnList = "invoice_id"),
                @Index(name = "idx_payment_reminder_escalation_status", columnList = "status")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentReminderEscalation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_reminder_escalation_id")
    private UUID paymentReminderEscalationId;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "receivable_id", nullable = false)
    private UUID receivableId;

    @Column(name = "invoice_number", length = 30)
    private String invoiceNumber;

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    @Column(name = "client_name", length = 255)
    private String clientName;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private ReminderEnums.EscalationStatus status;

    @Column(name = "active_key")
    private UUID activeKey;

    @Column(name = "reason", nullable = false, length = 1000)
    private String reason;

    @Column(name = "automatic", nullable = false)
    private Boolean automatic;

    @Column(name = "days_overdue", nullable = false)
    private Integer daysOverdue;

    @Column(name = "outstanding_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal outstandingAmount;

    @Column(name = "currency_code", length = 10)
    private String currencyCode;

    @Column(name = "reminders_sent", nullable = false)
    private Integer remindersSent;

    @Column(name = "assigned_to_user_id")
    private Long assignedToUserId;

    @Column(name = "assigned_to_name", length = 100)
    private String assignedToName;

    @Column(name = "escalated_at", nullable = false)
    private LocalDateTime escalatedAt;

    @Column(name = "escalated_by", length = 100)
    private String escalatedBy;

    @Column(name = "acknowledged_at")
    private LocalDateTime acknowledgedAt;

    @Column(name = "acknowledged_by", length = 100)
    private String acknowledgedBy;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @Column(name = "resolved_by", length = 100)
    private String resolvedBy;

    @Column(name = "resolution_note", length = 2000)
    private String resolutionNote;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
