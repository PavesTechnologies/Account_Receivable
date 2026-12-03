package com.AccountReceivableManagement.entity.collections;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One automatic reminder point, relative to the invoice due date: {@code offsetDays} &lt; 0 before the due date, 0 on
 * it, &gt; 0 overdue (e.g. -7, 0, 3, 7, 15). Rows are never deleted - a removed point is deactivated - so reminders
 * keep referring to the rule that produced them; re-adding the same offset reactivates its row.
 */
@Entity
@Table(name = "payment_reminder_rule",
        uniqueConstraints = @UniqueConstraint(name = "uk_payment_reminder_rule_offset",
                columnNames = {"payment_reminder_policy_id", "offset_days"}))
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentReminderRule {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_reminder_rule_id")
    private UUID paymentReminderRuleId;

    @Column(name = "payment_reminder_policy_id", nullable = false)
    private UUID paymentReminderPolicyId;

    @Column(name = "offset_days", nullable = false)
    private Integer offsetDays;

    @Column(name = "active", nullable = false)
    private Boolean active;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "deactivated_at")
    private LocalDateTime deactivatedAt;

    @PrePersist
    public void prePersist() {
        createdAt = LocalDateTime.now();
    }
}
