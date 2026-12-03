package com.AccountReceivableManagement.repo.incoming_email;

import com.AccountReceivableManagement.entity.incoming_email.IncomingEmailAttachment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IncomingEmailAttachmentRepository extends JpaRepository<IncomingEmailAttachment, UUID> {

    List<IncomingEmailAttachment> findByIncomingEmailIdOrderByCreatedAtAsc(UUID incomingEmailId);

    Optional<IncomingEmailAttachment> findByIncomingEmailAttachmentIdAndIncomingEmailId(UUID attachmentId,
                                                                                        UUID incomingEmailId);

    long countByIncomingEmailIdAndAcceptedTrue(UUID incomingEmailId);

    /** Drops stored content of an email found to be unrelated to AR (metadata stays). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE IncomingEmailAttachment a SET a.content = NULL WHERE a.incomingEmailId = :emailId")
    int clearContent(@Param("emailId") UUID emailId);
}
