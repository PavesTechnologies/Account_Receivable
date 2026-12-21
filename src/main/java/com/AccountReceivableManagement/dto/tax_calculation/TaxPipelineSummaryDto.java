package com.AccountReceivableManagement.dto.tax_calculation;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Everything the Tax Calculation workspace shows about the pipeline as a whole:
 * the stage cards, the totals strip and the two Insights charts.
 *
 * <p>These used to be computed in the browser from the full pipeline, which is
 * why the full pipeline had to be downloaded. They are aggregates over the same
 * rows, so the server works them out while it is already reading those rows, and
 * the browser receives one page of rows plus this.</p>
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class TaxPipelineSummaryDto {

    /** Row count per stage, plus {@code ALL}. Every stage is present, zero included. */
    private Map<String, Long> stageCounts;

    /** Taxable value per stage, split by currency. Every stage is present. */
    private Map<String, List<CurrencyTotal>> stageAmounts;

    /** Taxable value of the whole pipeline, split by currency, largest first. */
    private List<CurrencyTotal> totalValue;

    /** Tax calculated so far, split by currency. */
    private List<CurrencyTotal> totalTax;

    /** Taxable value plus tax, split by currency. */
    private List<CurrencyTotal> grandTotal;

    /**
     * Tax as a percentage of the taxable value, over rows in
     * {@link #primaryCurrency} that have both. Null when nothing has been taxed.
     */
    private BigDecimal effectiveRate;

    /** The currency most rows are billed in; the breakdowns above lead with it. */
    private String primaryCurrency;

    /** How many distinct billing types and tax regions the pipeline spans. */
    private int billingTypeCount;
    private int taxRegionCount;

    /** Value and counts per billing month, keyed {@code yyyy-MM}. */
    private List<MonthTotal> months;

    /** How long taxable and tax-calculated rows have been waiting on finance. */
    private Waiting waiting;

    /** One currency's share of a total. */
    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class CurrencyTotal {
        private String currency;
        private BigDecimal total;
    }

    /** One billing month: how many rows bill in it, and for how much, by stage. */
    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class MonthTotal {
        /** {@code yyyy-MM}. */
        private String month;
        private long count;
        /** Value in the pipeline's primary currency; other currencies are not mixed in. */
        private BigDecimal total;
        /** The same value split by stage. */
        private Map<String, BigDecimal> byStage;
    }

    /** The Insights tab's waiting-time breakdown. */
    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class Waiting {
        private long count;
        private long avgDays;
        /** Rows that have waited more than 30 days. */
        private long stale;
        private List<Bucket> buckets;
        private Oldest oldest;

        @Data
        @Builder
        @AllArgsConstructor
        @NoArgsConstructor
        public static class Bucket {
            private String key;
            private long count;
            private long taxable;
            private long calculated;
            private BigDecimal amount;
        }

        @Data
        @Builder
        @AllArgsConstructor
        @NoArgsConstructor
        public static class Oldest {
            private long days;
            private String client;
            private String project;
            private String stage;
        }
    }
}
