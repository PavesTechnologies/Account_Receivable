package com.AccountReceivableManagement.dto.tax_calculation;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * One answer for the whole Tax Calculation workspace: the page of rows the table
 * renders, the counts its stage tabs show, the values the dropdowns offer, and
 * the pipeline-wide summary above it.
 *
 * <p>It is one response rather than four because the workspace cannot render
 * until it has all four, and they are all read from the same rows.</p>
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class TaxPipelinePageDto {

    /** The requested page of rows, already filtered, sorted and cut to size. */
    private PagedResponse<TaxPipelineRowDto> page;

    /**
     * Row count per stage over the rows the toolbar's filters allow, before the
     * stage tab is applied - so each tab says how many rows clicking it shows.
     */
    private Map<String, Long> filteredStageCounts;

    /** Rows the toolbar's filters allow, before the stage tab narrows them. */
    private long filteredTotal;

    /** The pipeline as a whole, unaffected by the toolbar and the stage tab. */
    private TaxPipelineSummaryDto summary;

    /** What the toolbar's dropdowns offer, taken from the whole pipeline. */
    private Options options;

    /**
     * Dropdown values. Clients, billing types and regions are the distinct
     * values present in the pipeline; months are the billing months present,
     * newest first.
     */
    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class Options {
        private List<String> clients;
        private List<String> billingTypes;
        private List<String> taxRegions;
        /** {@code yyyy-MM}, newest first. */
        private List<String> months;
    }
}
