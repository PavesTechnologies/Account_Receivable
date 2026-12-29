package com.AccountReceivableManagement.dto.dashboard;

import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Cash-collection metrics of the dashboard period, from the receivables reporting calculation
 * (GET /api/v1/receivables/collections/performance), never recomputed here.
 * <ul>
 *   <li>{@code tracked}: true when the figures could be computed; false with a {@code reason} otherwise.</li>
 *   <li>{@code collected}: cash collected per currency (posted payments dated in the period).</li>
 *   <li>{@code collectionRate} (percent) and {@code dsoDays} (period-end): set only when the period has exactly one
 *       currency - ratios are never combined across currencies; {@code byCurrency} always carries them per
 *       currency.</li>
 * </ul>
 * {@code periodStart}, {@code periodEnd} and {@code byCurrency} were added in Phase 7 (additive).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CollectionsDto {

    private boolean tracked;
    private String reason;
    private List<CurrencyAmountDto> collected;
    private BigDecimal collectionRate;
    private BigDecimal dsoDays;
    private LocalDate periodStart;
    private LocalDate periodEnd;
    private List<ReceivableReportingDtos.CurrencyCollectionPerformance> byCurrency;
}
