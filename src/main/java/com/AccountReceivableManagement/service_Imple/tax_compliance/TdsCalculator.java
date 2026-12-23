package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import com.AccountReceivableManagement.entity.tax_compliance.TdsSection;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsCalculationBasis;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsThresholdType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * Expected-TDS rules, as pure functions over approved configuration (no database, no clock):
 * <ol>
 *   <li>No approved customer profile, or the profile says TDS does not apply: NOT_APPLICABLE.</li>
 *   <li>The profile's section must have an approved version in force on the date.</li>
 *   <li>Base = taxable value (GST excluded) or invoice total (GST included), per the section's Finance-approved
 *       calculation basis.</li>
 *   <li>Threshold: PER_TRANSACTION - no TDS while the base is not above the threshold; FINANCIAL_YEAR_AGGREGATE -
 *       no TDS while the customer's year-to-date base including this invoice is not above it.</li>
 *   <li>Rate, first that applies: section requires PAN and the customer has no valid PAN and a higher rate is
 *       configured (NO_PAN_HIGHER_RATE); a lower/nil deduction certificate valid on the date, allowed by the section
 *       and covering the base (LOWER_DEDUCTION_CERTIFICATE); an authorized customer override (AUTHORIZED_OVERRIDE);
 *       the section rate (SECTION_RATE).</li>
 *   <li>Amount = base x rate / 100, rounded half-up to the paisa.</li>
 * </ol>
 */
public final class TdsCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private TdsCalculator() {
    }

    public record Expected(boolean applicable, TdsSection section, TdsCalculationBasis basis, BigDecimal base,
                           BigDecimal rate, BigDecimal amount, String rateSource, String explanation) {
    }

    public record Rate(BigDecimal rate, String source, String explanation) {
    }

    public static Expected expected(CustomerTaxProfile profile, TdsSection section, BigDecimal taxableAmount,
                                    BigDecimal invoiceTotal, LocalDate date, BigDecimal yearToDateBaseBefore) {
        if (profile == null) {
            return none("NOT_APPLICABLE", "The customer has no approved tax profile in force on " + date + ".");
        }
        if (!Boolean.TRUE.equals(profile.getTdsApplicable())) {
            return none("NOT_APPLICABLE", "The customer's approved tax profile says TDS does not apply.");
        }
        if (section == null) {
            return none("NOT_APPLICABLE", "TDS section " + profile.getTdsSectionCode()
                    + " has no approved, active version in force on " + date + ".");
        }
        BigDecimal base = base(section.getCalculationBasis(), taxableAmount, invoiceTotal);
        if (section.getThresholdType() == TdsThresholdType.PER_TRANSACTION
                && base.compareTo(section.getThresholdAmount()) <= 0) {
            return new Expected(true, section, section.getCalculationBasis(), base, BigDecimal.ZERO,
                    money(BigDecimal.ZERO), "BELOW_THRESHOLD", "Base " + base + " does not exceed the per-transaction "
                    + "threshold " + section.getThresholdAmount() + " of section " + section.getSectionCode() + ".");
        }
        if (section.getThresholdType() == TdsThresholdType.FINANCIAL_YEAR_AGGREGATE) {
            BigDecimal ytd = (yearToDateBaseBefore == null ? BigDecimal.ZERO : yearToDateBaseBefore).add(base);
            if (ytd.compareTo(section.getThresholdAmount()) <= 0) {
                return new Expected(true, section, section.getCalculationBasis(), base, BigDecimal.ZERO,
                        money(BigDecimal.ZERO), "BELOW_THRESHOLD", "Financial-year aggregate " + ytd
                        + " does not exceed the threshold " + section.getThresholdAmount() + " of section "
                        + section.getSectionCode() + ".");
            }
        }
        Rate rate = rate(profile, section, date, base);
        BigDecimal amount = money(base.multiply(rate.rate()).divide(HUNDRED, 2, RoundingMode.HALF_UP));
        return new Expected(true, section, section.getCalculationBasis(), base, rate.rate(), amount, rate.source(),
                rate.explanation());
    }

    /** The rate AR expects under the section and profile on a date (thresholds not considered). */
    public static Rate rate(CustomerTaxProfile profile, TdsSection section, LocalDate date, BigDecimal base) {
        boolean panMissing = profile == null || !TaxIdentifiers.validPan(profile.getPan());
        if (Boolean.TRUE.equals(section.getPanRequired()) && panMissing && section.getRateWithoutPan() != null) {
            return new Rate(section.getRateWithoutPan(), "NO_PAN_HIGHER_RATE", "The customer has no valid PAN on "
                    + "record: higher rate " + section.getRateWithoutPan() + "% of section " + section.getSectionCode()
                    + " applies.");
        }
        if (profile != null && Boolean.TRUE.equals(section.getLowerDeductionAllowed()) && profile.certificateValidOn(date)
                && (profile.getCertificateAmountLimit() == null || base.compareTo(profile.getCertificateAmountLimit()) <= 0)) {
            return new Rate(profile.getLowerDeductionRate(), "LOWER_DEDUCTION_CERTIFICATE", "Lower/nil deduction "
                    + "certificate " + profile.getLowerDeductionCertificateNumber() + " (" + profile.getLowerDeductionRate()
                    + "%) is valid on " + date + ".");
        }
        if (profile != null && profile.getTdsRateOverride() != null) {
            return new Rate(profile.getTdsRateOverride(), "AUTHORIZED_OVERRIDE", "Finance-approved customer rate "
                    + profile.getTdsRateOverride() + "%: " + profile.getTdsRateOverrideReason());
        }
        return new Rate(section.getTdsRate(), "SECTION_RATE", "Section " + section.getSectionCode() + " rate "
                + section.getTdsRate() + "%.");
    }

    public static BigDecimal base(TdsCalculationBasis basis, BigDecimal taxableAmount, BigDecimal invoiceTotal) {
        BigDecimal value = basis == TdsCalculationBasis.INVOICE_VALUE_INCLUDING_GST ? invoiceTotal : taxableAmount;
        return money(value == null ? BigDecimal.ZERO : value);
    }

    /**
     * A TDS-applicable customer invoiced in a foreign currency whose invoice has no approved exchange rate on its GST
     * review (so no INR value): nothing is computed - foreign-currency amounts are never treated as rupees. With the
     * invoice's rate, expected TDS is computed on the INR value (see InvoiceTaxReviewService).
     */
    public static Expected notComputedForCurrency(String invoiceCurrency, String reportingCurrency) {
        return none("FOREIGN_CURRENCY_NOT_CONVERTED", "The invoice is in " + invoiceCurrency + ". TDS is computed on the "
                + reportingCurrency + " value at the invoice's approved exchange rate, and the invoice has no approved "
                + invoiceCurrency + "/" + reportingCurrency + " rate on its GST review yet; expected TDS is not computed.");
    }

    private static Expected none(String source, String explanation) {
        return new Expected(false, null, null, money(BigDecimal.ZERO), BigDecimal.ZERO, money(BigDecimal.ZERO), source,
                explanation);
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
