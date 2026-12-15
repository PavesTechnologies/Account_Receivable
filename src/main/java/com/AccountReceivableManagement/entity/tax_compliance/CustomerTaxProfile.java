package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.GstRegistrationType;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Effective-dated tax profile of one customer ({@code client}): GST identity and place-of-supply state, and the TDS
 * rule the customer applies when paying (section, authorized rate override, lower/nil deduction certificate). The
 * client master (CDC-fed) holds no tax data, so this extends it without changing it. Versions of one customer must not
 * overlap among APPROVED rows; a change is a new version approved by a Finance Manager (maker-checker).
 */
@Entity
@Table(
        name = "customer_tax_profile",
        indexes = @Index(name = "idx_customer_tax_profile_client", columnList = "client_id, effective_from")
)
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerTaxProfile extends ApprovableTaxRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "customer_tax_profile_id")
    private UUID customerTaxProfileId;

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    @Column(name = "client_name", length = 255)
    private String clientName;

    // ------------------------------------------------------------ GST

    @Enumerated(EnumType.STRING)
    @Column(name = "registration_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private GstRegistrationType registrationType;

    @Column(name = "gstin", length = 15)
    private String gstin;

    @Column(name = "pan", length = 10)
    private String pan;

    @Column(name = "tan", length = 10)
    private String tan;

    /** State of the recipient (place of supply for B2B services); null for overseas customers. */
    @Column(name = "state_name", length = 100)
    private String stateName;

    @Column(name = "state_code", length = 2)
    private String stateCode;

    /** Country code for overseas customers (export of services). */
    @Column(name = "country_code", length = 3)
    private String countryCode;

    @Column(name = "gst_applicable", nullable = false)
    @Builder.Default
    private Boolean gstApplicable = Boolean.TRUE;

    @Column(name = "default_sac_code", length = 10)
    private String defaultSacCode;

    // ------------------------------------------------------------ TDS

    @Column(name = "tds_applicable", nullable = false)
    @Builder.Default
    private Boolean tdsApplicable = Boolean.FALSE;

    @Column(name = "tds_section_code", length = 20)
    private String tdsSectionCode;

    /** Customer-specific rate (percent) authorized by Finance; null = section rate. */
    @Column(name = "tds_rate_override", precision = 9, scale = 4)
    private BigDecimal tdsRateOverride;

    @Column(name = "tds_rate_override_reason", length = 500)
    private String tdsRateOverrideReason;

    @Column(name = "lower_deduction_certificate_number", length = 50)
    private String lowerDeductionCertificateNumber;

    /** Rate (percent) stated on the lower/nil deduction certificate; 0 for a nil certificate. */
    @Column(name = "lower_deduction_rate", precision = 9, scale = 4)
    private BigDecimal lowerDeductionRate;

    @Column(name = "certificate_valid_from")
    private LocalDate certificateValidFrom;

    @Column(name = "certificate_valid_to")
    private LocalDate certificateValidTo;

    /** Amount up to which the certificate applies (s.197 certificates carry a limit); null = no limit recorded. */
    @Column(name = "certificate_amount_limit", precision = 19, scale = 2)
    private BigDecimal certificateAmountLimit;

    @Column(name = "supporting_document_reference", length = 500)
    private String supportingDocumentReference;

    @Column(name = "supporting_document_id")
    private UUID supportingDocumentId;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    public boolean usable(LocalDate date) {
        return approvedAndActive() && !effectiveFrom.isAfter(date) && (effectiveTo == null || !effectiveTo.isBefore(date));
    }

    public boolean certificateValidOn(LocalDate date) {
        return lowerDeductionCertificateNumber != null && lowerDeductionRate != null && certificateValidFrom != null
                && certificateValidTo != null && !certificateValidFrom.isAfter(date) && !certificateValidTo.isBefore(date);
    }
}
