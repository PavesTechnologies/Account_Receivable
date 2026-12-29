package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.Form26asImportStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One Form 26AS / AIS file downloaded by Finance from TRACES / the income-tax portal and imported here (CSV). There is
 * no portal integration: the import is previewed (lines validated, candidate matches shown) and only a CONFIRMED
 * import updates deduction reconciliation statuses. Re-importing the same file (same checksum) is refused.
 */
@Entity
@Table(
        name = "form26as_import",
        uniqueConstraints = @UniqueConstraint(name = "uk_form26as_import_checksum", columnNames = "active_checksum")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Form26asImport {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "form26as_import_id")
    private UUID form26asImportId;

    /** FORM_26AS or AIS. */
    @Column(name = "source_type", nullable = false, length = 20)
    private String sourceType;

    @Column(name = "financial_year", nullable = false, length = 7)
    private String financialYear;

    @Column(name = "file_name", length = 255)
    private String fileName;

    @Column(name = "checksum_sha256", nullable = false, length = 64)
    private String checksumSha256;

    /** The checksum while the import is not DISCARDED - the same file cannot be imported twice. */
    @Column(name = "active_checksum", length = 64)
    private String activeChecksum;

    @Column(name = "document_id")
    private UUID documentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private Form26asImportStatus status;

    @Column(name = "total_lines", nullable = false)
    private Integer totalLines;

    @Column(name = "invalid_lines", nullable = false)
    private Integer invalidLines;

    @Column(name = "matched_lines")
    private Integer matchedLines;

    @Column(name = "imported_by", length = 100)
    private String importedBy;

    @Column(name = "imported_by_user_id")
    private Long importedByUserId;

    @Column(name = "confirmed_by", length = 100)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
    }
}
