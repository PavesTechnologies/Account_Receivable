package com.AccountReceivableManagement.dto.dashboard.finance;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Accounts Receivable's contribution to the Financial Overview dashboard.
 *
 * <p>Three kinds of figure live here, and they are not interchangeable:
 * <ul>
 *   <li><b>Flows</b> ({@code invoiced}, {@code collected}) sum the documents
 *       dated inside the selected period.</li>
 *   <li><b>Balances</b> ({@code outstanding}, {@code overdue}, {@code aging})
 *       are a snapshot at the END of the selected period, rebuilt from
 *       invoices less the payments and adjustments applied by that date.</li>
 *   <li><b>Queues</b> ({@code needsAttention}, {@code pendingApproval}) are
 *       live as of today, whatever period is selected, because they are work
 *       waiting to be done.</li>
 * </ul>
 *
 * <p>Every amount is in {@link #currency}. A document billed in another
 * currency is converted into it at the rate approved for that document's own
 * date, so a past period does not change value as rates move. A document whose
 * date has no approved rate is left out rather than valued at 1:1, and
 * {@link #notes} names the currency and date that is missing one.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ArFinanceOverviewDto {

    private LocalDate from;
    private LocalDate to;
    private LocalDate compareFrom;
    private LocalDate compareTo;
    /** Reference date for the live queues. */
    private LocalDate asOf;
    private LocalDateTime generatedAt;
    /** The currency every amount here is reported in. */
    private String currency;

    // ------------------------------------------------------------- flows
    private FinanceMetricDto invoiced;
    private FinanceMetricDto collected;

    // ---------------------------------------------------------- balances
    private FinanceMetricDto outstanding;
    private FinanceMetricDto overdue;
    /** Outstanding on the day before the period began, which opens the movement bridge. */
    private BigDecimal openingOutstanding;
    private List<FinanceAgingBucketDto> aging;

    /**
     * Collected as a share of what was collectible: opening balance plus new
     * invoices, less what is still within terms at the end. Capped at 100.
     */
    private BigDecimal collectionRate;
    /** Mean days from invoice to final payment across invoices settled in the last year. */
    private Integer avgDaysToPay;

    // ----------------------------------------------------------- queues
    private FinanceMetricDto pendingApproval;
    private List<FinanceAttentionItemDto> needsAttention;

    // ------------------------------------------------------ breakdowns
    private List<FinanceTrendPointDto> trend;
    private List<FinanceCustomerRollupDto> customers;

    /** Plain-language caveats about what these figures do and do not include. */
    private List<String> notes;
}
