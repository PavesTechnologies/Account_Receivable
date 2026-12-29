package com.AccountReceivableManagement.service_Imple.dashboard;

import com.AccountReceivableManagement.config.dashboard.FinanceOverviewProperties;
import com.AccountReceivableManagement.dto.dashboard.finance.ArFinanceOverviewDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceAgingBucketDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceAttentionItemDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceCustomerOptionDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceCustomerRollupDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceMetricDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceTrendPointDto;
import com.AccountReceivableManagement.repo.dashboard.FinanceOverviewQueryRepository;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceAmountByKeyCurrencyRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceClientDatedRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceDatedTotalRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinancePendingInvoiceRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceReceivableRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceSettlementRow;
import com.AccountReceivableManagement.service_Imple.currency.CurrencyConversionService;
import com.AccountReceivableManagement.service_interface.dashboard.FinanceOverviewService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Builds the AR section of the Financial Overview dashboard.
 *
 * <p>Balances here are rebuilt as at a date rather than read off the receivable
 * row, because the dashboard can be pointed at any past month and
 * {@code Receivable.outstandingBalance} only ever holds today's figure. The
 * rebuild loads the receivables raised by that date and subtracts the payment
 * allocations and approved adjustments applied by the same date.
 *
 * <p><b>Currency.</b> Every figure is reported in one currency, because the
 * page adds AR, AP and expense totals together. Documents billed in anything
 * else are converted through {@link ReportingAmounts}, at the rate approved for
 * the document's own date - never at today's rate, so a past month does not
 * change value as rates move.
 *
 * <p>Where the conversion happens differs between a flow and a balance, and the
 * difference is deliberate. An invoiced or collected amount is converted as it
 * is read, at its own date: that is what the money was worth when it moved. A
 * balance is netted <em>first</em>, in the currency the invoice was billed in,
 * and only the amount still open is converted. Converting each movement
 * separately would leave the exchange difference between billing day and
 * payment day sitting in the balance, so a fully settled invoice could still
 * report a few rupees outstanding - an artefact of the rates, not a debt.
 */
@Service
@Transactional(readOnly = true)
public class FinanceOverviewServiceImpl implements FinanceOverviewService {

    /** Buckets match the frontend's AGEING_BUCKETS, which keys on these ids. */
    private static final List<AgingBand> BANDS = List.of(
            new AgingBand("current", "Not due", 0, 0),
            new AgingBand("d30", "1-30", 1, 30),
            new AgingBand("d60", "31-60", 31, 60),
            new AgingBand("d90", "61-90", 61, 90),
            new AgingBand("d90p", "90+", 91, null));

    private final FinanceOverviewQueryRepository repository;
    private final FinanceOverviewProperties properties;
    private final CurrencyConversionService conversion;
    private final Clock clock;

    @Autowired
    public FinanceOverviewServiceImpl(FinanceOverviewQueryRepository repository,
                                      FinanceOverviewProperties properties,
                                      CurrencyConversionService conversion) {
        this(repository, properties, conversion, Clock.systemDefaultZone());
    }

    /** Visible for tests, which pin the clock so "today" is not the day the suite runs. */
    public FinanceOverviewServiceImpl(FinanceOverviewQueryRepository repository,
                                      FinanceOverviewProperties properties,
                                      CurrencyConversionService conversion,
                                      Clock clock) {
        this.repository = repository;
        this.properties = properties;
        this.conversion = conversion;
        this.clock = clock;
    }

