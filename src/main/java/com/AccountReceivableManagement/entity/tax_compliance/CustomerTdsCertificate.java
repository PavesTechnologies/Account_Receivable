package com.AccountReceivableManagement.entity.tax_compliance;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * A Form 16A TDS certificate issued by a customer for one quarter. Deductions it covers are linked to it
 * ({@code CustomerTdsDeduction.certificateId}) and move to CERTIFICATE_RECEIVED. The certificate number is unique per
 * customer TAN.
 */
@Entity
@Table(
        name = "customer_tds_certificate",
        uniqueConstraints = @UniqueConstraint(name = "uk_tds_certificate_number",
                columnNames = {"customer_tan", "certificate_number"}),
        indexes = @Index(name = "idx_tds_certificate_client", columnList = "client_id, financial_year, quarter")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerTdsCertificate {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "certificate_id")
    private UUID certificateId;

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    @Column(name = "certificate_number", nullable = false, length = 50)
    private String certificateNumber;

    @Column(name = "customer_tan", nullable = false, length = 10)
    private String customerTan;

    @Column(name = "section_code", nullable = false, length = 20)
    private String sectionCode;

    @Column(name = "financial_year", nullable = false, length = 7)
    private String financialYear;

    @Column(name = "quarter", nullable = false, length = 2)
    private String quarter;

    @Column(name = "certificate_date")
    private LocalDate certificateDate;

    /** Total TDS shown on the certificate for this deductee. */
    @Column(name = "certified_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal certifiedAmount;

    @Column(name = "document_id")
    private UUID documentId;

    @Column(name = "remarks", length = 1000)
    private String remarks;

    @Column(name = "created_by", length = 100)
    private String createdBy;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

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
