package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsReconciliationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomerTdsDeductionRepository extends JpaRepository<CustomerTdsDeduction, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM CustomerTdsDeduction t WHERE t.tdsDeductionId = :id")
    Optional<CustomerTdsDeduction> findByIdForUpdate(@Param("id") UUID id);

    Optional<CustomerTdsDeduction> findByIdempotencyKey(String idempotencyKey);

    List<CustomerTdsDeduction> findByInvoiceIdOrderByRecordedAtAsc(UUID invoiceId);

    List<CustomerTdsDeduction> findByPaymentIdOrderByRecordedAtAsc(UUID paymentId);

    List<CustomerTdsDeduction> findByPaymentIdAndStatus(UUID paymentId, TdsDeductionStatus status);

    List<CustomerTdsDeduction> findByPaymentAllocationIdAndStatus(UUID paymentAllocationId, TdsDeductionStatus status);

    List<CustomerTdsDeduction> findByCertificateId(UUID certificateId);

    List<CustomerTdsDeduction> findByClientIdOrderByRecordedAtAsc(UUID clientId);

    /** TDS base already claimed on an invoice by its ACTIVE deductions (duplicate / double-deduction guard). */
    @Query("SELECT COALESCE(SUM(t.baseAmount), 0) FROM CustomerTdsDeduction t WHERE t.invoiceId = :invoiceId "
            + "AND t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE")
    BigDecimal sumActiveBaseByInvoice(@Param("invoiceId") UUID invoiceId);

    /**
     * TDS base claimed on an invoice by ACTIVE deductions and claims PENDING_ACCEPTANCE: a pending claim reserves its
     * base, so the same TDS cannot be claimed twice while Finance reviews the first claim.
     */
    @Query("SELECT COALESCE(SUM(t.baseAmount), 0) FROM CustomerTdsDeduction t WHERE t.invoiceId = :invoiceId "
            + "AND t.status IN (com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE, "
            + "com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.PENDING_ACCEPTANCE)")
    BigDecimal sumClaimedBaseByInvoice(@Param("invoiceId") UUID invoiceId);

    /** TDS claimed on a receivable and awaiting Finance acceptance (reserved; does not settle). */
    @Query("SELECT COALESCE(SUM(t.deductedAmount), 0) FROM CustomerTdsDeduction t WHERE t.receivableId = :receivableId "
            + "AND t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.PENDING_ACCEPTANCE")
    BigDecimal sumPendingAcceptanceByReceivable(@Param("receivableId") UUID receivableId);

    /**
     * TDS claimed on a receivable, awaiting Finance acceptance AND supported by evidence (a stored document, its
     * reference, a certificate or a certificate number - {@code TdsSettlementService.hasEvidence}): the amount no
     * ordinary payment reminder asks for while Finance reviews it. Claims without evidence are not counted.
     */
    @Query("SELECT COALESCE(SUM(t.deductedAmount), 0) FROM CustomerTdsDeduction t WHERE t.receivableId = :receivableId "
            + "AND t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.PENDING_ACCEPTANCE "
            + "AND (t.supportingDocumentId IS NOT NULL OR t.certificateId IS NOT NULL "
            + "OR (t.supportingDocumentReference IS NOT NULL AND TRIM(t.supportingDocumentReference) <> '') "
            + "OR (t.certificateNumber IS NOT NULL AND TRIM(t.certificateNumber) <> ''))")
    BigDecimal sumEvidencedPendingByReceivable(@Param("receivableId") UUID receivableId);

    List<CustomerTdsDeduction> findByPaymentIdAndStatusIn(UUID paymentId, Collection<TdsDeductionStatus> statuses);

    List<CustomerTdsDeduction> findByPaymentAllocationIdAndStatusIn(UUID paymentAllocationId,
                                                                   Collection<TdsDeductionStatus> statuses);

    List<CustomerTdsDeduction> findByStatusOrderByRecordedAtAsc(TdsDeductionStatus status);

    /** ACTIVE TDS deducted on an invoice. */
    @Query("SELECT COALESCE(SUM(t.deductedAmount), 0) FROM CustomerTdsDeduction t WHERE t.invoiceId = :invoiceId "
            + "AND t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE")
    BigDecimal sumActiveByInvoice(@Param("invoiceId") UUID invoiceId);

    /** TDS receivable listing, every filter optional, newest deduction first. */
    @Query("SELECT t FROM CustomerTdsDeduction t WHERE (:clientId IS NULL OR t.clientId = :clientId) "
            + "AND (:financialYear IS NULL OR t.financialYear = :financialYear) "
            + "AND (:quarter IS NULL OR t.quarter = :quarter) "
            + "AND (:sectionCode IS NULL OR t.sectionCode = :sectionCode) "
            + "AND (:status IS NULL OR t.status = :status) "
            + "AND (:reconciliationStatus IS NULL OR t.reconciliationStatus = :reconciliationStatus) "
            + "ORDER BY t.deductionDate DESC, t.recordedAt DESC")
    List<CustomerTdsDeduction> search(@Param("clientId") UUID clientId, @Param("financialYear") String financialYear,
                                      @Param("quarter") String quarter, @Param("sectionCode") String sectionCode,
                                      @Param("status") TdsDeductionStatus status,
                                      @Param("reconciliationStatus") TdsReconciliationStatus reconciliationStatus);

    /** ACTIVE deductions of one deductor TAN / section / FY / quarter - the 26AS matching key. */
    @Query("SELECT t FROM CustomerTdsDeduction t WHERE UPPER(t.customerTan) = UPPER(:tan) "
            + "AND UPPER(t.sectionCode) = UPPER(:sectionCode) AND t.financialYear = :financialYear "
            + "AND t.quarter = :quarter "
            + "AND t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE")
    List<CustomerTdsDeduction> findActiveForMatching(@Param("tan") String tan, @Param("sectionCode") String sectionCode,
                                                     @Param("financialYear") String financialYear,
                                                     @Param("quarter") String quarter);

    /** ACTIVE TDS per receivable: rows of [receivableId, sum(deducted)]. */
    @Query("SELECT t.receivableId, SUM(t.deductedAmount) FROM CustomerTdsDeduction t WHERE t.receivableId IN :ids "
            + "AND t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE "
            + "GROUP BY t.receivableId")
    List<Object[]> sumActiveByReceivables(@Param("ids") Collection<UUID> receivableIds);
}