    @Override
    public ArFinanceOverviewDto getArOverview(LocalDate from, LocalDate to,
                                              LocalDate compareFrom, LocalDate compareTo,
                                              UUID clientId, Integer trendMinMonths) {
        validateRange(from, to);
        Range period = new Range(from, to);
        Range prior = comparisonRange(period, compareFrom, compareTo);

        // One converter per request: it caches each rate it looks up and
        // remembers every date it could not find one for.
        ReportingAmounts money = new ReportingAmounts(conversion, properties.getBaseCurrency());
        LocalDate today = LocalDate.now(clock);

        // ---------------------------------------------------------- flows
        Totals invoiced = fold(repository.sumInvoicedDated(period.start(), period.end(), clientId), money);
        Totals invoicedPrior = fold(repository.sumInvoicedDated(prior.start(), prior.end(), clientId), money);
        Totals collected = fold(repository.sumCollectedDated(period.start(), period.end(), clientId), money);
        Totals collectedPrior = fold(repository.sumCollectedDated(prior.start(), prior.end(), clientId), money);

        // ------------------------------------------------------- balances
        Snapshot closing = snapshotAt(period.end(), money, clientId);
        Snapshot priorClosing = snapshotAt(prior.end(), money, clientId);
        BigDecimal opening = snapshotAt(period.start().minusDays(1), money, clientId).total();

        // --------------------------------------------------------- queues
        Totals pending = fold(repository.sumPendingApproval(clientId), money);

        // ---------------------------------------------------- derivations
        BigDecimal notYetDue = closing.bandAmount("current");
        BigDecimal collectible = opening.add(invoiced.amount()).subtract(notYetDue);

        Map<UUID, Integer> daysToPayByClient = daysToPay(period.end(), clientId);

        return ArFinanceOverviewDto.builder()
                .from(period.start())
                .to(period.end())
                .compareFrom(prior.start())
                .compareTo(prior.end())
                .asOf(today)
                .generatedAt(LocalDateTime.now(clock))
                .currency(money.reportingCurrency())
                .invoiced(FinanceMetricDto.of(invoiced.amount(), invoicedPrior.amount(),
                        invoiced.count(), invoicedPrior.count()))
                .collected(FinanceMetricDto.of(collected.amount(), collectedPrior.amount(),
                        collected.count(), collectedPrior.count()))
                .outstanding(FinanceMetricDto.of(closing.total(), priorClosing.total(),
                        closing.openCount(), priorClosing.openCount()))
                .overdue(FinanceMetricDto.of(closing.overdue(), priorClosing.overdue(),
                        closing.overdueCount(), priorClosing.overdueCount()))
                .openingOutstanding(scale(opening))
                .aging(closing.buckets())
                .collectionRate(collectionRate(collected.amount(), collectible))
                .avgDaysToPay(mean(daysToPayByClient.values()))
                .pendingApproval(FinanceMetricDto.ofCurrent(pending.amount(), pending.count()))
                .needsAttention(attentionItems(today, money, clientId))
                .trend(trend(period, money, clientId, today, trendMinMonths))
                .customers(customers(period, closing, daysToPayByClient, money, clientId))
                // Built last: the converter only knows what it could not convert
                // once every figure above has asked it for a rate.
                .notes(notes(period, money))
                .build();
    }

    /**
     * Folds per-date, per-currency subtotals into one amount in the reporting
     * currency. Rows whose date has no approved rate are left out, and counted
     * as dropped so the page can say how many.
     */
    private static Totals fold(List<FinanceDatedTotalRow> rows, ReportingAmounts money) {
        BigDecimal amount = BigDecimal.ZERO;
        long count = 0;
        for (FinanceDatedTotalRow row : rows) {
            Optional<BigDecimal> converted =
                    money.convertDocument(row.amount(), row.currency(), row.date());
            if (converted.isEmpty()) continue;
            amount = amount.add(converted.get());
            count += row.count();
        }
        return new Totals(amount, count);
    }

    /** An amount in the reporting currency and how many documents made it up. */
    private record Totals(BigDecimal amount, long count) {
        static final Totals EMPTY = new Totals(BigDecimal.ZERO, 0);
    }

    @Override
    public List<FinanceCustomerOptionDto> getCustomerOptions() {
        return repository.findCustomerOptions().stream()
                .filter(row -> row[0] != null)
                .map(row -> FinanceCustomerOptionDto.builder()
                        .id((UUID) row[0])
                        .name(row[1] == null ? "Unnamed customer" : (String) row[1])
                        .build())
                .toList();
    }

