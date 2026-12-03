package com.AccountReceivableManagement.entity.incoming_email;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Durable IMAP synchronization checkpoint of one mailbox folder, and the polling lease that keeps two application
 * instances from polling it at the same time. {@code lastProcessedUid} is only advanced after the messages up to it
 * were durably stored; it is valid only together with {@code uidValidity} (a changed UIDVALIDITY renumbers the
 * folder, so the checkpoint is reset and Message-ID de-duplication protects against reprocessing).
 */
@Entity
@Table(
        name = "mailbox_sync_state",
        uniqueConstraints = @UniqueConstraint(name = "uk_mailbox_sync_state_folder", columnNames = {"mailbox", "folder"})
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MailboxSyncState {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "mailbox_sync_state_id")
    private UUID mailboxSyncStateId;

    /** Mailbox account, lower-cased (the configured IMAP username). */
    @Column(name = "mailbox", nullable = false, length = 255)
    private String mailbox;

    @Column(name = "folder", nullable = false, length = 100)
    private String folder;

    @Column(name = "uid_validity")
    private Long uidValidity;

    @Column(name = "last_processed_uid")
    private Long lastProcessedUid;

    /** Instance currently polling, and until when its lease is valid. */
    @Column(name = "lease_owner", length = 100)
    private String leaseOwner;

    @Column(name = "lease_until")
    private LocalDateTime leaseUntil;

    @Column(name = "last_sync_started_at")
    private LocalDateTime lastSyncStartedAt;

    @Column(name = "last_successful_sync_at")
    private LocalDateTime lastSuccessfulSyncAt;

    @Column(name = "last_error_at")
    private LocalDateTime lastErrorAt;

    /** Sanitized: never credentials, addresses or message content. */
    @Column(name = "last_error", length = 500)
    private String lastError;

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
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
