package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.InvoiceTaxSnapshot;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsCalculationBasis;
import com.AccountReceivableManagement.service_Imple.currency.CurrencyConversionService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Currency;
import java.util.Optional;

/**
 * Customer TDS on a foreign-currency invoice. Indian TDS is deducted, deposited and reported (Form 131 / 16A, Form 168
 * / 26AS) in INR, so the INR amount the customer deducted is the source of truth. It is translated into the invoice
 * currency - to settle the invoice - only with the exchange rate frozen on the invoice's GST snapshot at approval
 * (the approved rate record, its revision and effective date). There is no separate TDS rate and never the latest
 * rate:
 * <pre>
 * TDS in invoice currency = INR TDS / frozen rate     (rate = INR per 1 unit of invoice currency)
 * </pre>
 * rounded half-up to the invoice currency's minor unit (ISO 4217 digits, at most 2 - AR stores money at 2 decimals).
 * The INR amount is stored as entered and never recomputed.
 */
public record TdsFxConversion(String currencyCode, String reportingCurrency, BigDecimal rate, String rateId,
                              Integer rateRevision, LocalDate rateEffectiveDate, BigDecimal taxableAmountInr,
                              BigDecimal grandTotalInr) {

    /** Money columns are DECIMAL(19,2): a currency with more minor digits (e.g. KWD, 3) is rounded to 2. */
    static final int MAX_SCALE = 2;

    /** The conversion frozen on an invoice's GST snapshot, if it has a rate. */
    public static Optional<TdsFxConversion> of(InvoiceTaxSnapshot s) {
        if (s == null || s.getExchangeRate() == null || s.getExchangeRate().signum() <= 0) {
            return Optional.empty();
        }
        return Optional.of(new TdsFxConversion(upper(s.getCurrencyCode()), upper(s.getReportingCurrency()),
                s.getExchangeRate(), s.getExchangeRateId(), s.getExchangeRateRevision(), s.getExchangeRateDate(),
                s.getTaxableAmountInr(), s.getGrandTotalInr()));
    }

    /** Minor-unit digits of a currency (ISO 4217), capped at 2; 2 for an unknown code. */
    public static int scaleOf(String currencyCode) {
        try {
            int digits = Currency.getInstance(currencyCode.trim().toUpperCase()).getDefaultFractionDigits();
            return digits < 0 ? MAX_SCALE : Math.min(digits, MAX_SCALE);
        } catch (RuntimeException ex) {
            return MAX_SCALE;
        }
    }

    public int scale() {
        return scaleOf(currencyCode);
    }

    /** INR -> invoice currency: INR / rate, half-up to the currency's minor unit (stored at 2 decimals). */
    public BigDecimal toInvoiceCurrency(BigDecimal inr) {
        return inr.divide(rate, scale(), RoundingMode.HALF_UP).setScale(MAX_SCALE, RoundingMode.UNNECESSARY);
    }

    /** Invoice currency -> INR (amount x rate, paisa, half-up), as the GST snapshot converts its taxable value. */
    public BigDecimal toInr(BigDecimal amount) {
        return CurrencyConversionService.convert(amount, rate);
    }

    /**
     * The INR value of a TDS base given in invoice currency: the frozen INR TDS-able value itself when the base is the
     * whole TDS-able value (so it matches the GST snapshot exactly), otherwise base x rate.
     */
    public BigDecimal baseInr(TdsCalculationBasis basis, BigDecimal base, BigDecimal tdsAbleValue) {
        BigDecimal frozen = basis == TdsCalculationBasis.INVOICE_VALUE_INCLUDING_GST ? grandTotalInr : taxableAmountInr;
        if (frozen != null && tdsAbleValue != null && base.compareTo(tdsAbleValue) == 0) {
            return frozen.setScale(2, RoundingMode.HALF_UP);
        }
        return toInr(base);
    }

    private static String upper(String value) {
        return value == null ? null : value.trim().toUpperCase();
    }
}