    // ------------------------------------------------------------------------
    // Balances as at a date
    // ------------------------------------------------------------------------

    /**
     * Open balances on {@code asOf}, bucketed by age and totalled per customer.
     * A receivable is on the books once it has been raised; what is left on it
     * is its original amount less payments and approved adjustments applied by
     * that date.
     */
    private Snapshot snapshotAt(LocalDate asOf, ReportingAmounts money, UUID clientId) {
        List<FinanceReceivableRow> raised = repository.findReceivablesRaisedBy(asOf, clientId);
        Map<UUID, Map<String, BigDecimal>> allocated = byKeyAndCurrency(
                repository.sumAllocatedByReceivable(asOf, clientId));
        Map<UUID, Map<String, BigDecimal>> adjusted = byKeyAndCurrency(
                repository.sumAdjustedByReceivable(asOf, clientId));

        Map<String, Band> bands = new LinkedHashMap<>();
        BANDS.forEach(b -> bands.put(b.key(), new Band()));
        Map<UUID, PartyBalance> parties = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal overdue = BigDecimal.ZERO;
        long openCount = 0;
        long overdueCount = 0;

        for (FinanceReceivableRow row : raised) {
            // Netted in the currency the invoice was billed in, so a settled
            // invoice lands on exactly zero instead of an exchange difference.
            BigDecimal owed = nz(row.invoiceAmount())
                    .subtract(applied(allocated, row))
                    .subtract(applied(adjusted, row));
            if (owed.signum() <= 0) continue;

            Optional<BigDecimal> converted =
                    money.convertDocument(owed, row.currency(), row.invoiceDate());
            if (converted.isEmpty()) continue;
            BigDecimal balance = converted.get();

            int daysPastDue = row.dueDate() == null ? 0 : (int) ChronoUnit.DAYS.between(row.dueDate(), asOf);
            AgingBand band = bandFor(daysPastDue);
            Band bucket = bands.get(band.key());
            bucket.amount = bucket.amount.add(balance);
            bucket.count++;

            total = total.add(balance);
            openCount++;

            PartyBalance party = parties.computeIfAbsent(row.clientId(),
                    id -> new PartyBalance(id, row.clientName()));
            party.outstanding = party.outstanding.add(balance);
            party.open++;

            if (!"current".equals(band.key())) {
                overdue = overdue.add(balance);
                overdueCount++;
                party.overdue = party.overdue.add(balance);
                if (party.oldestOverdueDays < daysPastDue) party.oldestOverdueDays = daysPastDue;
            }
        }

        List<FinanceAgingBucketDto> buckets = BANDS.stream()
                .map(b -> {
                    Band value = bands.get(b.key());
                    return FinanceAgingBucketDto.builder()
                            .key(b.key())
                            .label(b.label())
                            .minDays(b.minDays())
                            .maxDays(b.maxDays())
                            .amount(scale(value.amount))
                            .count(value.count)
                            .build();
                })
                .toList();

        return new Snapshot(total, overdue, openCount, overdueCount, buckets, parties);
    }

    private static AgingBand bandFor(int daysPastDue) {
        if (daysPastDue <= 0) return BANDS.get(0);
        for (AgingBand band : BANDS) {
            if (band.minDays() == 0) continue;
            if (band.maxDays() == null || daysPastDue <= band.maxDays()) return band;
        }
        return BANDS.get(BANDS.size() - 1);
    }

    // ------------------------------------------------------------------------
    // Breakdowns
    // ------------------------------------------------------------------------

