package com.AccountReceivableManagement.entity.collections;

import com.AccountReceivableManagement.entity_enums.collections.FollowUpEventType;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Append-only audit history of a customer follow-up: what changed (previous and new values in {@code note}), who, when.
 * Never updated or deleted.
 */
@Entity
@Table(name = "customer_follow_up_event", indexes = @Index(name = "idx_follow_up_event_follow_up", columnList = "customer_follow_up_id"))
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerFollowUpEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "customer_follow_up_event_id")
    private UUID customerFollowUpEventId;

    @Column(name = "customer_follow_up_id", nullable = false)
    private UUID customerFollowUpId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private FollowUpEventType eventType;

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
