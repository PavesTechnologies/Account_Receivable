package com.AccountReceivableManagement.dto.tax_calculation;

import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingScheduleType;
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
 * One row of the Tax Calculation workspace's pipeline, whatever billing type it
 * came from: a Milestone Plan / Recurring billing occurrence, or a Time &amp;
 * Material billing snapshot.
 *
 * <p>Both sources are read into this one shape so the workspace can order, count
 * and page them together. Fields that only one source has (a snapshot number, a
 * period number) stay null on the other.</p>
 *
 * <p>{@link #stage} and {@link #billingType} are not stored anywhere: they are
 * derived from the status columns once the row is read, by
 * {@link #normalize()}. Deriving them on the server is what lets a stage tab or
 * a billing-type filter be answered without sending the whole pipeline to the
 * browser.</p>
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class TaxPipelineRowDto {

    /** Which table the row came from: {@code OCCURRENCE} or {@code SNAPSHOT}. */
    public static final String SOURCE_OCCURRENCE = "OCCURRENCE";
    public static final String SOURCE_SNAPSHOT = "SNAPSHOT";

    /* ----- pipeline stages, the same four the workspace groups by ----- */
    public static final String STAGE_UPCOMING = "UPCOMING";
    public static final String STAGE_TAXABLE = "TAXABLE";
    public static final String STAGE_TAX_CALCULATED = "TAX_CALCULATED";
    public static final String STAGE_INVOICED = "INVOICED";

    /* ----- billing type labels, as the workspace shows them ----- */
    public static final String TYPE_TIME_AND_MATERIAL = "Time & Material";
    public static final String TYPE_RECURRING = "Recurring";
    public static final String TYPE_MILESTONE_PLAN = "Milestone Plan";
    public static final String TYPE_OCCURRENCE = "Billing Occurrence";

    private String source;

    /** Stable row identity across the two sources, e.g. {@code occurrence-<uuid>}. */
    private String key;

    /* ----- occurrence identity ----- */
    private UUID billingScheduleId;
    private UUID recurringConfigurationId;
    private Integer periodNumber;

    /* ----- snapshot identity ----- */
    private UUID snapshotId;
    private String snapshotNumber;

    /* ----- shared context ----- */
    private UUID billingConfigurationId;
    private Long projectId;
    private String projectName;
    private String projectCode;
    private UUID clientId;
    private String clientName;
    private String currencyCode;
    private String taxRegionName;
    private String taxRegionCode;

    /* ----- period ----- */
    private LocalDate periodStartDate;
    private LocalDate periodEndDate;

    /**
     * The date the record is billed on. An occurrence carries its own; a
     * snapshot has none, so its period end - the date it was billed up to -
     * stands in, which is the rule the workspace has always applied.
     */
    private LocalDate billingDate;

    /* ----- money ----- */
    private BigDecimal amount;
    private BigDecimal totalTaxAmount;
    private BigDecimal grandTotal;

    /* ----- raw statuses, kept so the row can say what it actually is ----- */
    private String periodStatus;
    private String taxStatus;
    private String snapshotStatus;
    private String taxCalculationStatus;
    private UUID taxCalculationId;
    private LocalDateTime taxCalculatedAt;

    private Boolean invoiced;
    private UUID invoiceId;
    private String invoiceNumber;

    /* ----- derived ----- */
    private String stage;
    private String billingType;

    /** Lower-cased text the workspace's search box matches against. */
    private String searchText;

    /** A billing occurrence (Milestone Plan or Recurring) and its tax/invoice state. */
    public TaxPipelineRowDto(
            UUID billingScheduleId,
            UUID billingConfigurationId,
            UUID recurringConfigurationId,
            Integer periodNumber,
            LocalDate periodStartDate,
            LocalDate periodEndDate,
            LocalDate billingDate,
            BigDecimal amount,
            BillingScheduleType scheduleType,
            BillingPeriodStatus periodStatus,
            BillingPeriodStatus taxStatus,
            Boolean invoiced,
            Long projectId,
            String projectName,
            String projectCode,
            UUID clientId,
            String clientName,
            String currencyCode,
            String taxRegionName,
            String taxRegionCode,
            UUID taxCalculationId,
            TaxCalculationStatus taxCalculationStatus,
            BigDecimal totalTaxAmount,
            BigDecimal grandTotal,
            LocalDateTime taxCalculatedAt,
            UUID invoiceId,
            String invoiceNumber) {

        this.source = SOURCE_OCCURRENCE;
        this.billingScheduleId = billingScheduleId;
        this.billingConfigurationId = billingConfigurationId;
        this.recurringConfigurationId = recurringConfigurationId;
        this.periodNumber = periodNumber;
        this.periodStartDate = periodStartDate;
        this.periodEndDate = periodEndDate;
        this.billingDate = billingDate;
        this.amount = amount;
        this.periodStatus = name(periodStatus);
        this.taxStatus = name(taxStatus);
        this.invoiced = invoiced;
        this.projectId = projectId;
        this.projectName = projectName;
        this.projectCode = projectCode;
        this.clientId = clientId;
        this.clientName = clientName;
        this.currencyCode = currencyCode;
        this.taxRegionName = taxRegionName;
        this.taxRegionCode = taxRegionCode;
        this.taxCalculationId = taxCalculationId;
        this.taxCalculationStatus = name(taxCalculationStatus);
        this.totalTaxAmount = totalTaxAmount;
        this.grandTotal = grandTotal;
        this.taxCalculatedAt = taxCalculatedAt;
        this.invoiceId = invoiceId;
        this.invoiceNumber = invoiceNumber;
        this.billingType = occurrenceBillingType(recurringConfigurationId, scheduleType, billingConfigurationId);
    }

    /** A Time &amp; Material billing snapshot and its tax/invoice state. */
    public TaxPipelineRowDto(
            UUID snapshotId,
            String snapshotNumber,
            UUID billingConfigurationId,
            Long projectId,
            String projectName,
            String projectCode,
            UUID clientId,
            String clientName,
            LocalDate periodStartDate,
            LocalDate periodEndDate,
            String currencyCode,
            String taxRegionName,
            String taxRegionCode,
            BigDecimal subtotal,
            BigDecimal totalAmount,
            BillingSnapshotStatus snapshotStatus,
            UUID taxCalculationId,
            TaxCalculationStatus taxCalculationStatus,
            BigDecimal taxableAmount,
            BigDecimal totalTaxAmount,
            BigDecimal grandTotal,
            LocalDateTime taxCalculatedAt,
            UUID invoiceId,
            String invoiceNumber) {

        this.source = SOURCE_SNAPSHOT;
        this.snapshotId = snapshotId;
        this.snapshotNumber = snapshotNumber;
        this.billingConfigurationId = billingConfigurationId;
        this.projectId = projectId;
        this.projectName = projectName;
        this.projectCode = projectCode;
        this.clientId = clientId;
        this.clientName = clientName;
        this.periodStartDate = periodStartDate;
        this.periodEndDate = periodEndDate;
        this.billingDate = periodEndDate;
        this.currencyCode = currencyCode;
        this.taxRegionName = taxRegionName;
        this.taxRegionCode = taxRegionCode;
        // Before tax is calculated the snapshot's own total is what will be taxed.
        this.amount = taxableAmount != null ? taxableAmount : totalAmount;
        this.snapshotStatus = name(snapshotStatus);
        this.taxCalculationId = taxCalculationId;
        this.taxCalculationStatus = name(taxCalculationStatus);
        this.totalTaxAmount = totalTaxAmount;
        this.grandTotal = grandTotal;
        this.taxCalculatedAt = taxCalculatedAt;
        this.invoiceId = invoiceId;
        this.invoiceNumber = invoiceNumber;
        this.billingType = TYPE_TIME_AND_MATERIAL;
        // Kept so a caller that wants the un-taxed figure still has it.
        if (this.amount == null) {
            this.amount = subtotal;
        }
    }

    /**
     * Fills in the fields that are derived rather than stored - the row key, the
     * pipeline stage and the text the search box matches. Call once per row,
     * after the query has built it.
     */
    public TaxPipelineRowDto normalize() {
        this.key = SOURCE_SNAPSHOT.equals(source)
                ? "snapshot-" + snapshotId
                : "occurrence-" + billingScheduleId;
        this.stage = deriveStage();
        this.searchText = buildSearchText();
        return this;
    }

    /**
     * The one pipeline stage of this row, by the same rules the workspace has
     * always used:
     *
     * <ol>
     *   <li>{@code INVOICED} only when an invoice was actually generated - the
     *       occurrence's own flag, or an invoice row. A status that merely reads
     *       "INVOICED" is deliberately not proof.</li>
     *   <li>{@code TAX_CALCULATED} when any status says tax has been worked out.
     *       {@code IN_TAX} sits here too; the row's label still says it is in
     *       progress, so it is never presented as finished.</li>
     *   <li>{@code TAXABLE} when the record is eligible and waiting for tax.</li>
     *   <li>{@code UPCOMING} otherwise - scheduled, not yet billable.</li>
     * </ol>
     */
    private String deriveStage() {
        if (Boolean.TRUE.equals(invoiced) || invoiceId != null) {
            return STAGE_INVOICED;
        }
        if (anyStatusIn("TAX_CALCULATED", "CALCULATED", "TAX_COMPLETED", "IN_TAX")) {
            return STAGE_TAX_CALCULATED;
        }
        if (anyStatusIn("TAX_PENDING", "READY_FOR_TAX", "READY_TO_TAX", "READY")) {
            return STAGE_TAXABLE;
        }
        return STAGE_UPCOMING;
    }

    private boolean anyStatusIn(String... wanted) {
        for (String status : new String[] {periodStatus, taxStatus, taxCalculationStatus, snapshotStatus}) {
            if (status == null) {
                continue;
            }
            for (String candidate : wanted) {
                if (candidate.equals(status)) {
                    return true;
                }
            }
        }
        return false;
    }

    private String buildSearchText() {
        StringBuilder text = new StringBuilder();
        append(text, clientName);
        append(text, projectName);
        if (SOURCE_SNAPSHOT.equals(source)) {
            append(text, projectCode);
            append(text, snapshotNumber);
        } else if (periodNumber != null) {
            append(text, "Period " + periodNumber);
        }
        return text.toString().toLowerCase();
    }

    private static void append(StringBuilder text, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (text.length() > 0) {
            text.append(' ');
        }
        text.append(value);
    }

    /**
     * The billing type label of an occurrence. A recurring occurrence carries a
     * subscription configuration; everything else that belongs to a billing
     * configuration is, in the current billing setup, a Milestone Plan.
     */
    private static String occurrenceBillingType(
            UUID recurringConfigurationId, BillingScheduleType scheduleType, UUID billingConfigurationId) {

        if (recurringConfigurationId != null) {
            return TYPE_RECURRING;
        }
        if (scheduleType != null || billingConfigurationId != null) {
            return TYPE_MILESTONE_PLAN;
        }
        return TYPE_OCCURRENCE;
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
