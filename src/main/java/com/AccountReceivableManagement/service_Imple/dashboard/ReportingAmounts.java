package com.AccountReceivableManagement.service_Imple.dashboard;

import com.AccountReceivableManagement.entity.currency.ExchangeRateRecord;
import com.AccountReceivableManagement.service_Imple.currency.CurrencyConversionService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Converts the dashboard's amounts into the reporting currency, for one request.
 *
 * <p>The Financial Overview adds AR, AP and expense figures together, so every
 * amount has to arrive in one currency. Rates come from
 * {@link CurrencyConversionService}, the same approved-rate lookup the GST and
 * TDS figures use, so the dashboard cannot quietly disagree with the statutory
 * numbers. A document is converted at the rate approved for its own date, never
 * at today's rate.
 *
 * <p>A document whose date has no approved rate is <em>left out</em> rather
 * than guessed at or valued at 1:1, and {@link #shortfalls()} names the pairs
 * and dates that were missing so the page can say so. Dropping it understates a
 * figure; inventing a rate would misstate it without any trace, which is worse.
 *
 * <p>What is reported is the missing currency and date, never a count of
 * documents: each figure on the page asks for the same document separately, so
 * a tally here would count one unconvertible invoice once per figure that
 * wanted it.
 *
 * <p>Not thread-safe and not a bean: one instance serves one request, which is
 * what makes the rate cache safe. Rates are immutable once approved, but a
 * request that spanned an approval would otherwise mix two of them.
 */
final class ReportingAmounts {

    private final CurrencyConversionService conversion;
    private final String reportingCurrency;
    private final Map<String, Optional<BigDecimal>> rates = new HashMap<>();
    private final Set<String> shortfalls = new LinkedHashSet<>();

    ReportingAmounts(CurrencyConversionService conversion, String reportingCurrency) {
        this.conversion = conversion;
        this.reportingCurrency = reportingCurrency;
    }

    String reportingCurrency() {
        return reportingCurrency;
    }

    /**
     * {@code amount} in the reporting currency, or empty when no approved rate
     * covers {@code date} - in which case the caller leaves the document out.
     */
    Optional<BigDecimal> convert(BigDecimal amount, String currency, LocalDate date) {
        if (amount == null) return Optional.of(BigDecimal.ZERO);
        return rate(currency, date).map(r -> CurrencyConversionService.convert(amount, r));
    }

    /**
     * Convert, treating a missing rate as "leave this out".
     *
     * <p>Identical to {@link #convert} today; kept as the call the figures use
     * so the intent at each site is plain - this amount is a document that
     * disappears from a total if it cannot be converted.
     */
    Optional<BigDecimal> convertDocument(BigDecimal amount, String currency, LocalDate date) {
        return convert(amount, currency, date);
    }

    private Optional<BigDecimal> rate(String currency, LocalDate date) {
        String code = currency == null ? reportingCurrency : currency.trim().toUpperCase();
        if (code.equals(reportingCurrency)) return Optional.of(BigDecimal.ONE);
        if (date == null) {
            shortfalls.add(code + " (document has no date)");
            return Optional.empty();
        }
        return rates.computeIfAbsent(code + "|" + date, key -> {
            Optional<ExchangeRateRecord> record = conversion.findApplicable(code, reportingCurrency, date);
            if (record.isEmpty()) {
                shortfalls.add(code + " to " + reportingCurrency + " on " + date);
            }
            return record.map(ExchangeRateRecord::getRate);
        });
    }

    /** True when every amount asked for so far had an approved rate. */
    boolean complete() {
        return shortfalls.isEmpty();
    }

    /** The currency / date combinations with no approved rate, for the page's notes. */
    List<String> shortfalls() {
        return List.copyOf(shortfalls);
    }
}
