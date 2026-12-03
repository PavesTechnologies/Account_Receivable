package com.AccountReceivableManagement.repo.incoming_email;

import com.AccountReceivableManagement.entity.incoming_email.PaymentConfirmation;
import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentConfirmationRepository extends JpaRepository<PaymentConfirmation, UUID> {

    boolean existsByIncomingEmailId(UUID incomingEmailId);

    Optional<PaymentConfirmation> findByIncomingEmailId(UUID incomingEmailId);

    /** Row lock for the Finance review, so a confirmation is verified or rejected exactly once. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PaymentConfirmation p WHERE p.paymentConfirmationId = :id")
    Optional<PaymentConfirmation> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT p FROM PaymentConfirmation p WHERE (:status IS NULL OR p.status = :status) "
            + "AND (:invoiceId IS NULL OR p.invoiceId = :invoiceId) ORDER BY p.createdAt DESC")
    List<PaymentConfirmation> search(@Param("status") PaymentConfirmationStatus status,
                                     @Param("invoiceId") UUID invoiceId, Pageable page);
}