    private List<FinanceTrendPointDto> trend(Range period, ReportingAmounts money, UUID clientId,
                                             LocalDate today, Integer minMonths) {
        // The chart wants a run-up of context months, so the trend can start
        // earlier than the selected period even though every other figure here
        // is confined to it.
        LocalDate trendStart = trendStart(period, minMonths);

        Map<String, Totals> invoiced = foldByMonth(
                repository.sumInvoicedDated(trendStart, period.end(), clientId), money);
        Map<String, Totals> collected = foldByMonth(
                repository.sumCollectedDated(trendStart, period.end(), clientId), money);

        List<FinanceTrendPointDto> points = new ArrayList<>();
        YearMonth cursor = YearMonth.from(trendStart);
        YearMonth last = YearMonth.from(period.end());
        YearMonth thisMonth = YearMonth.from(today);
        while (!cursor.isAfter(last)) {
            String key = cursor.toString();
            Totals in = invoiced.getOrDefault(key, Totals.EMPTY);
            Totals got = collected.getOrDefault(key, Totals.EMPTY);
            points.add(FinanceTrendPointDto.builder()
                    .month(key)
                    .invoiced(scale(in.amount()))
                    .collected(scale(got.amount()))
                    .invoiceCount(in.count())
                    .partial(cursor.equals(thisMonth) || cursor.atEndOfMonth().isAfter(period.end()))
                    .selected(!cursor.isBefore(YearMonth.from(period.start())))
                    .build());
            cursor = cursor.plusMonths(1);
        }
        return points;
    }

    /** Converted totals per calendar month, keyed the way YearMonth prints. */
    private static Map<String, Totals> foldByMonth(List<FinanceDatedTotalRow> rows, ReportingAmounts money) {
        Map<String, List<FinanceDatedTotalRow>> byMonth = new LinkedHashMap<>();
        for (FinanceDatedTotalRow row : rows) {
            if (row.date() == null) continue;
            byMonth.computeIfAbsent(YearMonth.from(row.date()).toString(), k -> new ArrayList<>()).add(row);
        }
        Map<String, Totals> folded = new LinkedHashMap<>();
        byMonth.forEach((month, monthRows) -> folded.put(month, fold(monthRows, money)));
        return folded;
    }

    /** Where the trend chart starts: early enough to show {@code minMonths} of context. */
    private LocalDate trendStart(Range period, Integer minMonths) {
        int months = minMonths == null ? properties.getTrendMinMonths() : minMonths;
        if (months <= 0) return period.start();
        LocalDate runUp = YearMonth.from(period.end()).minusMonths(months - 1L).atDay(1);
        return runUp.isBefore(period.start()) ? runUp : period.start();
    }

    private List<FinanceCustomerRollupDto> customers(Range period, Snapshot closing,
                                                     Map<UUID, Integer> daysToPay,
                                                     ReportingAmounts money, UUID clientId) {
        List<FinanceClientDatedRow> invoicedRows =
                repository.sumInvoicedByClientDated(period.start(), period.end(), clientId);
        List<FinanceClientDatedRow> collectedRows =
                repository.sumCollectedByClientDated(period.start(), period.end(), clientId);
        Map<UUID, Totals> invoiced = foldByClient(invoicedRows, money);
        Map<UUID, Totals> collected = foldByClient(collectedRows, money);

        Map<UUID, String> names = new LinkedHashMap<>();
        Stream.concat(invoicedRows.stream(), collectedRows.stream())
                .filter(r -> r.clientId() != null)
                .forEach(r -> names.putIfAbsent(r.clientId(), r.clientName()));

        Map<UUID, FinanceCustomerRollupDto.FinanceCustomerRollupDtoBuilder> rows = new LinkedHashMap<>();
        closing.parties().forEach((id, party) -> rows.put(id, FinanceCustomerRollupDto.builder()
                .id(id)
                .name(party.name)
                .outstanding(scale(party.outstanding))
                .overdue(scale(party.overdue))
                .current(scale(party.outstanding.subtract(party.overdue)))
                .openCount(party.open)
                .oldestOverdueDays(party.oldestOverdueDays)
                .risk(risk(party))));

        invoiced.keySet().forEach(id -> rows.computeIfAbsent(id, key -> emptyRow(key, names.get(key))));
        collected.keySet().forEach(id -> rows.computeIfAbsent(id, key -> emptyRow(key, names.get(key))));

        return rows.entrySet().stream()
                .map(entry -> {
                    UUID id = entry.getKey();
                    return entry.getValue()
                            .invoiced(scale(invoiced.getOrDefault(id, Totals.EMPTY).amount()))
                            .collected(scale(collected.getOrDefault(id, Totals.EMPTY).amount()))
                            .avgDaysToPay(daysToPay.get(id))
                            .build();
                })
                .filter(r -> r.getInvoiced().signum() != 0
                        || r.getCollected().signum() != 0
                        || r.getOutstanding().signum() != 0)
                .sorted(Comparator.comparing(FinanceCustomerRollupDto::getOutstanding).reversed()
                        .thenComparing(FinanceCustomerRollupDto::getInvoiced, Comparator.reverseOrder()))
                .limit(properties.getCustomerLimit())
                .toList();
    }

