package com.AccountReceivableManagement.service_Imple.tax_calculation;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineFilter;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelinePageDto;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineRowDto;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineSummaryDto;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Collator;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Turns the pipeline's rows into the one answer the Tax Calculation workspace
 * renders: a page of rows, the counts behind its stage tabs, the values its
 * dropdowns offer, and the pipeline-wide summary above the table.
 *
 * <p>All of this used to run in the browser, which is why the browser needed
 * every row. The rules are unchanged - same stage order, same "empty values
 * sort last", same per-currency totals - they have only moved to where the rows
 * already are.</p>
 *
 * <p>Two scopes matter and are deliberately different:</p>
 * <ul>
 *   <li>the <em>summary</em> and the dropdown values describe the whole
 *       pipeline, so the cards above the table do not move when the table is
 *       filtered;</li>
 *   <li>the <em>stage counts</em> next to the tabs describe the rows the
 *       toolbar allows, before the stage tab narrows them, so each tab says how
 *       many rows clicking it would show.</li>
 * </ul>
 */
@Component
public class TaxPipelineAssembler {

    private static final String ALL = "ALL";
    private static final String DEFAULT_CURRENCY = "USD";

    /** Pipeline order: not yet billable first, invoiced last. */
    private static final List<String> STAGE_ORDER = List.of(
            TaxPipelineRowDto.STAGE_UPCOMING,
            TaxPipelineRowDto.STAGE_TAXABLE,
            TaxPipelineRowDto.STAGE_TAX_CALCULATED,
            TaxPipelineRowDto.STAGE_INVOICED);

    /** Stages whose rows are waiting on finance to act. */
    private static final List<String> WAITING_STAGES = List.of(
            TaxPipelineRowDto.STAGE_TAXABLE,
            TaxPipelineRowDto.STAGE_TAX_CALCULATED);

    /** Waiting buckets, low to high risk; the last one has no upper bound. */
    private static final List<long[]> WAIT_BUCKET_BOUNDS = List.of(
            new long[] {7}, new long[] {30}, new long[] {60}, new long[] {Long.MAX_VALUE});
    private static final List<String> WAIT_BUCKET_KEYS = List.of("w7", "w30", "w60", "w60p");

    private static final DateTimeFormatter MONTH_KEY = DateTimeFormatter.ofPattern("yyyy-MM");

    /** Sorting compares text the way the table does: case- and accent-insensitive. */
    private static final Collator COLLATOR = collator();

    private static Collator collator() {
        Collator collator = Collator.getInstance(Locale.ROOT);
        collator.setStrength(Collator.SECONDARY);
        return collator;
    }

    /**
     * @param rows  every row of the pipeline, already normalized
     * @param filter what the workspace is asking for
     * @param page  zero-based page index
     * @param size  rows per page
     * @param today the date waiting times are measured against
     */
    public TaxPipelinePageDto assemble(
            List<TaxPipelineRowDto> rows, TaxPipelineFilter filter, int page, int size, LocalDate today) {

        List<TaxPipelineRowDto> ordered = new ArrayList<>(rows);
        ordered.sort(defaultOrder());

        List<TaxPipelineRowDto> toolbarFiltered = applyToolbarFilters(ordered, filter);
        List<TaxPipelineRowDto> staged = applyStage(toolbarFiltered, filter.getStage());

        List<TaxPipelineRowDto> sorted = sort(staged, filter);
        List<TaxPipelineRowDto> content = cutToPage(sorted, page, size);

        return TaxPipelinePageDto.builder()
                .page(PagedResponse.<TaxPipelineRowDto>builder()
                        .content(content)
                        .page(page)
                        .size(size)
                        .totalElements(sorted.size())
                        .totalPages(totalPages(sorted.size(), size))
                        .first(page == 0)
                        .last(page >= totalPages(sorted.size(), size) - 1)
                        .build())
                .filteredStageCounts(stageCounts(toolbarFiltered))
                .filteredTotal(toolbarFiltered.size())
                .summary(summarize(ordered, today))
                .options(options(ordered))
                .build();
    }

    /* ------------------------------------------------------------------ */
    /* Ordering                                                            */
    /* ------------------------------------------------------------------ */

