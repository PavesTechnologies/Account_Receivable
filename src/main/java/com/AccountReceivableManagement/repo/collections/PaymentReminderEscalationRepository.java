package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.PaymentReminderEscalation;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.EscalationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentReminderEscalationRepository extends JpaRepository<PaymentReminderEscalation, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM PaymentReminderEscalation e WHERE e.paymentReminderEscalationId = :id")
    Optional<PaymentReminderEscalation> findByIdForUpdate(@Param("id") UUID id);

    /** The invoice's open (OPEN/ACKNOWLEDGED) escalation - at most one (uk_payment_reminder_escalation_active). */
    Optional<PaymentReminderEscalation> findByActiveKey(UUID invoiceId);

    List<PaymentReminderEscalation> findByActiveKeyIn(Collection<UUID> invoiceIds);

    List<PaymentReminderEscalation> findByStatusIn(Collection<EscalationStatus> statuses);

    List<PaymentReminderEscalation> findByInvoiceIdOrderByEscalatedAtDesc(UUID invoiceId);

    long countByStatus(EscalationStatus status);

    /** Escalations raised in [{@code from}, {@code before}), whatever their current status (calendar summary). */
    @Query("SELECT COUNT(e) FROM PaymentReminderEscalation e WHERE e.escalatedAt >= :from "
            + "AND e.escalatedAt < :before AND (:clientId IS NULL OR e.clientId = :clientId)")
    long countEscalatedBetween(@Param("from") java.time.LocalDateTime from,
                               @Param("before") java.time.LocalDateTime before, @Param("clientId") UUID clientId);

    @Query("SELECT e FROM PaymentReminderEscalation e WHERE (:status IS NULL OR e.status = :status) "
            + "AND (:clientId IS NULL OR e.clientId = :clientId) "
            + "AND (:assignedTo IS NULL OR e.assignedToUserId = :assignedTo)")
    Page<PaymentReminderEscalation> search(@Param("status") EscalationStatus status, @Param("clientId") UUID clientId,
                                           @Param("assignedTo") Long assignedTo, Pageable pageable);
}
