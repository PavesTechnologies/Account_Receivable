package com.AccountReceivableManagement.entity.collections;

import com.AccountReceivableManagement.entity_enums.collections.CommunicationChannel;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A planned or completed customer communication about receivables, optionally tied to an invoice and/or a payment
 * commitment of the same customer. Never deleted: COMPLETED keeps its outcome, CANCELLED its reason. Nothing is sent
 * automatically - the follow-up is a task for the assigned Finance user.
 */
@Entity
@Table(
        name = "customer_follow_up",
        uniqueConstraints = @UniqueConstraint(name = "uk_customer_follow_up_idempotency", columnNames = "idempotency_key"),
        indexes = {
                @Index(name = "idx_follow_up_client", columnList = "client_id"),
                @Index(name = "idx_follow_up_status_date", columnList = "status, scheduled_date"),
                @Index(name = "idx_follow_up_assignee", columnList = "assigned_to_user_id"),
                @Index(name = "idx_follow_up_promise", columnList = "payment_promise_id")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerFollowUp {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "customer_follow_up_id")
    private UUID customerFollowUpId;

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    @Column(name = "client_name", length = 255)
    private String clientName;

    @Column(name = "invoice_id")
    private UUID invoiceId;

    @Column(name = "invoice_number", length = 30)
    private String invoiceNumber;

    @Column(name = "payment_promise_id")
    private UUID paymentPromiseId;

    @Column(name = "assigned_to_user_id")
    private Long assignedToUserId;

    @Column(name = "assigned_to_name", length = 100)
    private String assignedToName;

    @Column(name = "scheduled_date", nullable = false)
    private LocalDate scheduledDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "communication_channel", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private CommunicationChannel communicationChannel;

    @Column(name = "subject", nullable = false, length = 255)
    private String subject;

    @Column(name = "notes", length = 4000)
    private String notes;

    @Column(name = "outcome", length = 4000)
    private String outcome;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private FollowUpStatus status;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "completed_by", length = 100)
    private String completedBy;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @Column(name = "cancelled_by", length = 100)
    private String cancelledBy;

    @Column(name = "cancel_reason", length = 1000)
    private String cancelReason;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "created_by", length = 100)
    private String createdBy;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "updated_by", length = 100)
    private String updatedBy;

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
