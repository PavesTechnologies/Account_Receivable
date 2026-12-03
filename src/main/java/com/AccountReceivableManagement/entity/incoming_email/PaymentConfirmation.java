package com.AccountReceivableManagement.entity.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A client's statement that an invoice was paid, captured from their email for Finance verification. It is NOT a
 * payment: it never changes the invoice, its receivable or any balance. Reported values are only what the client
 * wrote (null when not stated); receipts are the accepted attachments of {@code incomingEmailId}. At most one per
 * incoming email ({@code uk_payment_confirmation_email}).
 */
@Entity
@Table(
        name = "payment_confirmation",
        uniqueConstraints = @UniqueConstraint(name = "uk_payment_confirmation_email", columnNames = "incoming_email_id"),
        indexes = {
                @Index(name = "idx_payment_confirmation_invoice", columnList = "invoice_id"),
                @Index(name = "idx_payment_confirmation_status", columnList = "status")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentConfirmation {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_confirmation_id")
    private UUID paymentConfirmationId;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "invoice_number", length = 30)
    private String invoiceNumber;

    @Column(name = "client_id")
    private UUID clientId;

    @Column(name = "incoming_email_id", nullable = false)
    private UUID incomingEmailId;

    @Column(name = "reported_amount", precision = 19, scale = 2)
    private BigDecimal reportedAmount;

    @Column(name = "reported_currency", length = 10)
    private String reportedCurrency;

    @Column(name = "reported_payment_date")
    private LocalDate reportedPaymentDate;

    @Column(name = "transaction_reference", length = 100)
    private String transactionReference;

    @Column(name = "payment_method", length = 50)
    private String paymentMethod;

    @Column(name = "bank_reference", length = 100)
    private String bankReference;

    @Column(name = "client_remarks", length = 2000)
    private String clientRemarks;

    @Column(name = "receipt_count", nullable = false)
    private Integer receiptCount;

    /** True when the client attached no acceptable receipt. */
    @Column(name = "evidence_missing", nullable = false)
    private Boolean evidenceMissing;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private PaymentConfirmationStatus status;

    // ---- Finance verification (Payment Tracking)

    /** The payment recorded when Finance verified the claim against the bank credit. */
    @Column(name = "payment_id")
    private UUID paymentId;

    @Column(name = "verified_by", length = 100)
    private String verifiedBy;

    @Column(name = "verified_by_user_id")
    private Long verifiedByUserId;

    @Column(name = "verified_at")
    private LocalDateTime verifiedAt;

    @Column(name = "verification_remarks", length = 2000)
    private String verificationRemarks;

    @Column(name = "rejection_reason", length = 2000)
    private String rejectionReason;

    @Column(name = "rejected_by", length = 100)
    private String rejectedBy;

    @Column(name = "rejected_at")
    private LocalDateTime rejectedAt;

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
