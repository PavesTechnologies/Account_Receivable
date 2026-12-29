package com.AccountReceivableManagement.repo.payment;

import com.AccountReceivableManagement.entity.payment.PaymentAllocation;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public interface PaymentAllocationRepository extends JpaRepository<PaymentAllocation, UUID> {

    List<PaymentAllocation> findByPaymentIdOrderByAllocatedAtAsc(UUID paymentId);

    List<PaymentAllocation> findByInvoiceIdOrderByAllocatedAtAsc(UUID invoiceId);

    List<PaymentAllocation> findByPaymentIdAndStatus(UUID paymentId, PaymentAllocationStatus status);

    List<PaymentAllocation> findByPaymentIdAndIdempotencyKey(UUID paymentId, String idempotencyKey);

    /** What a payment has applied (its ACTIVE allocations). */
    @Query("SELECT COALESCE(SUM(a.amount), 0) FROM PaymentAllocation a WHERE a.paymentId = :paymentId "
            + "AND a.status = com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus.ACTIVE")
    BigDecimal sumActiveByPayment(@Param("paymentId") UUID paymentId);

    /**
     * What a receivable has received: ACTIVE allocations of POSTED payments only - pending, rejected or reversed
     * payments and unapplied cash never count.
     */
    @Query("SELECT COALESCE(SUM(a.amount), 0) FROM PaymentAllocation a, Payment p WHERE p.paymentId = a.paymentId "
            + "AND a.receivableId = :receivableId "
            + "AND a.status = com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus.ACTIVE "
            + "AND p.status = com.AccountReceivableManagement.entity_enums.payment.PaymentStatus.POSTED")
    BigDecimal sumPostedByReceivable(@Param("receivableId") UUID receivableId);

    /**
     * What a receivable has been settled by customer TDS: ACTIVE {@code CustomerTdsDeduction}s. Together with
     * {@link #sumPostedByReceivable} this is the invoice's total settlement (TDS is not cash and is never part of a
     * payment's applied or unapplied amount).
     */
    @Query("SELECT COALESCE(SUM(t.deductedAmount), 0) FROM CustomerTdsDeduction t WHERE t.receivableId = :receivableId "
            + "AND t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE")
    BigDecimal sumActiveTdsByReceivable(@Param("receivableId") UUID receivableId);

    /** APPROVED credit notes and write-offs of a receivable (they reduce what is owed). */
    @Query("SELECT COALESCE(SUM(x.totalAmount), 0) FROM ReceivableAdjustment x WHERE x.receivableId = :receivableId "
            + "AND x.status = com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus.APPROVED "
            + "AND x.adjustmentType <> com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.DEBIT_NOTE")
    BigDecimal sumApprovedReductionsByReceivable(@Param("receivableId") UUID receivableId);

    /** APPROVED debit notes of a receivable (they increase what is owed). */
    @Query("SELECT COALESCE(SUM(x.totalAmount), 0) FROM ReceivableAdjustment x WHERE x.receivableId = :receivableId "
            + "AND x.status = com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus.APPROVED "
            + "AND x.adjustmentType = com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.DEBIT_NOTE")
    BigDecimal sumApprovedDebitNotesByReceivable(@Param("receivableId") UUID receivableId);

    /**
     * The individual allocations behind {@link #sumPostedByReceivable} (same ACTIVE + POSTED rule), for
     * Promise-to-Pay attribution: rows of [receivableId, amount, allocatedAt, paymentDate, paymentAllocationId].
     */
    @Query("SELECT a.receivableId, a.amount, a.allocatedAt, p.paymentDate, a.paymentAllocationId "
            + "FROM PaymentAllocation a, Payment p WHERE p.paymentId = a.paymentId "
            + "AND a.receivableId IN :receivableIds "
            + "AND a.status = com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus.ACTIVE "
            + "AND p.status = com.AccountReceivableManagement.entity_enums.payment.PaymentStatus.POSTED")
    List<Object[]> findPostedByReceivables(@Param("receivableIds") java.util.Collection<UUID> receivableIds);

    /**
     * ACTIVE customer TDS deductions of these receivables in the {@link #findPostedByReceivables} row shape:
     * [receivableId, deductedAmount, recordedAt, deductionDate, tdsDeductionId].
     */
    @Query("SELECT t.receivableId, t.deductedAmount, COALESCE(t.acceptedAt, t.recordedAt), t.deductionDate, t.tdsDeductionId "
            + "FROM CustomerTdsDeduction t WHERE t.receivableId IN :receivableIds "
            + "AND t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE")
    List<Object[]> findActiveTdsByReceivables(@Param("receivableIds") java.util.Collection<UUID> receivableIds);
}
