package com.AccountReceivableManagement.repo.payment;

import com.AccountReceivableManagement.entity.payment.Payment;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    /** Row lock for every state change and allocation of a payment. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.paymentId = :id")
    Optional<Payment> findByIdForUpdate(@Param("id") UUID id);

    Optional<Payment> findByIdempotencyKey(String idempotencyKey);

    List<Payment> findByPaymentConfirmationIdOrderByCreatedAtAsc(UUID paymentConfirmationId);

    boolean existsByReferenceKey(String referenceKey);

    @Query("SELECT p FROM Payment p WHERE (:status IS NULL OR p.status = :status) "
            + "AND (:clientId IS NULL OR p.clientId = :clientId) ORDER BY p.paymentDate DESC, p.createdAt DESC")
    List<Payment> search(@Param("status") PaymentStatus status, @Param("clientId") UUID clientId, Pageable page);

    List<Payment> findByClientIdAndStatusOrderByPaymentDateAsc(UUID clientId, PaymentStatus status);
}
