package com.AccountReceivableManagement.entity.incoming_email;

import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailMatchOutcome;
import com.AccountReceivableManagement.entity_enums.incoming_email.IgnoreReason;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One email retrieved from the AR mailbox over IMAP, its invoice match, classification and processing result.
 * {@code (mailbox, folder, uid_validity, uid)} identifies the mailbox message exactly once
 * ({@code uk_incoming_email_mailbox_uid}); a Message-ID seen before is recorded as IGNORED/DUPLICATE_MESSAGE_ID. The
 * stored body is the source of truth for reprocessing, so a retry never needs the mailbox. Bodies of emails found
 * to be unrelated to AR are cleared. The mailbox message itself is never changed or deleted.
 */
@Entity
@Table(
        name = "incoming_email",
        uniqueConstraints = @UniqueConstraint(name = "uk_incoming_email_mailbox_uid",
                columnNames = {"mailbox", "folder", "uid_validity", "uid"}),
        indexes = {
                @Index(name = "idx_incoming_email_message_id", columnList = "message_id"),
                @Index(name = "idx_incoming_email_status", columnList = "processing_status"),
                @Index(name = "idx_incoming_email_invoice", columnList = "matched_invoice_id"),
                @Index(name = "idx_incoming_email_follow_up_comm", columnList = "related_follow_up_communication_id")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IncomingEmail {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "incoming_email_id")
    private UUID incomingEmailId;

    @Column(name = "mailbox", nullable = false, length = 255)
    private String mailbox;

    @Column(name = "folder", nullable = false, length = 100)
    private String folder;

    @Column(name = "uid_validity", nullable = false)
    private Long uidValidity;

    @Column(name = "uid", nullable = false)
    private Long uid;

    @Column(name = "message_id", length = 512)
    private String messageId;

    @Column(name = "in_reply_to", length = 1000)
    private String inReplyTo;

    @Column(name = "references_header", columnDefinition = "TEXT")
    private String referencesHeader;

    @Column(name = "from_address", length = 320)
    private String fromAddress;

    @Column(name = "from_name", length = 255)
    private String fromName;

    @Column(name = "to_addresses", length = 2000)
    private String toAddresses;

    @Column(name = "cc_addresses", length = 2000)
    private String ccAddresses;

    @Column(name = "subject", length = 1000)
    private String subject;

    @Lob
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "body_text", columnDefinition = "MEDIUMTEXT")
    private String bodyText;

    @Lob
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "body_html", columnDefinition = "MEDIUMTEXT")
    private String bodyHtml;

    @Column(name = "body_truncated", nullable = false)
    @Builder.Default
    private Boolean bodyTruncated = false;

    @Column(name = "received_at")
    private LocalDateTime receivedAt;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    @Column(name = "matched_invoice_id")
    private UUID matchedInvoiceId;

    @Column(name = "matched_client_id")
    private UUID matchedClientId;

    /**
     * The customer follow-up email this message replies to ({@code customer_follow_up_communication}), set only when
     * its {@code In-Reply-To}/{@code References} name exactly one such email and the sender is a registered address
     * of that customer. A relationship only: classification and manual review are unchanged.
     */
    @Column(name = "related_follow_up_communication_id")
    private UUID relatedFollowUpCommunicationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "match_outcome", length = 30, columnDefinition = "VARCHAR(30)")
    private EmailMatchOutcome matchOutcome;

    /** How the match was made (IN_REPLY_TO, REFERENCES, THREAD, INVOICE_NUMBER, MANUAL) and why it failed. */
    @Column(name = "match_detail", length = 500)
    private String matchDetail;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", length = 30, columnDefinition = "VARCHAR(30)")
    private EmailClassification classification;

    /** The rules that fired, so the classification is explainable. */
    @Column(name = "classification_reason", length = 1000)
    private String classificationReason;

    @Column(name = "classified_by", length = 100)
    private String classifiedBy;

    @Column(name = "classified_by_user_id")
    private Long classifiedByUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "processing_status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private IncomingEmailStatus processingStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "ignore_reason", length = 30, columnDefinition = "VARCHAR(30)")
    private IgnoreReason ignoreReason;

    @Column(name = "processing_attempts", nullable = false)
    @Builder.Default
    private Integer processingAttempts = 0;

    @Column(name = "processing_started_at")
    private LocalDateTime processingStartedAt;

    @Column(name = "next_retry_at")
    private LocalDateTime nextRetryAt;

    /** Sanitized failure reason (exception class and business message only). */
    @Column(name = "processing_error", length = 1000)
    private String processingError;

    @Column(name = "processed_at")
    private LocalDateTime processedAt;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    public void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
        if (processingAttempts == null) {
            processingAttempts = 0;
        }
        if (bodyTruncated == null) {
            bodyTruncated = false;
        }
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
