package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.LutVerificationStatus;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Letter of Undertaking (GST RFD-11) of one company GST registration for one financial year. Only an APPROVED, active
 * and VERIFIED LUT whose validity covers the invoice date lets an export / SEZ supply be zero-rated without IGST.
 * A LUT is never applied to a domestic supply.
 */
@Entity
@Table(
        name = "lut_registration",
        uniqueConstraints = @UniqueConstraint(name = "uk_lut_reference", columnNames = "lut_reference_number"),
        indexes = @Index(name = "idx_lut_registration_validity", columnList = "gst_registration_id, valid_from")
)
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class LutRegistration extends ApprovableTaxRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "lut_id")
    private UUID lutId;

    /** ARN / LUT acknowledgement reference from the GST portal. */
    @Column(name = "lut_reference_number", nullable = false, length = 50)
    private String lutReferenceNumber;

    @Column(name = "gst_registration_id", nullable = false)
    private UUID gstRegistrationId;

    /** e.g. 2026-27 */
    @Column(name = "financial_year", nullable = false, length = 7)
    private String financialYear;

    @Column(name = "valid_from", nullable = false)
    private LocalDate validFrom;

    @Column(name = "valid_to", nullable = false)
    private LocalDate validTo;

    /** External document reference (DMS link / file number), when the document is not uploaded here. */
    @Column(name = "document_reference", length = 500)
    private String documentReference;

    /** Uploaded acknowledgement, if any ({@link TaxDocument}). */
    @Column(name = "document_id")
    private UUID documentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private LutVerificationStatus verificationStatus;

    @Column(name = "verified_by", length = 100)
    private String verifiedBy;

    @Column(name = "verified_at")
    private LocalDateTime verifiedAt;

    @Column(name = "remarks", length = 1000)
    private String remarks;

    public boolean validOn(LocalDate date) {
        return approvedAndActive() && verificationStatus == LutVerificationStatus.VERIFIED
                && !validFrom.isAfter(date) && !validTo.isBefore(date);
    }
}
