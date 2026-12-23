package com.AccountReceivableManagement.service_Imple.currency;

import com.AccountReceivableManagement.config.properties.ExchangeRateProperties;
import com.AccountReceivableManagement.entity.currency.ExchangeRateRecord;
import com.AccountReceivableManagement.entity_enums.currency.ExchangeRateStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.currency.ExchangeRateRecordRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The one place that selects an approved exchange rate for a document date and converts amounts with it.
 * <p>
 * <b>Selection</b> (never anything but an APPROVED rate of exactly that base / target pair; never one whose validity
 * starts after the document date; never today's rate for an older document). A rate is valid from
 * {@code effectiveFrom} to {@code effectiveTo}, both days inclusive:
 * <ul>
 *   <li>same currency (INR -> INR): identity, rate {@code 1.000000}, no row needed;</li>
 *   <li>{@code EXACT_DATE} (default): the approved rate whose validity range contains the document date
 *       ({@code effectiveFrom <= date <= effectiveTo}). For a one-day rate (every rate created before ranges existed)
 *       that is exactly AR's historical behaviour;</li>
 *   <li>{@code LATEST_ON_OR_BEFORE}: the range containing the date, otherwise the newest approved range that ended
 *       before it, accepted only if it ended at most {@code ar.exchange-rate.max-staleness-days} before the document.</li>
 * </ul>
 * The approval workflow keeps approved ranges of a pair from overlapping, so both policies are deterministic; if two
 * approved ranges ever did contain the same date, the lookup refuses rather than pick one.
 * <p>
 * <b>Arithmetic</b>: {@code converted = amount x rate}, {@link BigDecimal} throughout, rounded once to
 * {@value #AMOUNT_SCALE} decimals {@link RoundingMode#HALF_UP} (paisa). An amount is converted once; GST in the
 * reporting currency is then computed on the converted taxable value by the caller (never converted a second time).
 * <p>
 * Deliberately NOT {@code @Transactional}: {@link #resolve} throws when no rate exists and callers inside a transaction
 * (GST review) catch that to report it as a finding. A transactional proxy would mark the caller's transaction
 * rollback-only before the catch and turn that into an HTTP 500 at commit. The reads below are single repository calls
 * that run in the caller's transaction (or their own read-only one).
 */
@Service
@RequiredArgsConstructor
public class CurrencyConversionService {

    public static final int AMOUNT_SCALE = 2;
    public static final RoundingMode AMOUNT_ROUNDING = RoundingMode.HALF_UP;
    /** The identity rate, as documented: {@code 1.000000}. */
    public static final BigDecimal IDENTITY_RATE = new BigDecimal("1.000000");
    public static final String IDENTITY_SOURCE_TYPE = "IDENTITY";

    private final ExchangeRateRecordRepository repository;
    private final ExchangeRateProperties properties;

    /** What was selected: enough to freeze on a document and to audit later. */
    public record RateSelection(String baseCurrency, String targetCurrency, BigDecimal rate, LocalDate requestedDate,
                                LocalDate rateEffectiveDate, String rateRecordId, Integer rateRevision,
                                String rateSource, String rateSourceType, String sourceReference,
                                ExchangeRateProperties.LookupPolicy policy) {
        public boolean identity() {
            return rateRecordId == null;
        }
    }

    // ================================================================ selection

    /** The applicable approved rate, or a business validation error naming exactly what is missing. */
    public RateSelection resolve(String baseCurrency, String targetCurrency, LocalDate date) {
        String base = requireCurrency(baseCurrency, "Base");
        String target = requireCurrency(targetCurrency, "Target");
        if (date == null) {
            throw new GlobalExceptionHandler.ValidationException("The document date is required to select an exchange rate.");
        }
        if (base.equals(target)) {
            return identity(base, date);
        }
        Optional<ExchangeRateRecord> record = findApplicable(base, target, date);
        if (record.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException(missingMessage(base, target, date));
        }
        return selection(record.get(), date);
    }

    /** Same selection as {@link #resolve} but empty (not an error) when no approved rate applies. */
    public Optional<ExchangeRateRecord> findApplicable(String baseCurrency, String targetCurrency, LocalDate date) {
        String base = normalise(baseCurrency);
        String target = normalise(targetCurrency);
        if (base == null || target == null || date == null || base.equals(target)) {
            return Optional.empty();
        }
        Optional<ExchangeRateRecord> covering = covering(base, target, date);
        if (covering.isPresent() || properties.getLookupPolicy() != ExchangeRateProperties.LookupPolicy.LATEST_ON_OR_BEFORE) {
            return covering;
        }
        // newest approved range starting on or before the date; it does not contain the date, so it ended before it
        return repository
                .findFirstBySourceCurrencyAndTargetCurrencyAndStatusAndEffectiveDateLessThanEqualOrderByEffectiveDateDesc(
                        base, target, ExchangeRateStatus.APPROVED, date)
                .filter(r -> !r.getEffectiveTo().isAfter(date))
                .filter(r -> ChronoUnit.DAYS.between(r.getEffectiveTo(), date) <= properties.getMaxStalenessDays());
    }

    /** The approved rate whose validity range contains the date; refuses (never guesses) if two approved ranges do. */
    private Optional<ExchangeRateRecord> covering(String base, String target, LocalDate date) {
        List<ExchangeRateRecord> rows = repository.findCovering(base, target, ExchangeRateStatus.APPROVED, date);
        if (rows.size() > 1) {
            throw new GlobalExceptionHandler.ValidationException("More than one approved " + base + " to " + target
                    + " exchange rate is valid on " + date + " (" + rows.stream().map(r -> r.getEffectiveFrom() + " to "
                    + r.getEffectiveTo()).collect(Collectors.joining(", ")) + "). A Finance Manager must deactivate the "
                    + "overlapping rate before it can be used.");
        }
        return rows.stream().findFirst();
    }

    public RateSelection selection(ExchangeRateRecord record, LocalDate requestedDate) {
        return new RateSelection(record.getSourceCurrency(), record.getTargetCurrency(), record.getRate(), requestedDate,
                record.getEffectiveFrom(), record.getId(), record.getRevision(), record.getRateSource(),
                record.getRateSourceType() == null ? null : record.getRateSourceType().name(),
                record.getSourceReference(), properties.getLookupPolicy());
    }

    public RateSelection identity(String currency, LocalDate date) {
        return new RateSelection(currency, currency, IDENTITY_RATE, date, date, null, null, "Same currency",
                IDENTITY_SOURCE_TYPE, null, properties.getLookupPolicy());
    }

    public String reportingCurrency() {
        return properties.getReportingCurrency();
    }

    // ================================================================ arithmetic (pure)

    /** {@code amount x rate} rounded to paisa, HALF_UP. The foreign amount itself is never modified. */
    public static BigDecimal convert(BigDecimal amount, BigDecimal rate) {
        if (amount == null || rate == null) {
            throw new IllegalArgumentException("amount and rate are required.");
        }
        if (rate.signum() <= 0) {
            throw new IllegalArgumentException("An exchange rate must be greater than zero.");
        }
        return amount.multiply(rate).setScale(AMOUNT_SCALE, AMOUNT_ROUNDING);
    }

    /** {@code base x percent / 100}, paisa, HALF_UP - GST on an amount that is already in the reporting currency. */
    public static BigDecimal percentOf(BigDecimal base, BigDecimal percent) {
        if (base == null || percent == null) {
            return BigDecimal.ZERO.setScale(AMOUNT_SCALE);
        }
        return base.multiply(percent).divide(BigDecimal.valueOf(100), AMOUNT_SCALE, AMOUNT_ROUNDING);
    }

    // ================================================================ validation helpers

    /** Upper-case ISO 4217 code, or a validation error ({@code Currency} knows every assigned code). */
    public static String requireCurrency(String code, String label) {
        String c = normalise(code);
        if (c == null) {
            throw new GlobalExceptionHandler.ValidationException(label + " currency is required.");
        }
        try {
            Currency.getInstance(c);
        } catch (IllegalArgumentException ex) {
            throw new GlobalExceptionHandler.ValidationException(label + " currency " + code + " is not a valid ISO 4217 currency code.");
        }
        return c;
    }

    static String normalise(String code) {
        return code == null || code.isBlank() ? null : code.trim().toUpperCase(Locale.ROOT);
    }

    private String missingMessage(String base, String target, LocalDate date) {
        if (properties.getLookupPolicy() == ExchangeRateProperties.LookupPolicy.LATEST_ON_OR_BEFORE) {
            Optional<ExchangeRateRecord> older = repository
                    .findFirstBySourceCurrencyAndTargetCurrencyAndStatusAndEffectiveDateLessThanEqualOrderByEffectiveDateDesc(
                            base, target, ExchangeRateStatus.APPROVED, date);
            if (older.isPresent()) {
                return "No approved " + base + " to " + target + " exchange rate is available for the invoice date " + date
                        + ": the latest approved rate is dated " + describe(older.get()) + ", more than "
                        + properties.getMaxStalenessDays() + " days earlier. Please configure and approve the applicable "
                        + "exchange rate before proceeding with GST review.";
            }
        }
        return "No approved " + base + " to " + target + " exchange rate is available for the invoice date (" + date
                + "). Please configure and approve the applicable exchange rate before proceeding with GST review.";
    }

    /** "2026-12-01" for a one-day rate, "2026-12-01 to 2026-12-31" for a range. */
    private static String describe(ExchangeRateRecord r) {
        return r.getEffectiveFrom().equals(r.getEffectiveTo()) ? String.valueOf(r.getEffectiveFrom())
                : r.getEffectiveFrom() + " to " + r.getEffectiveTo();
    }
}
