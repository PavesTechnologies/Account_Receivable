package com.AccountReceivableManagement.entity.payment;

import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A payment actually received from a client, recorded by Finance after checking the bank credit. Only a POSTED
 * payment can be allocated to invoices and so affect outstanding balances; the part not allocated is the client's
 * unapplied (on-account) cash. A posted payment is never deleted or edited: it is REVERSED, with its history kept.
 * <p>
 * Duplicate protection at the database level: {@code uk_payment_reference_key} on {@code (client, normalized
 * transaction reference)} while the payment is live (the key is cleared when it is rejected or reversed),
 * {@code uk_payment_confirmation} (one non-rejected payment per client confirmation) and
 * {@code uk_payment_idempotency_key}.
 */
@Entity
@Table(
        name = "payment",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_payment_reference_key", columnNames = "reference_key"),
                @UniqueConstraint(name = "uk_payment_confirmation", columnNames = "confirmation_key"),
                @UniqueConstraint(name = "uk_payment_idempotency_key", columnNames = "idempotency_key")
        },
        indexes = {
                @Index(name = "idx_payment_client", columnList = "client_id"),
                @Index(name = "idx_payment_status", columnList = "status")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_id")
    private UUID paymentId;

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    @Column(name = "client_name", length = 255)
    private String clientName;

    @Column(name = "payment_date", nullable = false)
    private LocalDate paymentDate;

    @Column(name = "value_date")
    private LocalDate valueDate;

    @Column(name = "amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "currency_code", nullable = false, length = 10)
    private String currencyCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_method", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private PaymentMethod paymentMethod;

    @Column(name = "bank_account_reference", length = 100)
    private String bankAccountReference;

    /** Transaction reference / UTR / cheque number as given by the bank. */
    @Column(name = "transaction_reference", length = 100)
    private String transactionReference;

    /** {@code <client>:<normalized reference>} while the payment is live; null otherwise (and without a reference). */
    @Column(name = "reference_key", length = 160)
    private String referenceKey;

    @Column(name = "payer_name", length = 255)
    private String payerName;

    @Column(name = "payer_details", length = 500)
    private String payerDetails;

    /** The client's emailed confirmation this payment verifies, if any. */
    @Column(name = "payment_confirmation_id")
    private UUID paymentConfirmationId;

    /** The confirmation id while this payment is not rejected - at most one live payment per confirmation. */
    @Column(name = "confirmation_key")
    private UUID confirmationKey;

    @Column(name = "remarks", length = 2000)
    private String remarks;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private PaymentStatus status;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "created_by", length = 100)
    private String createdBy;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    /** Who checked the bank credit (the recorder for manual entries, the reviewer for client confirmations). */
    @Column(name = "verified_by", length = 100)
    private String verifiedBy;

    @Column(name = "verified_by_user_id")
    private Long verifiedByUserId;

    @Column(name = "verified_at")
    private LocalDateTime verifiedAt;

    @Column(name = "verification_remarks", length = 2000)
    private String verificationRemarks;

    @Column(name = "submitted_at")
    private LocalDateTime submittedAt;

    @Column(name = "approved_by", length = 100)
    private String approvedBy;

    @Column(name = "approved_by_user_id")
    private Long approvedByUserId;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "approval_comment", length = 1000)
    private String approvalComment;

    @Column(name = "rejected_by", length = 100)
    private String rejectedBy;

    @Column(name = "rejected_at")
    private LocalDateTime rejectedAt;

    @Column(name = "rejection_reason", length = 1000)
    private String rejectionReason;

    @Column(name = "posted_by", length = 100)
    private String postedBy;

    @Column(name = "posted_by_user_id")
    private Long postedByUserId;

    @Column(name = "posted_at")
    private LocalDateTime postedAt;

    @Column(name = "reversed_at")
    private LocalDateTime reversedAt;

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