    /** Converted totals per client, from its per-date, per-currency subtotals. */
    private static Map<UUID, Totals> foldByClient(List<FinanceClientDatedRow> rows, ReportingAmounts money) {
        Map<UUID, Totals> totals = new LinkedHashMap<>();
        for (FinanceClientDatedRow row : rows) {
            if (row.clientId() == null) continue;
            Optional<BigDecimal> converted =
                    money.convertDocument(row.amount(), row.currency(), row.date());
            if (converted.isEmpty()) continue;
            Totals running = totals.getOrDefault(row.clientId(), Totals.EMPTY);
            totals.put(row.clientId(),
                    new Totals(running.amount().add(converted.get()), running.count() + row.count()));
        }
        return totals;
    }

    private static FinanceCustomerRollupDto.FinanceCustomerRollupDtoBuilder emptyRow(UUID id, String name) {
        return FinanceCustomerRollupDto.builder()
                .id(id)
                .name(name)
                .outstanding(BigDecimal.ZERO.setScale(2))
                .overdue(BigDecimal.ZERO.setScale(2))
                .current(BigDecimal.ZERO.setScale(2))
                .openCount(0)
                .oldestOverdueDays(0)
                .risk("GOOD");
    }

    /** Mirrors the frontend's wording: heavily or long overdue is AT_RISK, a little is WATCH. */
    private static String risk(PartyBalance party) {
        if (party.outstanding.signum() == 0) return "GOOD";
        BigDecimal share = party.overdue.divide(party.outstanding, 4, RoundingMode.HALF_UP);
        if (party.oldestOverdueDays > 90 || share.compareTo(new BigDecimal("0.50")) > 0) return "AT_RISK";
        if (share.compareTo(new BigDecimal("0.15")) > 0) return "WATCH";
        return "GOOD";
    }

