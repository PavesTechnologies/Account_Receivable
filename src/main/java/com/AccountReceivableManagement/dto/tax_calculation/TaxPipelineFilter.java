package com.AccountReceivableManagement.dto.tax_calculation;

import lombok.Builder;
import lombok.Value;

/**
 * What the Tax Calculation workspace is currently asking for: the toolbar's
 * filters, the stage tab and the column the table is sorted by.
 *
 * <p>Every field is optional. A null (or, for {@link #stage}, "ALL") field
 * narrows nothing, so an empty filter means the whole pipeline.</p>
 */
@Value
@Builder
public class TaxPipelineFilter {

    /** Pipeline stage tab: UPCOMING, TAXABLE, TAX_CALCULATED, INVOICED, or null for all. */
    String stage;

    /** Free text matched against client, project, snapshot number and period number. */
    String search;

    /** Exact client name, as the workspace's Client dropdown offers it. */
    String clientName;

    /** Billing type label: "Time &amp; Material", "Recurring" or "Milestone Plan". */
    String billingType;

    /** Exact tax region name, as the workspace's Region dropdown offers it. */
    String taxRegion;

    /** Billing month, {@code yyyy-MM}. */
    String month;

    /** Table column to sort by; null keeps the pipeline's own order. */
    String sortKey;

    /** True for ascending. Ignored when {@link #sortKey} is null. */
    boolean ascending;

    public boolean hasSearch() {
        return search != null && !search.isBlank();
    }
}