    /** Pipeline stage first, then billing date ascending; rows with no date last. */
    private static Comparator<TaxPipelineRowDto> defaultOrder() {
        return Comparator
                .comparingInt((TaxPipelineRowDto r) -> STAGE_ORDER.indexOf(r.getStage()))
                .thenComparing(TaxPipelineRowDto::getBillingDate,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(TaxPipelineRowDto::getKey,
                        Comparator.nullsLast(Comparator.naturalOrder()));
    }

    /**
     * Applies the table's chosen column, keeping the table's two rules: a row
     * with no value for that column sorts last whichever way the column points,
     * and rows that tie keep the pipeline's own order.
     */
    private List<TaxPipelineRowDto> sort(List<TaxPipelineRowDto> rows, TaxPipelineFilter filter) {
        Function<TaxPipelineRowDto, Comparable<?>> accessor = sortAccessor(filter.getSortKey());
        if (accessor == null) {
            return rows;
        }
        int factor = filter.isAscending() ? 1 : -1;
        List<TaxPipelineRowDto> sorted = new ArrayList<>(rows);
        sorted.sort((a, b) -> {
            Comparable<?> left = accessor.apply(a);
            Comparable<?> right = accessor.apply(b);
            boolean leftEmpty = isEmpty(left);
            boolean rightEmpty = isEmpty(right);
            if (leftEmpty || rightEmpty) {
                if (leftEmpty && rightEmpty) {
                    return 0;
                }
                return leftEmpty ? 1 : -1;
            }
            return compareValues(left, right) * factor;
        });
        return sorted;
    }

    private Function<TaxPipelineRowDto, Comparable<?>> sortAccessor(String sortKey) {
        if (sortKey == null) {
            return null;
        }
        return switch (sortKey) {
            case "project" -> r -> blankToNull(r.getProjectName());
            case "billingType" -> TaxPipelineRowDto::getBillingType;
            // The table sorts the Billing Period column by the date it bills on.
            case "billingPeriod" -> TaxPipelineRowDto::getBillingDate;
            case "amount" -> TaxPipelineRowDto::getAmount;
            case "status" -> r -> STAGE_ORDER.indexOf(r.getStage());
            default -> null;
        };
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compareValues(Comparable<?> left, Comparable<?> right) {
        if (left instanceof String a && right instanceof String b) {
            return COLLATOR.compare(a, b);
        }
        return ((Comparable) left).compareTo(right);
    }

    private static boolean isEmpty(Object value) {
        return value == null || (value instanceof String s && s.isBlank());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /* ------------------------------------------------------------------ */
    /* Filtering                                                           */
    /* ------------------------------------------------------------------ */

    private List<TaxPipelineRowDto> applyToolbarFilters(List<TaxPipelineRowDto> rows, TaxPipelineFilter filter) {
        String search = filter.hasSearch() ? filter.getSearch().trim().toLowerCase() : null;
        List<TaxPipelineRowDto> kept = new ArrayList<>();
        for (TaxPipelineRowDto row : rows) {
            if (filter.getClientName() != null && !filter.getClientName().equals(row.getClientName())) {
                continue;
            }
            if (filter.getBillingType() != null && !filter.getBillingType().equals(row.getBillingType())) {
                continue;
            }
            if (filter.getTaxRegion() != null && !filter.getTaxRegion().equals(row.getTaxRegionName())) {
                continue;
            }
            if (filter.getMonth() != null && !filter.getMonth().equals(monthKey(row))) {
                continue;
            }
            if (search != null && (row.getSearchText() == null || !row.getSearchText().contains(search))) {
                continue;
            }
            kept.add(row);
        }
        return kept;
    }

    private List<TaxPipelineRowDto> applyStage(List<TaxPipelineRowDto> rows, String stage) {
        if (stage == null || ALL.equals(stage)) {
            return rows;
        }
        List<TaxPipelineRowDto> kept = new ArrayList<>();
        for (TaxPipelineRowDto row : rows) {
            if (stage.equals(row.getStage())) {
                kept.add(row);
            }
        }
        return kept;
    }

    private static List<TaxPipelineRowDto> cutToPage(List<TaxPipelineRowDto> rows, int page, int size) {
        int from = page * size;
        if (from >= rows.size()) {
            return List.of();
        }
        return List.copyOf(rows.subList(from, Math.min(from + size, rows.size())));
    }

    private static int totalPages(int total, int size) {
        return total == 0 ? 0 : (total + size - 1) / size;
    }

    /* ------------------------------------------------------------------ */
    /* Counts, options                                                     */
    /* ------------------------------------------------------------------ */

    private static Map<String, Long> stageCounts(List<TaxPipelineRowDto> rows) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put(ALL, (long) rows.size());
        STAGE_ORDER.forEach(stage -> counts.put(stage, 0L));
        for (TaxPipelineRowDto row : rows) {
            counts.computeIfPresent(row.getStage(), (key, value) -> value + 1);
        }
        return counts;
    }

    private TaxPipelinePageDto.Options options(List<TaxPipelineRowDto> rows) {
        Set<String> clients = new LinkedHashSet<>();
        Set<String> billingTypes = new LinkedHashSet<>();
        Set<String> regions = new LinkedHashSet<>();
        Set<String> months = new LinkedHashSet<>();
        for (TaxPipelineRowDto row : rows) {
            addIfPresent(clients, row.getClientName());
            addIfPresent(billingTypes, row.getBillingType());
            addIfPresent(regions, row.getTaxRegionName());
            addIfPresent(months, monthKey(row));
        }
        return TaxPipelinePageDto.Options.builder()
                .clients(sortedText(clients))
                .billingTypes(sortedText(billingTypes))
                .taxRegions(sortedText(regions))
                .months(sortedText(months).reversed())
                .build();
    }

    private static void addIfPresent(Set<String> target, String value) {
        if (value != null && !value.isBlank()) {
            target.add(value);
        }
    }

    private static List<String> sortedText(Set<String> values) {
        List<String> sorted = new ArrayList<>(values);
        sorted.sort(COLLATOR::compare);
        return sorted;
    }

    /* ------------------------------------------------------------------ */
    /* Summary                                                             */
    /* ------------------------------------------------------------------ */

    private TaxPipelineSummaryDto summarize(List<TaxPipelineRowDto> rows, LocalDate today) {
        String primaryCurrency = primaryCurrency(rows);

        Map<String, List<TaxPipelineSummaryDto.CurrencyTotal>> stageAmounts = new LinkedHashMap<>();
        for (String stage : STAGE_ORDER) {
            List<TaxPipelineRowDto> ofStage = new ArrayList<>();
            rows.forEach(row -> {
                if (stage.equals(row.getStage())) {
                    ofStage.add(row);
                }
            });
            stageAmounts.put(stage, sumByCurrency(ofStage, TaxPipelineRowDto::getAmount));
        }

        Set<String> billingTypes = new LinkedHashSet<>();
        Set<String> regions = new LinkedHashSet<>();
        BigDecimal taxedBase = BigDecimal.ZERO;
        BigDecimal taxedTax = BigDecimal.ZERO;
        for (TaxPipelineRowDto row : rows) {
            billingTypes.add(row.getBillingType() == null ? "Other" : row.getBillingType());
            addIfPresent(regions, row.getTaxRegionName());
            if (row.getTotalTaxAmount() != null
                    && row.getAmount() != null
                    && row.getAmount().signum() != 0
                    && currencyOf(row).equals(primaryCurrency)) {
                taxedBase = taxedBase.add(row.getAmount());
                taxedTax = taxedTax.add(row.getTotalTaxAmount());
            }
        }

        return TaxPipelineSummaryDto.builder()
                .stageCounts(stageCounts(rows))
                .stageAmounts(stageAmounts)
                .totalValue(sumByCurrency(rows, TaxPipelineRowDto::getAmount))
                .totalTax(sumByCurrency(rows, TaxPipelineRowDto::getTotalTaxAmount))
                .grandTotal(sumByCurrency(rows, TaxPipelineRowDto::getGrandTotal))
                .effectiveRate(taxedBase.signum() == 0
                        ? null
                        : taxedTax.multiply(BigDecimal.valueOf(100))
                                .divide(taxedBase, 2, RoundingMode.HALF_UP))
                .primaryCurrency(primaryCurrency)
                .billingTypeCount(billingTypes.size())
                .taxRegionCount(regions.size())
                .months(monthTotals(rows, primaryCurrency))
                .waiting(waiting(rows, primaryCurrency, today))
                .build();
    }

    /** The currency most rows are billed in; USD when the pipeline is empty. */
    private static String primaryCurrency(List<TaxPipelineRowDto> rows) {
        Map<String, Long> counts = new LinkedHashMap<>();
        rows.forEach(row -> counts.merge(currencyOf(row), 1L, Long::sum));
        return counts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(DEFAULT_CURRENCY);
    }

    private static String currencyOf(TaxPipelineRowDto row) {
        return row.getCurrencyCode() == null || row.getCurrencyCode().isBlank()
                ? DEFAULT_CURRENCY
                : row.getCurrencyCode();
    }

    /** One total per currency, largest first - currencies are never added together. */
    private static List<TaxPipelineSummaryDto.CurrencyTotal> sumByCurrency(
            List<TaxPipelineRowDto> rows, Function<TaxPipelineRowDto, BigDecimal> field) {

        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        for (TaxPipelineRowDto row : rows) {
            BigDecimal value = field.apply(row);
            if (value == null) {
                continue;
            }
            totals.merge(currencyOf(row), value, BigDecimal::add);
        }
        List<TaxPipelineSummaryDto.CurrencyTotal> result = new ArrayList<>();
        totals.forEach((currency, total) -> result.add(
                TaxPipelineSummaryDto.CurrencyTotal.builder().currency(currency).total(total).build()));
        result.sort(Comparator.comparing(TaxPipelineSummaryDto.CurrencyTotal::getTotal).reversed());
        return result;
    }

    /**
     * Value per billing month, split by stage. A row of any currency is counted;
     * only rows in the primary currency are added to the money, so the chart
     * never sums two currencies into one bar.
     */
    private static List<TaxPipelineSummaryDto.MonthTotal> monthTotals(
            List<TaxPipelineRowDto> rows, String primaryCurrency) {

        Map<String, TaxPipelineSummaryDto.MonthTotal> byMonth = new TreeMap<>();
        for (TaxPipelineRowDto row : rows) {
            String month = monthKey(row);
            if (month == null) {
                continue;
            }
            TaxPipelineSummaryDto.MonthTotal bucket = byMonth.computeIfAbsent(month, key -> {
                Map<String, BigDecimal> byStage = new LinkedHashMap<>();
                STAGE_ORDER.forEach(stage -> byStage.put(stage, BigDecimal.ZERO));
                return TaxPipelineSummaryDto.MonthTotal.builder()
                        .month(key)
                        .count(0)
                        .total(BigDecimal.ZERO)
                        .byStage(byStage)
                        .build();
            });
            bucket.setCount(bucket.getCount() + 1);
            if (row.getAmount() == null || !currencyOf(row).equals(primaryCurrency)) {
                continue;
            }
            bucket.setTotal(bucket.getTotal().add(row.getAmount()));
            bucket.getByStage().computeIfPresent(row.getStage(), (stage, total) -> total.add(row.getAmount()));
        }
        return new ArrayList<>(byMonth.values());
    }

    /**
     * How long rows that finance still has to act on have been waiting, measured
     * from the date they bill on. Rows of any currency are counted; only rows in
     * the primary currency are added to a bucket's value.
     */
    private static TaxPipelineSummaryDto.Waiting waiting(
            List<TaxPipelineRowDto> rows, String primaryCurrency, LocalDate today) {

        List<TaxPipelineSummaryDto.Waiting.Bucket> buckets = new ArrayList<>();
        for (String key : WAIT_BUCKET_KEYS) {
            buckets.add(TaxPipelineSummaryDto.Waiting.Bucket.builder()
                    .key(key).count(0).taxable(0).calculated(0).amount(BigDecimal.ZERO).build());
        }

        long totalDays = 0;
        long counted = 0;
        TaxPipelineSummaryDto.Waiting.Oldest oldest = null;

        for (TaxPipelineRowDto row : rows) {
            if (!WAITING_STAGES.contains(row.getStage()) || row.getBillingDate() == null) {
                continue;
            }
            long days = Math.max(0, ChronoUnit.DAYS.between(row.getBillingDate(), today));
            TaxPipelineSummaryDto.Waiting.Bucket bucket = buckets.get(bucketIndex(days));
            bucket.setCount(bucket.getCount() + 1);
            if (TaxPipelineRowDto.STAGE_TAXABLE.equals(row.getStage())) {
                bucket.setTaxable(bucket.getTaxable() + 1);
            } else {
                bucket.setCalculated(bucket.getCalculated() + 1);
            }
            if (row.getAmount() != null && currencyOf(row).equals(primaryCurrency)) {
                bucket.setAmount(bucket.getAmount().add(row.getAmount()));
            }
            totalDays += days;
            counted++;
            if (oldest == null || days > oldest.getDays()) {
                oldest = TaxPipelineSummaryDto.Waiting.Oldest.builder()
                        .days(days)
                        .client(row.getClientName())
                        .project(row.getProjectName())
                        .stage(row.getStage())
                        .build();
            }
        }

        return TaxPipelineSummaryDto.Waiting.builder()
                .count(counted)
                .avgDays(counted == 0 ? 0 : Math.round((double) totalDays / counted))
                .stale(buckets.get(2).getCount() + buckets.get(3).getCount())
                .buckets(buckets)
                .oldest(oldest)
                .build();
    }

    private static int bucketIndex(long days) {
        for (int i = 0; i < WAIT_BUCKET_BOUNDS.size(); i++) {
            if (days <= WAIT_BUCKET_BOUNDS.get(i)[0]) {
                return i;
            }
        }
        return WAIT_BUCKET_BOUNDS.size() - 1;
    }

    /** The {@code yyyy-MM} the row bills in, or null when it has no billing date. */
    private static String monthKey(TaxPipelineRowDto row) {
        return row.getBillingDate() == null ? null : row.getBillingDate().format(MONTH_KEY);
    }
}
