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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One payment reminder for one sent invoice: scheduled (automatically by a rule, or manually), then sent through the
 * existing SMTP service, cancelled, or skipped. Keeps what was actually sent (recipient, subject, body, the outstanding
 * balance at that moment) and the Message-ID, which is recorded before the SMTP call. Never deleted. Nothing here
 * changes an invoice, a payment, a balance or a commitment.
 * <p>
 * Duplicate prevention: {@code dedupe_key} = invoice + rule for automatic reminders (one per reminder point, whatever
 * the number of scheduler instances); {@code idempotency_key} for manual requests; a conditional UPDATE claims a
 * reminder for sending, so it is never sent by two processes.
 */
@Entity
@Table(
        name = "payment_reminder",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_payment_reminder_dedupe", columnNames = "dedupe_key"),
                @UniqueConstraint(name = "uk_payment_reminder_idempotency", columnNames = "idempotency_key"),
                @UniqueConstraint(name = "uk_payment_reminder_message_id", columnNames = "message_id")
        },
        indexes = {
                @Index(name = "idx_payment_reminder_invoice", columnList = "invoice_id, created_at"),
                @Index(name = "idx_payment_reminder_status_date", columnList = "status, scheduled_date"),
                @Index(name = "idx_payment_reminder_client", columnList = "client_id")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentReminder {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_reminder_id")
    private UUID paymentReminderId;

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

    /** The rule that scheduled it; null for a manual reminder. */
    @Column(name = "payment_reminder_rule_id")
    private UUID paymentReminderRuleId;

    @Column(name = "offset_days")
    private Integer offsetDays;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private ReminderEnums.ReminderTrigger triggerType;

    @Enumerated(EnumType.STRING)
    @Column(name = "stage", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private ReminderEnums.ReminderStage stage;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private ReminderEnums.ReminderStatus status;

    @Column(name = "scheduled_date", nullable = false)
    private LocalDate scheduledDate;

    @Column(name = "due_date")
    private LocalDate dueDate;

    /** Finance's own text for a manual reminder (else the policy template is used at sending). */
    @Column(name = "custom_subject", length = 255)
    private String customSubject;

    @Column(name = "custom_body", columnDefinition = "TEXT")
    private String customBody;

    // ---- what was sent (filled when sending)
    @Column(name = "recipient_email", length = 320)
    private String recipientEmail;

    @Column(name = "subject", length = 255)
    private String subject;

    @Column(name = "body", columnDefinition = "TEXT")
    private String body;

    @Column(name = "currency_code", length = 10)
    private String currencyCode;

    /** The outstanding balance (Payment Tracking) used in the email. */
    @Column(name = "outstanding_at_send", precision = 19, scale = 2)
    private BigDecimal outstandingAtSend;

    @Column(name = "message_id", length = 512)
    private String messageId;

    @Column(name = "attempts", nullable = false)
    private Integer attempts;

    @Column(name = "last_attempt_at")
    private LocalDateTime lastAttemptAt;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    @Column(name = "failure_reason", length = 1000)
    private String failureReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "skip_reason", length = 30, columnDefinition = "VARCHAR(30)")
    private ReminderEnums.IneligibleReason skipReason;

    /** Why a manual send went ahead despite an active commitment or the interval (audited). */
    @Column(name = "override_reason", length = 500)
    private String overrideReason;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @Column(name = "cancelled_by", length = 100)
    private String cancelledBy;

    @Column(name = "cancel_reason", length = 1000)
    private String cancelReason;

    @Column(name = "dedupe_key", length = 100)
    private String dedupeKey;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "created_by", length = 100)
    private String createdBy;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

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
        if (attempts == null) {
            attempts = 0;
        }
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
