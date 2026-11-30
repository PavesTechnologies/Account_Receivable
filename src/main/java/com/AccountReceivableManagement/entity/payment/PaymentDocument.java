package com.AccountReceivableManagement.entity.payment;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Additional supporting document of a payment (bank statement extract, cheque scan...) uploaded by Finance - PDF,
 * JPEG or PNG, validated by content like incoming email attachments. A client confirmation's own receipts stay on
 * the incoming email and are linked through {@code Payment.paymentConfirmationId}, never copied.
 */
@Entity
@Table(
        name = "payment_document",
        indexes = @Index(name = "idx_payment_document_payment", columnList = "payment_id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentDocument {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_document_id")
    private UUID paymentDocumentId;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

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

    @Column(name = "uploaded_by", length = 100)
    private String uploadedBy;

    @Column(name = "uploaded_by_user_id")
    private Long uploadedByUserId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        createdAt = LocalDateTime.now();
    }
}
