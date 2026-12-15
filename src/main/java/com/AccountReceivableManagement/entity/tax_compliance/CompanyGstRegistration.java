package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.GstRegistrationType;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A GST registration of the invoicing company (one per state of registration). The default registration is the
 * supplier for AR invoices; its state is the "location of supplier" compared with the place of supply.
 */
@Entity
@Table(
        name = "company_gst_registration",
        indexes = @Index(name = "idx_company_gst_registration_gstin", columnList = "gstin")
)
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class CompanyGstRegistration extends ApprovableTaxRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "gst_registration_id")
    private UUID gstRegistrationId;

    @Column(name = "gstin", nullable = false, length = 15)
    private String gstin;

    @Column(name = "legal_name", nullable = false, length = 255)
    private String legalName;

    @Column(name = "trade_name", length = 255)
    private String tradeName;

    @Column(name = "state_name", nullable = false, length = 100)
    private String stateName;

    /** Two-digit GST state code; always equal to the first two characters of the GSTIN. */
    @Column(name = "state_code", nullable = false, length = 2)
    private String stateCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "registration_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private GstRegistrationType registrationType;

    /** SAC used when neither the request nor the customer profile selects one. */
    @Column(name = "default_sac_code", length = 10)
    private String defaultSacCode;

    @Column(name = "is_default", nullable = false)
    @Builder.Default
    private Boolean isDefault = Boolean.FALSE;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    public boolean usable(LocalDate date) {
        return approvedAndActive() && !effectiveFrom.isAfter(date) && (effectiveTo == null || !effectiveTo.isBefore(date));
    }
}
