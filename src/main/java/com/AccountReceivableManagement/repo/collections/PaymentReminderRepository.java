package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.PaymentReminder;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentReminderRepository extends JpaRepository<PaymentReminder, UUID> {

    Optional<PaymentReminder> findByIdempotencyKey(String idempotencyKey);

    boolean existsByDedupeKey(String dedupeKey);

    List<PaymentReminder> findByInvoiceIdOrderByCreatedAtDesc(UUID invoiceId);

    List<PaymentReminder> findByInvoiceIdIn(Collection<UUID> invoiceIds);

    long countByInvoiceIdAndStatusIn(UUID invoiceId, Collection<ReminderStatus> statuses);

    long countByStatus(ReminderStatus status);

    /** The invoice's last reminder accepted by the mail provider (or simulated). */
    Optional<PaymentReminder> findFirstByInvoiceIdAndStatusInOrderBySentAtDesc(UUID invoiceId,
                                                                              Collection<ReminderStatus> statuses);

    /** Reminders of the invoice in these states (e.g. one being sent right now). */
    List<PaymentReminder> findByInvoiceIdAndStatusIn(UUID invoiceId, Collection<ReminderStatus> statuses);

    /**
     * Reminders the scheduler should send now: PENDING and due, or FAILED with attempts left and the last attempt
     * older than {@code retryBefore}. Ids only; each is then claimed individually.
     */
    @Query("SELECT r.paymentReminderId FROM PaymentReminder r WHERE "
            + "(r.status = :pending AND r.scheduledDate <= :today) "
            + "OR (r.status = :failed AND r.attempts < :maxAttempts "
            + "AND (r.lastAttemptAt IS NULL OR r.lastAttemptAt < :retryBefore)) "
            + "ORDER BY r.scheduledDate, r.createdAt")
    List<UUID> findDue(@Param("pending") ReminderStatus pending, @Param("failed") ReminderStatus failed,
                       @Param("today") LocalDate today, @Param("maxAttempts") int maxAttempts,
                       @Param("retryBefore") LocalDateTime retryBefore, Pageable page);

    /** Due PENDING reminders, then FAILED ones with attempts left (see {@link #findDue}). */
    default List<UUID> findDue(LocalDate today, int maxAttempts, LocalDateTime retryBefore, Pageable page) {
        return findDue(ReminderStatus.PENDING, ReminderStatus.FAILED, today, maxAttempts, retryBefore, page);
    }

    /**
     * Claims a reminder for sending - one conditional UPDATE, so two schedulers (or a scheduler and a user) can never
     * send the same reminder. Returns 1 for the winner, 0 for everyone else.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PaymentReminder r SET r.status = :sending, "
            + "r.attempts = r.attempts + 1, r.lastAttemptAt = :now, r.version = r.version + 1 "
            + "WHERE r.paymentReminderId = :id AND r.status IN :claimable")
    int claim(@Param("id") UUID id, @Param("sending") ReminderStatus sending,
              @Param("claimable") Collection<ReminderStatus> claimable, @Param("now") LocalDateTime now);

    default int claim(UUID id, Collection<ReminderStatus> claimable, LocalDateTime now) {
        return claim(id, ReminderStatus.SENDING, claimable, now);
    }

    @Query("SELECT r FROM PaymentReminder r WHERE (:status IS NULL OR r.status = :status) "
            + "AND (:clientId IS NULL OR r.clientId = :clientId) "
            + "AND (:invoiceId IS NULL OR r.invoiceId = :invoiceId) "
            + "AND (:fromDate IS NULL OR r.scheduledDate >= :fromDate) "
            + "AND (:toDate IS NULL OR r.scheduledDate <= :toDate)")
    Page<PaymentReminder> search(@Param("status") ReminderStatus status, @Param("clientId") UUID clientId,
                                 @Param("invoiceId") UUID invoiceId, @Param("fromDate") LocalDate fromDate,
                                 @Param("toDate") LocalDate toDate, Pageable pageable);

    /**
     * Calendar summary: reminders scheduled between {@code fromDate} and {@code toDate} (both inclusive), counted
     * once each by persisted status. Rows: [status, count].
     */
    @Query("SELECT r.status, COUNT(r) FROM PaymentReminder r WHERE r.scheduledDate >= :fromDate "
            + "AND r.scheduledDate <= :toDate AND (:clientId IS NULL OR r.clientId = :clientId) GROUP BY r.status")
    List<Object[]> countByStatusScheduledBetween(@Param("fromDate") LocalDate fromDate,
                                                 @Param("toDate") LocalDate toDate, @Param("clientId") UUID clientId);

    /**
     * Invoice of every reminder in these states scheduled in the range without an override reason (one entry per
     * reminder) - the candidates an active commitment holds back.
     */
    @Query("SELECT r.invoiceId FROM PaymentReminder r WHERE r.status IN :statuses AND r.scheduledDate >= :fromDate "
            + "AND r.scheduledDate <= :toDate AND (:clientId IS NULL OR r.clientId = :clientId) "
            + "AND r.overrideReason IS NULL")
    List<UUID> findNonOverriddenInvoiceIdsScheduledBetween(@Param("statuses") Collection<ReminderStatus> statuses,
                                              @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate,
                                              @Param("clientId") UUID clientId);

    @Query("SELECT COUNT(r) FROM PaymentReminder r WHERE r.status IN :sent AND r.sentAt >= :since")
    long countSentSince(@Param("sent") Collection<ReminderStatus> sent, @Param("since") LocalDateTime since);

    @Query("SELECT COUNT(r) FROM PaymentReminder r WHERE r.status = :pending AND r.scheduledDate <= :today")
    long countPendingDue(@Param("pending") ReminderStatus pending, @Param("today") LocalDate today);

    default long countPendingDue(LocalDate today) {
        return countPendingDue(ReminderStatus.PENDING, today);
    }
}
