package com.AccountReceivableManagement.entity.collections;

import com.AccountReceivableManagement.entity_enums.collections.PromiseEventType;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Append-only audit history of a payment commitment: what changed (previous and new values in {@code note}), who, when.
 * Never updated or deleted.
 */
@Entity
@Table(name = "payment_promise_event", indexes = @Index(name = "idx_promise_event_promise", columnList = "payment_promise_id"))
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentPromiseEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_promise_event_id")
    private UUID paymentPromiseEventId;

    @Column(name = "payment_promise_id", nullable = false)
    private UUID paymentPromiseId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private PromiseEventType eventType;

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
