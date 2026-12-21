package com.AccountReceivableManagement.service_interface.tax_calculation;

import com.AccountReceivableManagement.dto.tax_calculation.TaxCalculationResponseDto;

import java.util.UUID;

public interface TaxCalculationService {

    /**
     * Calculates tax for the given, already-acquired billing snapshot and
     * persists the result. The snapshot must be in {@code READY_TO_TAX}
     * status; on success the snapshot transitions to {@code TAX_COMPLETED}.
     */
    TaxCalculationResponseDto calculateTax(UUID billingSnapshotId);

    /**
     * Calculates tax for the given billing schedule (Fixed Price or Recurring)
     * and persists the result. The schedule must be in {@code TAX_PENDING}
     * status; on success the schedule transitions to {@code TAX_CALCULATED}.
     */
    TaxCalculationResponseDto calculateTaxForSchedule(UUID billingScheduleId);

    /**
     * Idempotent {@link #calculateTax(UUID)}: returns the snapshot's existing
     * CALCULATED tax calculation instead of failing as a duplicate, otherwise
     * calculates it. Never creates a second tax record for one snapshot.
     */
    TaxCalculationResponseDto findOrCalculateTax(UUID billingSnapshotId);

    /**
     * Idempotent {@link #calculateTaxForSchedule(UUID)}: returns the
     * occurrence's existing CALCULATED tax calculation instead of failing as
     * a duplicate, otherwise calculates it.
     */
    TaxCalculationResponseDto findOrCalculateTaxForSchedule(UUID billingScheduleId);

    TaxCalculationResponseDto getTaxCalculationBySnapshotId(UUID billingSnapshotId);

    TaxCalculationResponseDto getTaxCalculationByScheduleId(UUID billingScheduleId);

    /**
     * The Tax Calculation workspace's Time &amp; Material rows: every billing
     * snapshot that has reached the tax stage, each with its tax calculation and
     * its invoice already resolved. Read-only, and answered by one query.
     *
     * @param billingSnapshotId null for the whole pipeline, or one snapshot's id
     *                          for just that row - what the detail view needs.
     */
    java.util.List<com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineSnapshotDto>
    getSnapshotTaxPipeline(UUID billingSnapshotId);

    /**
     * One page of the Tax Calculation workspace's pipeline - billing occurrences
     * and Time &amp; Material snapshots together - with the counts, dropdown
     * values and pipeline-wide summary the workspace renders around it.
     *
     * <p>Filtering, stage grouping, ordering and paging all happen here, so the
     * workspace receives one page of rows instead of the whole pipeline.</p>
     *
     * @param filter what the workspace is asking for; no field is required
     * @param page   zero-based page index
     * @param size   rows per page
     */
    com.AccountReceivableManagement.dto.tax_calculation.TaxPipelinePageDto getTaxPipeline(
            com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineFilter filter, int page, int size);
}
