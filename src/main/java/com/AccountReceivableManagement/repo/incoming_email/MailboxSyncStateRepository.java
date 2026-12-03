package com.AccountReceivableManagement.repo.incoming_email;

import com.AccountReceivableManagement.entity.incoming_email.MailboxSyncState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

public interface MailboxSyncStateRepository extends JpaRepository<MailboxSyncState, UUID> {

    Optional<MailboxSyncState> findByMailboxAndFolder(String mailbox, String folder);

    /**
     * Takes the polling lease when it is free or expired - one conditional UPDATE, so of two instances only one
     * gets 1. Returns the number of rows updated.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailboxSyncState s SET s.leaseOwner = :owner, s.leaseUntil = :until, s.lastSyncStartedAt = :now "
            + "WHERE s.mailboxSyncStateId = :id AND (s.leaseUntil IS NULL OR s.leaseUntil < :now OR s.leaseOwner = :owner)")
    int acquireLease(@Param("id") UUID id, @Param("owner") String owner,
                     @Param("now") LocalDateTime now, @Param("until") LocalDateTime until);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE MailboxSyncState s SET s.leaseOwner = NULL, s.leaseUntil = NULL "
            + "WHERE s.mailboxSyncStateId = :id AND s.leaseOwner = :owner")
    int releaseLease(@Param("id") UUID id, @Param("owner") String owner);
}
