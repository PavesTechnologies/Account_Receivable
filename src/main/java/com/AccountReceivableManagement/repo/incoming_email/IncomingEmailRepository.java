package com.AccountReceivableManagement.repo.incoming_email;

import com.AccountReceivableManagement.entity.incoming_email.IncomingEmail;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface IncomingEmailRepository extends JpaRepository<IncomingEmail, UUID> {

    boolean existsByMailboxAndFolderAndUidValidityAndUid(String mailbox, String folder, Long uidValidity, Long uid);

    /** Another stored copy of the same message (e.g. after a UIDVALIDITY change), created before this one. */
    @Query("SELECT COUNT(e) > 0 FROM IncomingEmail e WHERE e.mailbox = :mailbox AND e.messageId = :messageId "
            + "AND e.incomingEmailId <> :id AND e.createdAt <= :createdAt")
    boolean existsEarlierCopy(@Param("mailbox") String mailbox, @Param("messageId") String messageId,
                              @Param("id") UUID id, @Param("createdAt") LocalDateTime createdAt);

    /** Incoming emails of a thread already linked to a follow-up email (thread correlation for follow-up replies). */
    List<IncomingEmail> findByMessageIdInAndRelatedFollowUpCommunicationIdIsNotNull(Collection<String> messageIds);

    /** Customer replies linked to these follow-up emails, oldest first. */
    List<IncomingEmail> findByRelatedFollowUpCommunicationIdInOrderByReceivedAtAsc(Collection<UUID> communicationIds);

    /** Incoming emails of a thread already matched to an invoice (thread correlation). */
    List<IncomingEmail> findByMessageIdInAndMatchedInvoiceIdIsNotNull(Collection<String> messageIds);

    /**
     * Claims an email for processing - one conditional UPDATE, so a poller and a manual retry can never process
     * the same email at the same time.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE IncomingEmail e SET e.processingStatus = :processing, e.processingStartedAt = :now, "
            + "e.processingAttempts = e.processingAttempts + 1 "
            + "WHERE e.incomingEmailId = :id AND e.processingStatus IN :claimable")
    int claim(@Param("id") UUID id, @Param("processing") IncomingEmailStatus processing,
              @Param("claimable") Collection<IncomingEmailStatus> claimable, @Param("now") LocalDateTime now);

    /** Emails waiting for (re)processing: new, or failed and due for a retry. */
    @Query("SELECT e.incomingEmailId FROM IncomingEmail e WHERE e.mailbox = :mailbox AND ("
            + "e.processingStatus = com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus.RECEIVED "
            + "OR (e.processingStatus = com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus.FAILED "
            + "AND e.processingAttempts < :maxAttempts AND (e.nextRetryAt IS NULL OR e.nextRetryAt <= :now))) "
            + "ORDER BY e.createdAt")
    List<UUID> findDueForProcessing(@Param("mailbox") String mailbox, @Param("maxAttempts") int maxAttempts,
                                    @Param("now") LocalDateTime now, Pageable page);

    /** Releases emails left PROCESSING by a stopped instance, so they are processed again. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE IncomingEmail e SET e.processingStatus = "
            + "com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus.RECEIVED "
            + "WHERE e.processingStatus = "
            + "com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus.PROCESSING "
            + "AND e.processingStartedAt < :staleBefore")
    int releaseStaleProcessing(@Param("staleBefore") LocalDateTime staleBefore);

    @Query("SELECT e FROM IncomingEmail e WHERE (:status IS NULL OR e.processingStatus = :status) "
            + "AND (:classification IS NULL OR e.classification = :classification) "
            + "AND (:invoiceId IS NULL OR e.matchedInvoiceId = :invoiceId) "
            + "AND (:includeIgnored = true OR e.processingStatus <> "
            + "com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus.IGNORED) "
            + "ORDER BY e.receivedAt DESC")
    List<IncomingEmail> search(@Param("status") IncomingEmailStatus status,
                               @Param("classification") EmailClassification classification,
                               @Param("invoiceId") UUID invoiceId,
                               @Param("includeIgnored") boolean includeIgnored,
                               Pageable page);

    long countByProcessingStatus(IncomingEmailStatus status);
}
