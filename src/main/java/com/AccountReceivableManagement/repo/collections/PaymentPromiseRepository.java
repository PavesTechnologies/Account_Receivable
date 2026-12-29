package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.PaymentPromise;
import com.AccountReceivableManagement.entity_enums.collections.PromiseState;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentPromiseRepository extends JpaRepository<PaymentPromise, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PaymentPromise p WHERE p.paymentPromiseId = :id")
    Optional<PaymentPromise> findByIdForUpdate(@Param("id") UUID id);

    /** The invoice's OPEN schedule, locked (at most one: uk_payment_promise_active). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PaymentPromise p WHERE p.activeKey = :invoiceId")
    Optional<PaymentPromise> findOpenByInvoiceForUpdate(@Param("invoiceId") UUID invoiceId);

    Optional<PaymentPromise> findByIdempotencyKey(String idempotencyKey);

    /** The OPEN schedules of these invoices (at most one each: uk_payment_promise_active). Read only, no lock. */
    List<PaymentPromise> findByActiveKeyIn(java.util.Collection<UUID> invoiceIds);

    /** Database-side filters; derived status and date-range filters are applied by the service. */
    @Query("SELECT p FROM PaymentPromise p WHERE (:clientId IS NULL OR p.clientId = :clientId) "
            + "AND (:invoiceId IS NULL OR p.invoiceId = :invoiceId) "
            + "AND (:assignedTo IS NULL OR p.assignedToUserId = :assignedTo) "
            + "AND (:state IS NULL OR p.state = :state) ORDER BY p.createdAt DESC")
    List<PaymentPromise> search(@Param("clientId") UUID clientId, @Param("invoiceId") UUID invoiceId,
                                @Param("assignedTo") Long assignedTo, @Param("state") PromiseState state);
}
