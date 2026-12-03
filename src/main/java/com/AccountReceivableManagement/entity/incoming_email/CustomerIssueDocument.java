package com.AccountReceivableManagement.entity.incoming_email;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A supporting or corrected document Finance attached to a customer issue (PDF/JPEG/PNG, validated like incoming
 * attachments). Documents marked {@code includeInResponse} are attached to the resolution email.
 */
@Entity
@Table(
        name = "customer_issue_document",
        indexes = @Index(name = "idx_customer_issue_document_issue", columnList = "customer_issue_id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerIssueDocument {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "customer_issue_document_id")
    private UUID customerIssueDocumentId;

    @Column(name = "customer_issue_id", nullable = false)
    private UUID customerIssueId;

    @Column(name = "original_file_name", length = 255)
    private String originalFileName;

    @Column(name = "stored_file_name", nullable = false, length = 100)
    private String storedFileName;

    @Column(name = "content_type", nullable = false, length = 100)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private Long sizeBytes;

    @Column(name = "checksum_sha256", nullable = false, length = 64)
    private String checksumSha256;

    @Lob
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "content", nullable = false, columnDefinition = "LONGBLOB")
    private byte[] content;

    @Column(name = "include_in_response", nullable = false)
    private Boolean includeInResponse;

    @Column(name = "uploaded_by", length = 100)
    private String uploadedBy;

    @Column(name = "uploaded_by_user_id")
    private Long uploadedByUserId;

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
    }
}
