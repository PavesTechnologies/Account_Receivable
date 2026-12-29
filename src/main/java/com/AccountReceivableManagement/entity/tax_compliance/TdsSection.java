package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsCalculationBasis;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsThresholdType;
import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One effective-dated version of a TDS section (e.g. 194J, 194C) as approved by Finance. Several versions of the same
 * {@code sectionCode} may exist; at most one APPROVED, active version may cover a given date (checked on approval).
 * Nothing about a section - rate, threshold, base, PAN rule - is hardcoded: every calculation reads this row.
 */
@Entity
@Table(
        name = "tds_section_configuration",
        indexes = {
                @Index(name = "idx_tds_section_code", columnList = "section_code"),
                @Index(name = "idx_tds_section_effective", columnList = "section_code, effective_from")
        }
)
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class TdsSection extends ApprovableTaxRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "tds_section_id")
    private UUID tdsSectionId;

    @Column(name = "section_code", nullable = false, length = 20)
    private String sectionCode;

    @Column(name = "section_name", nullable = false, length = 150)
    private String sectionName;

    /** Income-tax Act, 1961 equivalent (e.g. 194J), kept for reference only; never used in a calculation. */
    @Column(name = "old_section", length = 20)
    private String oldSection;

    @Column(name = "nature_of_payment", length = 255)
    private String natureOfPayment;

    @Column(name = "description", length = 1000)
    private String description;

    /** Normal rate in percent when the deductee furnished a valid PAN. */
    @Column(name = "tds_rate", nullable = false, precision = 9, scale = 4)
    private BigDecimal tdsRate;

    /** Higher rate in percent applied when PAN is not available / invalid (e.g. s.206AA); null = no PAN rule. */
    @Column(name = "rate_without_pan", precision = 9, scale = 4)
    private BigDecimal rateWithoutPan;

    @Column(name = "pan_required", nullable = false)
    @Builder.Default
    private Boolean panRequired = Boolean.TRUE;

    @Column(name = "threshold_amount", precision = 19, scale = 2)
    private BigDecimal thresholdAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "threshold_type", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private TdsThresholdType thresholdType;

    @Enumerated(EnumType.STRING)
    @Column(name = "calculation_basis", nullable = false, length = 40, columnDefinition = "VARCHAR(40)")
    private TdsCalculationBasis calculationBasis;

    /** Whether a lower/nil deduction certificate (s.197) may reduce the rate under this section. */
    @Column(name = "lower_deduction_allowed", nullable = false)
    @Builder.Default
    private Boolean lowerDeductionAllowed = Boolean.TRUE;

    /** Finance note on higher/lower deduction conditions (e.g. s.206AB) that are not evaluated automatically. */
    @Column(name = "deduction_conditions", length = 2000)
    private String deductionConditions;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    public boolean coversDate(LocalDate date) {
        return !effectiveFrom.isAfter(date) && (effectiveTo == null || !effectiveTo.isBefore(date));
    }

    public boolean usable(LocalDate date) {
        return approvedAndActive() && coversDate(date);
    }
}
