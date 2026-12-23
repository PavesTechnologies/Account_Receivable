package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsReconciliationStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Tax the customer deducted at source from what it owed on one invoice and deposited with the government on the
 * company's behalf. An ACTIVE deduction settles that part of the invoice exactly like posted cash does
 * (outstanding = invoice total - ACTIVE allocations of POSTED payments - ACTIVE TDS deductions) and is, at the same
 * time, a TDS receivable to be proven by Form 16A / Form 26AS. Nothing is deleted: a reversed deduction keeps its row
 * (status REVERSED) and its audit history.
 * <p>
 * A claim awaiting Finance acceptance (PENDING_ACCEPTANCE) or rejected (REJECTED) settles nothing.
 * <p>
 * Duplicate protection: {@code uk_customer_tds_active} on {@code active_key} = {@code <invoice>:<payment>} while the
 * deduction is ACTIVE or PENDING_ACCEPTANCE (one live TDS settlement per invoice per payment; cleared on reversal) and
 * {@code uk_customer_tds_idempotency}. The service also caps the cumulative TDS base of an invoice at its TDS-able
 * value, so the same deduction cannot be recorded twice through different payments.
 */
@Entity
@Table(
        name = "customer_tds_deduction",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_customer_tds_active", columnNames = "active_key"),
                @UniqueConstraint(name = "uk_customer_tds_idempotency", columnNames = "idempotency_key")
        },
        indexes = {
                @Index(name = "idx_customer_tds_receivable", columnList = "receivable_id"),
                @Index(name = "idx_customer_tds_invoice", columnList = "invoice_id"),
                @Index(name = "idx_customer_tds_payment", columnList = "payment_id"),
                @Index(name = "idx_customer_tds_client_fy", columnList = "client_id, financial_year, quarter"),
                @Index(name = "idx_customer_tds_recon", columnList = "reconciliation_status"),
                // As-of reconstruction, as for payment_allocation (V22).
                @Index(name = "idx_customer_tds_effective", columnList = "receivable_id, recorded_at, reversed_at")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerTdsDeduction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "tds_deduction_id")
    private UUID tdsDeductionId;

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

    /** The bank receipt this deduction accompanied; null for a TDS-only settlement. */
    @Column(name = "payment_id")
    private UUID paymentId;

    /** The cash allocation recorded with it in the same request, if any. */
    @Column(name = "payment_allocation_id")
    private UUID paymentAllocationId;

    @Column(name = "currency_code", nullable = false, length = 10)
    private String currencyCode;

    @Column(name = "tds_section_id", nullable = false)
    private UUID tdsSectionId;

    @Column(name = "section_code", nullable = false, length = 20)
    private String sectionCode;

    /** Rate (percent) the customer applied = deducted / base, as recorded. */
    @Column(name = "tds_rate", nullable = false, precision = 9, scale = 4)
    private BigDecimal tdsRate;

    /** Rate (percent) AR expected under the section / profile on the deduction date. */
    @Column(name = "expected_rate", precision = 9, scale = 4)
    private BigDecimal expectedRate;

    @Column(name = "base_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal baseAmount;

    @Column(name = "deducted_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal deductedAmount;

    /** deducted - base x expected rate; non-zero variances are visible for Finance review. */
    @Column(name = "rate_variance_amount", precision = 19, scale = 2)
    private BigDecimal rateVarianceAmount;

    @Column(name = "deduction_date", nullable = false)
    private LocalDate deductionDate;

    @Column(name = "customer_tan", nullable = false, length = 10)
    private String customerTan;

    /** e.g. 2026-27 */
    @Column(name = "financial_year", nullable = false, length = 7)
    private String financialYear;

    /** Q1 (Apr-Jun) .. Q4 (Jan-Mar) */
    @Column(name = "quarter", nullable = false, length = 2)
    private String quarter;

    @Column(name = "certificate_id")
    private UUID certificateId;

    @Column(name = "certificate_number", length = 50)
    private String certificateNumber;

    @Column(name = "supporting_document_id")
    private UUID supportingDocumentId;

    @Column(name = "supporting_document_reference", length = 500)
    private String supportingDocumentReference;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private TdsDeductionStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "reconciliation_status", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private TdsReconciliationStatus reconciliationStatus;

    @Column(name = "matched_form26as_entry_id")
    private UUID matchedForm26asEntryId;

    @Column(name = "reconciliation_note", length = 1000)
    private String reconciliationNote;

    @Column(name = "reconciled_by", length = 100)
    private String reconciledBy;

    @Column(name = "reconciled_at")
    private LocalDateTime reconciledAt;

    /** {@code <invoice>:<payment>} while ACTIVE and linked to a payment; null otherwise. */
    @Column(name = "active_key", length = 80)
    private String activeKey;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "remarks", length = 1000)
    private String remarks;

    @Column(name = "recorded_by", length = 100)
    private String recordedBy;

    @Column(name = "recorded_by_user_id")
    private Long recordedByUserId;

    /** When the deduction (or claim) was entered. It settles from {@link #settledFrom()}. */
    @Column(name = "recorded_at", nullable = false)
    private LocalDateTime recordedAt;

    @Column(name = "reversed_by", length = 100)
    private String reversedBy;

    @Column(name = "reversed_by_user_id")
    private Long reversedByUserId;

    /** When it stopped settling the invoice (as-of reporting). */
    @Column(name = "reversed_at")
    private LocalDateTime reversedAt;

    @Column(name = "reversal_reason", length = 1000)
    private String reversalReason;

    /*
     * Finance acceptance (maker-checker when ar.tax-compliance.tds-acceptance-required=true). When acceptance is not
     * required the recording user's decision is the acceptance and these equal the recorded_* values. Rows recorded
     * before acceptance existed have null accepted_at: every reader uses COALESCE(accepted_at, recorded_at) for ACTIVE /
     * REVERSED rows (V33 backfills it).
     */

    /** When the deduction started to settle the invoice (as-of reporting); null while pending / when rejected. */
    @Column(name = "accepted_at")
    private LocalDateTime acceptedAt;

    @Column(name = "accepted_by", length = 100)
    private String acceptedBy;

    @Column(name = "accepted_by_user_id")
    private Long acceptedByUserId;

    @Column(name = "acceptance_note", length = 1000)
    private String acceptanceNote;

    @Column(name = "rejected_at")
    private LocalDateTime rejectedAt;

    @Column(name = "rejected_by", length = 100)
    private String rejectedBy;

    @Column(name = "rejected_by_user_id")
    private Long rejectedByUserId;

    @Column(name = "rejection_reason", length = 1000)
    private String rejectionReason;

    /*
     * INR side of the deduction (V34). TDS is deducted, deposited and certified in INR: deducted_amount_inr is the
     * amount the customer deducted, exactly as entered, and is never recomputed. base_amount / deducted_amount /
     * rate_variance_amount stay in the invoice currency (currency_code) - they settle the invoice, so outstanding,
     * aging and the ledger keep a single currency and nothing is counted twice. For an INR invoice both sides are equal
     * and the rate columns are null. For a foreign-currency invoice deducted_amount = deducted_amount_inr / exchange_rate
     * (half-up to the currency's minor unit), with the rate frozen on the invoice's GST snapshot at approval.
     * Statutory figures (TDS receivable summary, Form 131 / 16A certificates, Form 168 / 26AS matching) use inrAmount().
     */

    @Column(name = "deducted_amount_inr", precision = 19, scale = 2)
    private BigDecimal deductedAmountInr;

    @Column(name = "base_amount_inr", precision = 19, scale = 2)
    private BigDecimal baseAmountInr;

    @Column(name = "rate_variance_amount_inr", precision = 19, scale = 2)
    private BigDecimal rateVarianceAmountInr;

    /** INR per 1 unit of currency_code, copied from the invoice's frozen GST snapshot; null for an INR invoice. */
    @Column(name = "exchange_rate", precision = 19, scale = 8)
    private BigDecimal exchangeRate;

    @Column(name = "exchange_rate_id", length = 36)
    private String exchangeRateId;

    @Column(name = "exchange_rate_revision")
    private Integer exchangeRateRevision;

    @Column(name = "exchange_rate_date")
    private LocalDate exchangeRateDate;

    /**
     * The deduction in INR: deducted_amount_inr, or - for a row recorded before V34 without backfill - deducted_amount
     * when the invoice is in INR (the only currency TDS could be recorded in before), else null.
     */
    public BigDecimal inrAmount() {
        if (deductedAmountInr != null) {
            return deductedAmountInr;
        }
        return currencyCode != null && currencyCode.equalsIgnoreCase("INR") ? deductedAmount : null;
    }

    /** When the deduction began settling the invoice: accepted_at, or recorded_at for rows that predate acceptance. */
    public LocalDateTime settledFrom() {
        return acceptedAt != null ? acceptedAt : recordedAt;
    }

    @Version
    @Column(name = "version")
    private Long version;
}
