package com.AccountReceivableManagement.dto.tax_calculation;

import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxCalculationStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One Time &amp; Material row of the Tax Calculation workspace: a billing
 * snapshot together with its tax calculation and its invoice, if either exists.
 *
 * <p>The console used to assemble this in the browser - for every active
 * configuration it fetched the snapshot, then that snapshot's tax calculation,
 * then its invoice, so a workspace of N configurations cost roughly 4N requests
 * (the invoice lookup falls back to a second call on 404) before a single row
 * could be drawn. All three now come from one query, joined in SQL.</p>
 *
 * <p>Fields are named as the console's row model names them, so the frontend
 * maps a row without a second shape to maintain.</p>
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class TaxPipelineSnapshotDto {

    // --- the snapshot ------------------------------------------------------
    private UUID snapshotId;
    private String snapshotNumber;
    private UUID billingConfigurationId;
    private Long projectId;
    private String projectName;
    private String projectCode;
    private UUID clientId;
    private String clientName;
    private LocalDate billingPeriodStart;
    private LocalDate billingPeriodEnd;
    private String currencyCode;

    /** Master name of the snapshot's tax region, falling back to its stored code. */
    private String taxRegionName;

    private BigDecimal subtotal;
    private BigDecimal totalAmount;
    private BillingSnapshotStatus snapshotStatus;

    // --- its tax calculation, null when tax has not been calculated --------
    private UUID taxCalculationId;
    private TaxCalculationStatus taxCalculationStatus;
    private BigDecimal taxableAmount;
    private BigDecimal totalTaxAmount;
    private BigDecimal grandTotal;
    private LocalDateTime taxCalculatedAt;

    // --- its invoice, null until one is generated --------------------------
    private UUID invoiceId;
    private String invoiceNumber;
}
