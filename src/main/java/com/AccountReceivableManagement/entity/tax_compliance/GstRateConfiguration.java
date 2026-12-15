package com.AccountReceivableManagement.entity.tax_compliance;

import jakarta.persistence.*;
import lombok.*;
import lombok.experimental.SuperBuilder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Effective-dated GST rates of one SAC. All four rates are configured explicitly (none is derived in code); approval
 * checks that CGST + SGST equals IGST so intra- and inter-state supplies carry the same total GST.
 */
@Entity
@Table(
        name = "gst_rate_configuration",
        indexes = @Index(name = "idx_gst_rate_sac_effective", columnList = "sac_code, effective_from")
)
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class GstRateConfiguration extends ApprovableTaxRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "gst_rate_id")
    private UUID gstRateId;

    @Column(name = "sac_code", nullable = false, length = 10)
    private String sacCode;

    /** Total GST rate in percent (for display and GSTR-1 rate grouping); equals {@link #igstRate}. */
    @Column(name = "gst_rate", nullable = false, precision = 9, scale = 4)
    private BigDecimal gstRate;

    @Column(name = "cgst_rate", nullable = false, precision = 9, scale = 4)
    private BigDecimal cgstRate;

    @Column(name = "sgst_rate", nullable = false, precision = 9, scale = 4)
    private BigDecimal sgstRate;

    @Column(name = "igst_rate", nullable = false, precision = 9, scale = 4)
    private BigDecimal igstRate;

    @Column(name = "cess_rate", nullable = false, precision = 9, scale = 4)
    @Builder.Default
    private BigDecimal cessRate = BigDecimal.ZERO;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    public boolean usable(LocalDate date) {
        return approvedAndActive() && !effectiveFrom.isAfter(date) && (effectiveTo == null || !effectiveTo.isBefore(date));
    }
}
