package com.AccountReceivableManagement.repo.incoming_email;

import com.AccountReceivableManagement.entity.incoming_email.CustomerIssue;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CustomerIssueRepository extends JpaRepository<CustomerIssue, UUID> {

    boolean existsByIncomingEmailId(UUID incomingEmailId);

    Optional<CustomerIssue> findByIncomingEmailId(UUID incomingEmailId);

    /** Row lock for state transitions - in particular so one resolution email is never sent twice concurrently. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM CustomerIssue i WHERE i.customerIssueId = :id")
    Optional<CustomerIssue> findByIdForUpdate(@Param("id") UUID id);

    /** Issues whose resolution email started this thread (thread correlation for follow-up replies). */
    List<CustomerIssue> findByResponseMessageIdIn(Collection<String> messageIds);

    @Query("SELECT i FROM CustomerIssue i WHERE (:status IS NULL OR i.status = :status) "
            + "AND (:invoiceId IS NULL OR i.invoiceId = :invoiceId) "
            + "AND (:assignedTo IS NULL OR i.assignedToUserId = :assignedTo) ORDER BY i.createdAt DESC")
    List<CustomerIssue> search(@Param("status") CustomerIssueStatus status, @Param("invoiceId") UUID invoiceId,
                               @Param("assignedTo") Long assignedTo, Pageable page);
}
