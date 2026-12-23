package com.AccountReceivableManagement.repo.receivable;

import com.AccountReceivableManagement.entity.receivable.ReceivableAdjustment;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReceivableAdjustmentRepository extends JpaRepository<ReceivableAdjustment, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT x FROM ReceivableAdjustment x WHERE x.receivableAdjustmentId = :id")
    Optional<ReceivableAdjustment> findByIdForUpdate(@Param("id") UUID id);

    Optional<ReceivableAdjustment> findByIdempotencyKey(String idempotencyKey);

    List<ReceivableAdjustment> findByInvoiceIdOrderByCreatedAtAsc(UUID invoiceId);

    long countByAdjustmentType(ReceivableAdjustmentType type);

    /** Every filter optional, newest first. */
    @Query("SELECT x FROM ReceivableAdjustment x WHERE (:clientId IS NULL OR x.clientId = :clientId) "
            + "AND (:invoiceId IS NULL OR x.invoiceId = :invoiceId) "
            + "AND (:type IS NULL OR x.adjustmentType = :type) AND (:status IS NULL OR x.status = :status) "
            + "ORDER BY x.createdAt DESC")
    List<ReceivableAdjustment> search(@Param("clientId") UUID clientId, @Param("invoiceId") UUID invoiceId,
                                      @Param("type") ReceivableAdjustmentType type,
                                      @Param("status") ReceivableAdjustmentStatus status);

    /** Taxable value of the invoice's APPROVED notes of one type (credit-note cap). */
    @Query("SELECT COALESCE(SUM(x.taxableAmount), 0) FROM ReceivableAdjustment x WHERE x.invoiceId = :invoiceId "
            + "AND x.adjustmentType = :type "
            + "AND x.status = com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus.APPROVED")
    BigDecimal sumApprovedTaxable(@Param("invoiceId") UUID invoiceId, @Param("type") ReceivableAdjustmentType type);
}
