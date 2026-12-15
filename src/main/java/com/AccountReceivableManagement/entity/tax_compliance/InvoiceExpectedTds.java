package com.AccountReceivableManagement.entity.tax_compliance;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The TDS the customer is expected to deduct from one invoice - informational only. It never reduces the invoice
 * total, the receivable, or any balance, and is never treated as a payment: only a recorded
 * {@link CustomerTdsDeduction} settles anything. Kept apart from actual deductions so the two can be compared.
 */
@Entity
@Table(
        name = "invoice_expected_tds",
        uniqueConstraints = @UniqueConstraint(name = "uk_invoice_expected_tds_invoice", columnNames = "invoice_id")
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InvoiceExpectedTds {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "invoice_expected_tds_id")
    private UUID invoiceExpectedTdsId;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    @Column(name = "customer_tax_profile_id")
    private UUID customerTaxProfileId;

    @Column(name = "tds_applicable", nullable = false)
    private Boolean tdsApplicable;

    @Column(name = "tds_section_id")
    private UUID tdsSectionId;

    @Column(name = "section_code", length = 20)
    private String sectionCode;

    @Column(name = "calculation_basis", length = 40)
    private String calculationBasis;

    @Column(name = "base_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal baseAmount;

    @Column(name = "applied_rate", nullable = false, precision = 9, scale = 4)
    private BigDecimal appliedRate;

    @Column(name = "expected_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal expectedAmount;

    /** How the rate was chosen: SECTION_RATE, NO_PAN_HIGHER_RATE, LOWER_DEDUCTION_CERTIFICATE, AUTHORIZED_OVERRIDE, BELOW_THRESHOLD, NOT_APPLICABLE. */
    @Column(name = "rate_source", nullable = false, length = 40)
    private String rateSource;

    @Column(name = "explanation", length = 1000)
    private String explanation;

    @Column(name = "frozen", nullable = false)
    private Boolean frozen;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "calculated_at", nullable = false)
    private LocalDateTime calculatedAt;
}
