package com.AccountReceivableManagement.entity.receivable;

import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A credit note, debit note or write-off against one sent invoice (its receivable). Created by Finance, effective only
 * once a Finance Manager other than the maker approves it. Settlement rule everywhere in AR:
 * <pre>
 * outstanding = invoice total + APPROVED debit notes
 *             - posted cash - ACTIVE customer TDS - APPROVED credit notes - APPROVED write-offs     (never below 0)
 * </pre>
 * The invoice and its receivable's {@code invoice_amount} are never changed. Credit / debit notes carry GST at the
 * original invoice's rates and are reported in GSTR-1 (CDNR / CDNUR) through a frozen tax snapshot; a write-off has
 * no GST effect. Nothing is deleted: a rejected or cancelled adjustment keeps its row.
 */
@Entity
@Table(
        name = "receivable_adjustment",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_receivable_adjustment_number", columnNames = "adjustment_number"),
                @UniqueConstraint(name = "uk_receivable_adjustment_idempotency", columnNames = "idempotency_key")
        },
        indexes = {
                @Index(name = "idx_receivable_adjustment_receivable", columnList = "receivable_id, status"),
                @Index(name = "idx_receivable_adjustment_invoice", columnList = "invoice_id"),
                @Index(name = "idx_receivable_adjustment_client", columnList = "client_id"),
                @Index(name = "idx_receivable_adjustment_effective", columnList = "receivable_id, approved_at, cancelled_at")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReceivableAdjustment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "receivable_adjustment_id")
    private UUID receivableAdjustmentId;

    @Column(name = "adjustment_number", nullable = false, length = 40)
    private String adjustmentNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "adjustment_type", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private ReceivableAdjustmentType adjustmentType;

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

    @Column(name = "currency_code", nullable = false, length = 10)
    private String currencyCode;

    @Column(name = "document_date", nullable = false)
    private LocalDate documentDate;

    @Column(name = "reason", nullable = false, length = 1000)
    private String reason;

    /** Taxable value (credit / debit note) or written-off amount (write-off). */
    @Column(name = "taxable_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal taxableAmount;

    @Column(name = "cgst_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal cgstAmount;

    @Column(name = "sgst_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal sgstAmount;

    @Column(name = "igst_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal igstAmount;

    @Column(name = "cess_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal cessAmount;

    @Column(name = "total_gst", nullable = false, precision = 19, scale = 2)
    private BigDecimal totalGst;

    /** Effect on the receivable: taxable + GST (credit / debit note) or the written-off amount. */
    @Column(name = "total_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal totalAmount;

    /** How the GST split was derived: INVOICE_TAX_SNAPSHOT, INVOICE_TAX_PROPORTION or NONE (write-off). */
    @Column(name = "gst_basis", nullable = false, length = 30)
    private String gstBasis;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private ReceivableAdjustmentStatus status;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "created_by", length = 100)
    private String createdBy;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "approved_by", length = 100)
    private String approvedBy;

    @Column(name = "approved_by_user_id")
    private Long approvedByUserId;

    /** When it started to affect the balance (as-of reporting). */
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

    @Column(name = "cancelled_by", length = 100)
    private String cancelledBy;

    @Column(name = "cancelled_by_user_id")
    private Long cancelledByUserId;

    /** When it stopped affecting the balance (as-of reporting). */
    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @Column(name = "cancellation_reason", length = 1000)
    private String cancellationReason;

    @Version
    @Column(name = "version")
    private Long version;

    @PrePersist
    void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }

    /** Signed effect on the outstanding balance while APPROVED: positive reduces it, negative (debit note) raises it. */
    public BigDecimal balanceReduction() {
        return adjustmentType == ReceivableAdjustmentType.DEBIT_NOTE ? totalAmount.negate() : totalAmount;
    }
}