    private List<FinanceAttentionItemDto> attentionItems(LocalDate today, ReportingAmounts money, UUID clientId) {
        List<FinanceAttentionItemDto> items = new ArrayList<>();

        Map<UUID, Map<String, BigDecimal>> allocated =
                byKeyAndCurrency(repository.sumAllocatedByReceivable(today, clientId));
        Map<UUID, Map<String, BigDecimal>> adjusted =
                byKeyAndCurrency(repository.sumAdjustedByReceivable(today, clientId));

        repository.findReceivablesRaisedBy(today, clientId).stream()
                .map(row -> {
                    BigDecimal owed = nz(row.invoiceAmount())
                            .subtract(applied(allocated, row))
                            .subtract(applied(adjusted, row));
                    // Shown in the reporting currency like every other amount
                    // on the page; an unconvertible one is left out entirely.
                    BigDecimal balance = owed.signum() <= 0 ? BigDecimal.ZERO
                            : money.convert(owed, row.currency(), row.invoiceDate()).orElse(BigDecimal.ZERO);
                    int daysOverdue = row.dueDate() == null
                            ? 0 : (int) ChronoUnit.DAYS.between(row.dueDate(), today);
                    return Map.entry(row, new BigDecimal[]{balance, BigDecimal.valueOf(daysOverdue)});
                })
                .filter(e -> e.getValue()[0].signum() > 0 && e.getValue()[1].intValue() > 0)
                .sorted(Comparator.<Map.Entry<FinanceReceivableRow, BigDecimal[]>, Integer>comparing(
                        e -> e.getValue()[1].intValue()).reversed())
                .limit(properties.getAttentionLimit())
                .forEach(e -> items.add(FinanceAttentionItemDto.builder()
                        .kind("OVERDUE_RECEIVABLE")
                        .invoiceId(e.getKey().invoiceId())
                        .receivableId(e.getKey().receivableId())
                        .invoiceNumber(e.getKey().invoiceNumber())
                        .clientId(e.getKey().clientId())
                        .clientName(e.getKey().clientName())
                        .projectName(e.getKey().projectName())
                        .dueDate(e.getKey().dueDate())
                        .amount(scale(e.getValue()[0]))
                        .ageDays(e.getValue()[1].intValue())
                        .build()));

        repository.findPendingApprovalInvoices(clientId, properties.getAttentionLimit())
                .forEach(row -> items.add(FinanceAttentionItemDto.builder()
                        .kind("PENDING_APPROVAL")
                        .invoiceId(row.invoiceId())
                        .invoiceNumber(row.invoiceNumber())
                        .clientId(row.clientId())
                        .clientName(row.clientName())
                        .projectName(row.projectName())
                        .dueDate(row.dueDate())
                        .amount(scale(money.convert(nz(row.grandTotal()), row.currency(), row.invoiceDate())
                                .orElse(BigDecimal.ZERO)))
                        .ageDays(row.invoiceDate() == null
                                ? 0 : (int) ChronoUnit.DAYS.between(row.invoiceDate(), today))
                        .build()));

        return items;
    }

    /** Mean days from invoice to final payment per customer, over recently settled invoices. */
    private Map<UUID, Integer> daysToPay(LocalDate asOf, UUID clientId) {
        LocalDate earliest = asOf.minusDays(properties.getDaysToPayWindowDays());
        Map<UUID, List<Long>> byClient = new LinkedHashMap<>();
        for (FinanceSettlementRow row : repository.findSettlements(clientId)) {
            if (row.clientId() == null || row.invoiceDate() == null || row.lastPaymentDate() == null) continue;
            if (row.lastPaymentDate().isAfter(asOf) || row.lastPaymentDate().isBefore(earliest)) continue;
            byClient.computeIfAbsent(row.clientId(), id -> new ArrayList<>())
                    .add(ChronoUnit.DAYS.between(row.invoiceDate(), row.lastPaymentDate()));
        }
        Map<UUID, Integer> means = new LinkedHashMap<>();
        byClient.forEach((id, days) -> means.put(id,
                (int) Math.round(days.stream().mapToLong(Long::longValue).average().orElse(0))));
        return means;
    }

    private List<String> notes(Range period, ReportingAmounts money) {
        List<String> notes = new ArrayList<>();
        notes.add("Amounts are shown in " + money.reportingCurrency()
                + ". Documents billed in another currency are converted at the approved rate for the document's own date.");

        // Said plainly, because the alternative is a figure that is quietly too
        // small with nothing on screen to explain it.
        if (!money.complete()) {
            notes.add("Some documents are left out: no approved exchange rate covers "
                    + String.join("; ", money.shortfalls())
                    + ". A Finance Manager must approve the rate before they appear.");
        }
        notes.add("Outstanding, overdue and ageing are the position at " + period.end()
                + "; the attention list is live as of today.");
        return notes;
    }

    // ------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------

