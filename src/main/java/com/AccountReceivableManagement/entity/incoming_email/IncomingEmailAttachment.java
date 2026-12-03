package com.AccountReceivableManagement.entity.incoming_email;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One attachment of an incoming email. Accepted files (PDF/JPEG/PNG whose content matches the type, within the size
 * limit) are stored in the database like invoice documents, with a SHA-256 checksum; rejected ones keep metadata and
 * the reason only, never their content. Served only through the authenticated download endpoint - no storage path
 * exists or is exposed.
 */
@Entity
@Table(
        name = "incoming_email_attachment",
        indexes = @Index(name = "idx_incoming_email_attachment_email", columnList = "incoming_email_id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IncomingEmailAttachment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "incoming_email_attachment_id")
    private UUID incomingEmailAttachmentId;

    @Column(name = "incoming_email_id", nullable = false)
    private UUID incomingEmailId;

    /** Client-supplied name, sanitized (no path, safe characters only). Display only. */
    @Column(name = "original_file_name", length = 255)
    private String originalFileName;

    /** Internal, generated name used for downloads. */
    @Column(name = "stored_file_name", nullable = false, length = 100)
    private String storedFileName;

    /** Type detected from the file content, not the declared type. */
    @Column(name = "content_type", length = 100)
    private String contentType;

    @Column(name = "declared_content_type", length = 255)
    private String declaredContentType;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    @Column(name = "checksum_sha256", length = 64)
    private String checksumSha256;

    @Column(name = "inline_part", nullable = false)
    @Builder.Default
    private Boolean inlinePart = false;

    @Column(name = "accepted", nullable = false)
    private Boolean accepted;

    @Column(name = "rejection_reason", length = 255)
    private String rejectionReason;

    @Lob
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "content", columnDefinition = "LONGBLOB")
    private byte[] content;

    @Column(name = "download_count", nullable = false)
    @Builder.Default
    private Integer downloadCount = 0;

    @Column(name = "last_downloaded_at")
    private LocalDateTime lastDownloadedAt;

    @Column(name = "last_downloaded_by", length = 100)
    private String lastDownloadedBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        createdAt = LocalDateTime.now();
        if (downloadCount == null) {
            downloadCount = 0;
        }
        if (inlinePart == null) {
            inlinePart = false;
        }
    }
}
