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
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/** Append-only audit history of reminder, escalation and policy actions: what, who, when. Never updated or deleted. */
@Entity
@Table(name = "payment_reminder_event", indexes = {
        @Index(name = "idx_payment_reminder_event_invoice", columnList = "invoice_id, occurred_at"),
        @Index(name = "idx_payment_reminder_event_reminder", columnList = "payment_reminder_id")
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentReminderEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_reminder_event_id")
    private UUID paymentReminderEventId;

    @Column(name = "invoice_id")
    private UUID invoiceId;

    @Column(name = "payment_reminder_id")
    private UUID paymentReminderId;

    @Column(name = "payment_reminder_escalation_id")
    private UUID paymentReminderEscalationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private ReminderEnums.ReminderEventType eventType;

    @Column(name = "note", length = 4000)
    private String note;

    @Column(name = "actor_user_id")
    private Long actorUserId;

    @Column(name = "actor_name", length = 100)
    private String actorName;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    @PrePersist
    public void prePersist() {
        if (occurredAt == null) {
            occurredAt = LocalDateTime.now();
        }
    }
}
