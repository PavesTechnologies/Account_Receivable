package com.AccountReceivableManagement.repo.collections;

import com.AccountReceivableManagement.entity.collections.CustomerFollowUp;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface CustomerFollowUpRepository extends JpaRepository<CustomerFollowUp, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT f FROM CustomerFollowUp f WHERE f.customerFollowUpId = :id")
    Optional<CustomerFollowUp> findByIdForUpdate(@Param("id") UUID id);

    Optional<CustomerFollowUp> findByIdempotencyKey(String idempotencyKey);

    /** Every filter is optional and applied in the database, including the due-date window; paging is in SQL. */
    @Query("SELECT f FROM CustomerFollowUp f WHERE (:clientId IS NULL OR f.clientId = :clientId) "
            + "AND (:invoiceId IS NULL OR f.invoiceId = :invoiceId) "
            + "AND (:promiseId IS NULL OR f.paymentPromiseId = :promiseId) "
            + "AND (:assignedTo IS NULL OR f.assignedToUserId = :assignedTo) "
            + "AND f.status IN :statuses "
            + "AND (:fromDate IS NULL OR f.scheduledDate >= :fromDate) "
            + "AND (:toDate IS NULL OR f.scheduledDate <= :toDate)")
    Page<CustomerFollowUp> search(@Param("clientId") UUID clientId, @Param("invoiceId") UUID invoiceId,
                                  @Param("promiseId") UUID promiseId, @Param("assignedTo") Long assignedTo,
                                  @Param("statuses") Collection<FollowUpStatus> statuses,
                                  @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate,
                                  Pageable pageable);

    @Query("SELECT COUNT(f) FROM CustomerFollowUp f WHERE (:clientId IS NULL OR f.clientId = :clientId) "
            + "AND (:assignedTo IS NULL OR f.assignedToUserId = :assignedTo) AND f.status IN :statuses "
            + "AND (:fromDate IS NULL OR f.scheduledDate >= :fromDate) "
            + "AND (:toDate IS NULL OR f.scheduledDate <= :toDate)")
    long count(@Param("clientId") UUID clientId, @Param("assignedTo") Long assignedTo,
               @Param("statuses") Collection<FollowUpStatus> statuses,
               @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate);
}
