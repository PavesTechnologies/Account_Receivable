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

    /*
     * V34. base_amount / expected_amount are in the invoice currency (as shown with the invoice). For a foreign-currency
     * invoice expected TDS is computed in INR on the frozen INR taxable value (thresholds and rates are INR rules) and
     * translated with the snapshot's frozen rate; these keep the INR figures and the rate used. Null for INR invoices
     * (both sides are equal) and for rows computed before V34.
     */

    @Column(name = "base_amount_inr", precision = 19, scale = 2)
    private BigDecimal baseAmountInr;

    @Column(name = "expected_amount_inr", precision = 19, scale = 2)
    private BigDecimal expectedAmountInr;

    @Column(name = "exchange_rate", precision = 19, scale = 8)
    private BigDecimal exchangeRate;

    @Column(name = "exchange_rate_id", length = 36)
    private String exchangeRateId;

    @Column(name = "exchange_rate_revision")
    private Integer exchangeRateRevision;

    @Column(name = "exchange_rate_date")
    private java.time.LocalDate exchangeRateDate;

    @Column(name = "frozen", nullable = false)
    private Boolean frozen;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "calculated_at", nullable = false)
    private LocalDateTime calculatedAt;
}
