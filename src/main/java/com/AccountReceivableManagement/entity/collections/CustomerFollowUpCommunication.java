package com.AccountReceivableManagement.entity.collections;

import com.AccountReceivableManagement.entity_enums.collections.FollowUpEmailStatus;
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

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One email Finance sent to the customer from a customer follow-up, through the existing SMTP service. A follow-up may
 * have many. The exact subject and body sent are kept; the Message-ID is generated and stored BEFORE the SMTP call, so
 * a customer reply ({@code In-Reply-To}/{@code References}) can always be matched to it. Customer replies stay in
 * {@code incoming_email} (the Email Response page) and point here through
 * {@code incoming_email.related_follow_up_communication_id}. Never deleted; nothing here affects any balance.
 */
@Entity
@Table(
        name = "customer_follow_up_communication",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_follow_up_comm_message_id", columnNames = "message_id"),
                @UniqueConstraint(name = "uk_follow_up_comm_idempotency", columnNames = "idempotency_key")
        },
        indexes = @Index(name = "idx_follow_up_comm_follow_up", columnList = "customer_follow_up_id, created_at")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerFollowUpCommunication {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "customer_follow_up_communication_id")
    private UUID customerFollowUpCommunicationId;

    @Column(name = "customer_follow_up_id", nullable = false)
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

    @Column(name = "recipient_email", nullable = false, length = 320)
    private String recipientEmail;

    /** Comma-separated; only addresses already registered for this customer are accepted. */
    @Column(name = "cc_addresses", length = 2000)
    private String ccAddresses;

    @Column(name = "subject", nullable = false, length = 255)
    private String subject;

    @Column(name = "body", nullable = false, columnDefinition = "TEXT")
    private String body;

    /** RFC 5322 Message-ID ({@code <...>}) used for the SMTP message; also the conversation id of the thread. */
    @Column(name = "message_id", nullable = false, length = 512)
    private String messageId;

    @Enumerated(EnumType.STRING)
    @Column(name = "sending_status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private FollowUpEmailStatus sendingStatus;

    @Column(name = "failure_reason", length = 1000)
    private String failureReason;

    @Column(name = "attempts", nullable = false)
    private Integer attempts;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "requested_by", length = 100)
    private String requestedBy;

    @Column(name = "requested_by_user_id")
    private Long requestedByUserId;

    @Column(name = "last_attempt_at")
    private LocalDateTime lastAttemptAt;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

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
