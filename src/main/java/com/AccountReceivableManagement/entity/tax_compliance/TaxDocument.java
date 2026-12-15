package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A tax evidence file uploaded to AR: LUT acknowledgement, lower-deduction certificate, Form 16A, Form 26AS / AIS file.
 * Same storage model as {@code PaymentDocument} (bytes in the database, checksum, sanitized name). Never updated.
 */
@Entity
@Table(
        name = "tax_document",
        indexes = @Index(name = "idx_tax_document_record", columnList = "record_type, record_id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaxDocument {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "tax_document_id")
    private UUID taxDocumentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "record_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private TaxRecordType recordType;

    @Column(name = "record_id", nullable = false)
    private UUID recordId;

    @Column(name = "original_file_name", nullable = false, length = 255)
    private String originalFileName;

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

    @Column(name = "uploaded_by", length = 100)
    private String uploadedBy;

    @Column(name = "uploaded_by_user_id")
    private Long uploadedByUserId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
    }
}
