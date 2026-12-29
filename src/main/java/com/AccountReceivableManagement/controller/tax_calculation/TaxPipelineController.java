package com.AccountReceivableManagement.controller.tax_calculation;

import com.AccountReceivableManagement.dto.centralizeddto.ApiResponse;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineFilter;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelinePageDto;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineSnapshotDto;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_interface.tax_calculation.TaxCalculationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The Tax Calculation workspace's listing.
 *
 * <p>Separate from {@link TaxCalculationController}, which is mapped under a
 * single snapshot ({@code /api/v1/billing-snapshots/{snapshotId}/tax-calculation})
 * and so has nowhere to hang a collection.</p>
 */
@RestController
@RequestMapping("/api/v1/tax-calculations")
@RequiredArgsConstructor
public class TaxPipelineController {

    private final TaxCalculationService taxCalculationService;

    /**
     * Every Time &amp; Material billing snapshot in the tax pipeline, each with
     * its tax calculation and its invoice already resolved.
     *
     * <p>This replaces a per-row fan-out from the browser: the workspace used to
     * fetch the snapshot, the tax calculation and the invoice separately for each
     * configuration on screen, so the page could not render until roughly four
     * requests per row had completed - and the invoice lookup costs two of them
     * whenever no invoice exists yet, which is the normal case for a row waiting
     * to be taxed.</p>
     *
     * <p>{@code snapshotId} narrows the answer to one row, for the detail view,
     * which needs the same joined-up record. A snapshot that is not in the tax
     * pipeline - still being acquired, or cancelled - returns an empty list
     * rather than an error: it is a listing, not a lookup.</p>
     */
    @AnyFinanceRole
    @GetMapping("/snapshot-pipeline")
    public ResponseEntity<ApiResponse<List<TaxPipelineSnapshotDto>>> getSnapshotTaxPipeline(
            @RequestParam(name = "snapshotId", required = false) java.util.UUID snapshotId) {

        return ResponseEntity.ok(
                ApiResponse.<List<TaxPipelineSnapshotDto>>builder()
                        .success(true)
                        .message("Tax calculation pipeline retrieved successfully.")
                        .data(taxCalculationService.getSnapshotTaxPipeline(snapshotId))
                        .build());
    }

    /** Largest page the workspace may ask for, so one request cannot pull the lot. */
    private static final int MAX_PAGE_SIZE = 100;

    /**
     * One page of the Tax Calculation workspace: billing occurrences and Time
     * &amp; Material snapshots in one list, with the stage counts, dropdown
     * values and pipeline summary the page renders around the table.
     *
     * <p>This replaces downloading the pipeline and doing the work in the
     * browser. Every occurrence of every active configuration used to be sent -
     * a weekly recurring configuration alone contributes dozens of rows, each
     * carrying its tax components - and the page then filtered, counted, sorted
     * and paged that list itself, so the first paint waited on the whole thing.
     * Here the filters, the stage tab, the sort column and the page are all
     * applied before the answer is written.</p>
     *
     * <p>An unknown {@code stage}, {@code sort} or {@code month} is not an
     * error: it simply narrows nothing, because these come from a page's own
     * controls and a stale one should not break the workspace.</p>
     */
    @AnyFinanceRole
    @GetMapping("/pipeline")
    public ResponseEntity<ApiResponse<TaxPipelinePageDto>> getTaxPipeline(
            @RequestParam(name = "stage", required = false) String stage,
            @RequestParam(name = "search", required = false) String search,
            @RequestParam(name = "client", required = false) String client,
            @RequestParam(name = "billingType", required = false) String billingType,
            @RequestParam(name = "taxRegion", required = false) String taxRegion,
            @RequestParam(name = "month", required = false) String month,
            @RequestParam(name = "sort", required = false) String sort,
            @RequestParam(name = "direction", required = false, defaultValue = "asc") String direction,
            @RequestParam(name = "page", required = false, defaultValue = "0") int page,
            @RequestParam(name = "size", required = false, defaultValue = "10") int size) {

        TaxPipelineFilter filter = TaxPipelineFilter.builder()
                .stage(normalize(stage))
                .search(normalize(search))
                .clientName(normalize(client))
                .billingType(normalize(billingType))
                .taxRegion(normalize(taxRegion))
                .month(normalize(month))
                .sortKey(normalize(sort))
                .ascending(!"desc".equalsIgnoreCase(direction))
                .build();

        TaxPipelinePageDto body = taxCalculationService.getTaxPipeline(
                filter,
                Math.max(page, 0),
                Math.min(Math.max(size, 1), MAX_PAGE_SIZE));

        return ResponseEntity.ok(
                ApiResponse.<TaxPipelinePageDto>builder()
                        .success(true)
                        .message("Tax calculation pipeline retrieved successfully.")
                        .data(body)
                        .build());
    }

    /**
     * A filter the page is not applying: absent, blank, or the "ALL" its
     * dropdowns use for "no choice made".
     */
    private static String normalize(String value) {
        if (value == null || value.isBlank() || "ALL".equalsIgnoreCase(value.trim())) {
            return null;
        }
        return value.trim();
    }
}