    private void validateRange(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("Both from and to are required. Use the yyyy-MM-dd format.");
        }
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from (" + from + ") must not be after to (" + to + ").");
        }
        long days = ChronoUnit.DAYS.between(from, to);
        if (days > properties.getMaxRangeDays()) {
            throw new IllegalArgumentException("The period is too long: at most "
                    + properties.getMaxRangeDays() + " days may be requested at once.");
        }
    }

    /** The caller's comparison period, or the span immediately before the selected one. */
    private static Range comparisonRange(Range period, LocalDate compareFrom, LocalDate compareTo) {
        if (compareFrom != null && compareTo != null) {
            if (compareFrom.isAfter(compareTo)) {
                throw new IllegalArgumentException(
                        "compareFrom (" + compareFrom + ") must not be after compareTo (" + compareTo + ").");
            }
            return new Range(compareFrom, compareTo);
        }
        long length = ChronoUnit.DAYS.between(period.start(), period.end()) + 1;
        return new Range(period.start().minusDays(length), period.end().minusDays(length));
    }

    private static BigDecimal collectionRate(BigDecimal collected, BigDecimal collectible) {
        if (collectible == null || collectible.signum() <= 0) return BigDecimal.ZERO.setScale(2);
        BigDecimal rate = nz(collected).multiply(BigDecimal.valueOf(100))
                .divide(collectible, 2, RoundingMode.HALF_UP);
        return rate.min(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
    }

    private static Integer mean(java.util.Collection<Integer> values) {
        if (values == null || values.isEmpty()) return null;
        return (int) Math.round(values.stream().mapToInt(Integer::intValue).average().orElse(0));
    }

    private static Map<UUID, Map<String, BigDecimal>> byKeyAndCurrency(List<FinanceAmountByKeyCurrencyRow> rows) {
        Map<UUID, Map<String, BigDecimal>> map = new LinkedHashMap<>();
        for (FinanceAmountByKeyCurrencyRow row : rows) {
            if (row.key() == null) continue;
            map.computeIfAbsent(row.key(), k -> new LinkedHashMap<>())
                    .merge(currencyOf(row.currency()), nz(row.amount()), BigDecimal::add);
        }
        return map;
    }

    /**
     * What has been applied to a receivable, in the receivable's own currency.
     *
     * <p>A payment or adjustment recorded against it in some other currency is
     * ignored rather than subtracted at face value: taking 500 USD off a rupee
     * invoice would overstate what the customer has paid by roughly ninety
     * times. In practice a receivable and its payments share a currency, so
     * this guards a case that should not arise rather than one that does.
     */
    private static BigDecimal applied(Map<UUID, Map<String, BigDecimal>> byCurrency, FinanceReceivableRow row) {
        Map<String, BigDecimal> amounts = byCurrency.get(row.receivableId());
        if (amounts == null) return BigDecimal.ZERO;
        return amounts.getOrDefault(currencyOf(row.currency()), BigDecimal.ZERO);
    }

    private static String currencyOf(String code) {
        return code == null ? "" : code.trim().toUpperCase();
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal scale(BigDecimal value) {
        return nz(value).setScale(2, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------------
    // Internal value holders
    // ------------------------------------------------------------------------

    private record Range(LocalDate start, LocalDate end) {
    }

    private record AgingBand(String key, String label, int minDays, Integer maxDays) {
    }

    private static final class Band {
        private BigDecimal amount = BigDecimal.ZERO;
        private long count;
    }

    private static final class PartyBalance {
        private final UUID id;
        private final String name;
        private BigDecimal outstanding = BigDecimal.ZERO;
        private BigDecimal overdue = BigDecimal.ZERO;
        private long open;
        private int oldestOverdueDays;

        private PartyBalance(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private record Snapshot(BigDecimal total, BigDecimal overdue, long openCount, long overdueCount,
                            List<FinanceAgingBucketDto> buckets, Map<UUID, PartyBalance> parties) {

        BigDecimal bandAmount(String key) {
            return buckets.stream()
                    .filter(b -> b.getKey().equals(key))
                    .map(FinanceAgingBucketDto::getAmount)
                    .findFirst()
                    .orElse(BigDecimal.ZERO);
        }
    }
}
