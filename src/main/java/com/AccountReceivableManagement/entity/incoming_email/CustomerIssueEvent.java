package com.AccountReceivableManagement.entity.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueEventType;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Append-only audit history of a customer issue: assignments, status changes, internal notes, resolution and every
 * response delivery attempt (with its outcome). Never updated or deleted.
 */
@Entity
@Table(
        name = "customer_issue_event",
        indexes = @Index(name = "idx_customer_issue_event_issue", columnList = "customer_issue_id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerIssueEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "customer_issue_event_id")
    private UUID customerIssueEventId;

    @Column(name = "customer_issue_id", nullable = false)
    private UUID customerIssueId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private CustomerIssueEventType eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", length = 20, columnDefinition = "VARCHAR(20)")
    private CustomerIssueStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", length = 20, columnDefinition = "VARCHAR(20)")
    private CustomerIssueStatus toStatus;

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
