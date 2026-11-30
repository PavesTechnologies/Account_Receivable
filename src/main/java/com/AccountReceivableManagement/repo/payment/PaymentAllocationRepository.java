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
}
