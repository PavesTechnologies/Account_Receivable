package com.AccountReceivableManagement.entity.collections;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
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

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The payment reminder policy (one row, key {@code DEFAULT}), managed by Finance Managers: whether reminders are sent
 * automatically, frequency limits, commitment handling, escalation and the three email templates. The reminder points
 * themselves are {@link PaymentReminderRule}s. Until a manager saves it, built-in defaults apply with automatic
 * sending OFF.
 */
@Entity
@Table(name = "payment_reminder_policy",
        uniqueConstraints = @UniqueConstraint(name = "uk_payment_reminder_policy_key", columnNames = "policy_key"))
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentReminderPolicy {

    public static final String DEFAULT_KEY = "DEFAULT";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_reminder_policy_id")
    private UUID paymentReminderPolicyId;

    @Column(name = "policy_key", nullable = false, length = 30)
    private String policyKey;

    /** The scheduler schedules and sends reminders only when true. Manual reminders work either way. */
    @Column(name = "automatic_enabled", nullable = false)
    private Boolean automaticEnabled;

    /** No reminder for an invoice within this many days of its last SENT reminder. */
    @Column(name = "min_interval_days", nullable = false)
    private Integer minIntervalDays;

    /** At most this many SENT reminders per invoice. */
    @Column(name = "max_reminders_per_invoice", nullable = false)
    private Integer maxRemindersPerInvoice;

    /** SMTP attempts per reminder before it stays FAILED. */
    @Column(name = "max_send_attempts", nullable = false)
    private Integer maxSendAttempts;

    /** No reminder while an open commitment is PENDING or PARTIALLY_FULFILLED (within its agreed dates). */
    @Column(name = "pause_while_commitment_active", nullable = false)
    private Boolean pauseWhileCommitmentActive;

    @Column(name = "escalation_enabled", nullable = false)
    private Boolean escalationEnabled;

    /** An invoice at least this many days overdue (and still outstanding) is escalated. */
    @Column(name = "escalation_days_overdue", nullable = false)
    private Integer escalationDaysOverdue;

    @Column(name = "escalation_assignee_user_id")
    private Long escalationAssigneeUserId;

    @Column(name = "escalation_assignee_name", length = 100)
    private String escalationAssigneeName;

    @Column(name = "upcoming_subject", nullable = false, length = 255)
    private String upcomingSubject;

    @Column(name = "upcoming_body", nullable = false, columnDefinition = "TEXT")
    private String upcomingBody;

    @Column(name = "due_subject", nullable = false, length = 255)
    private String dueSubject;

    @Column(name = "due_body", nullable = false, columnDefinition = "TEXT")
    private String dueBody;

    @Column(name = "overdue_subject", nullable = false, length = 255)
    private String overdueSubject;

    @Column(name = "overdue_body", nullable = false, columnDefinition = "TEXT")
    private String overdueBody;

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
