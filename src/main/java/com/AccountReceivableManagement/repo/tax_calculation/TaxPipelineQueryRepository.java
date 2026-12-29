package com.AccountReceivableManagement.repo.tax_calculation;

import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineRowDto;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Reads the Tax Calculation workspace's pipeline - billing occurrences and Time
 * &amp; Material billing snapshots - as one list of flat rows.
 *
 * <p>Each source is one query. Neither loads entities: both project straight
 * into {@link TaxPipelineRowDto}, so a row costs the columns the workspace
 * shows and nothing else. That is the point of this class. The listing used to
 * build a full billing-configuration response per occurrence, and the browser
 * then fetched a snapshot, a tax calculation and an invoice per configuration;
 * here the configuration, project, client, currency, tax region, tax
 * calculation and invoice of every row arrive in the same two queries.</p>
 *
 * <p>Ordering, stage grouping and paging are not done here - see
 * {@code TaxCalculationServiceImpl}. They need the two sources merged, which
 * JPQL cannot express.</p>
 */
@Repository
public class TaxPipelineQueryRepository {

    /**
     * Occurrence lifecycle states that belong in the tax workspace. An
     * occurrence that has been invoiced still appears while its period status
     * is one of these; the row's own invoice state decides its stage.
     */
    private static final Set<BillingPeriodStatus> PIPELINE_PERIOD_STATUSES = EnumSet.of(
            BillingPeriodStatus.SCHEDULED,
            BillingPeriodStatus.TAX_PENDING,
            BillingPeriodStatus.TAX_CALCULATED,
            BillingPeriodStatus.INVOICED);

    /** Snapshot states that have reached the tax stage. NOT_ACQUIRED stays out. */
    private static final Set<BillingSnapshotStatus> PIPELINE_SNAPSHOT_STATUSES = EnumSet.of(
            BillingSnapshotStatus.READY_FOR_TAX,
            BillingSnapshotStatus.IN_TAX,
            BillingSnapshotStatus.TAX_COMPLETED,
            BillingSnapshotStatus.INVOICED);

    /**
     * Milestone Plan and Recurring occurrences.
     *
     * <p>The configuration is an inner join - the column is NOT NULL, so it can
     * never drop a row - and everything hanging off it is a left join, because a
     * project, client, currency or tax region that has since been removed must
     * not make the occurrence disappear from finance's queue. The tax
     * calculation and the invoice are left-joined on the occurrence's own id,
     * which is unique in both tables, so neither can multiply the row.</p>
     */
    private static final String OCCURRENCE_QUERY =
            "SELECT new com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineRowDto("
                    + "s.billingScheduleId, c.billingConfigurationId, r.recurringConfigurationId, "
                    + "s.periodNumber, s.periodStartDate, s.periodEndDate, s.billingDate, "
                    + "s.billingAmount, s.scheduleType, s.periodStatus, s.taxStatus, s.isInvoiced, "
                    + "p.pmsProjectId, p.projectName, p.projectCode, "
                    + "cl.clientId, cl.clientName, "
                    + "cur.currencyCode, tr.taxRegionName, tr.taxRegionCode, "
                    + "tc.taxCalculationId, tc.status, tc.totalTaxAmount, tc.grandTotal, tc.calculatedAt, "
                    + "i.invoiceId, i.invoiceNumber) "
                    + "FROM BillingSchedule s "
                    + "JOIN s.billingConfiguration c "
                    + "LEFT JOIN s.recurringConfiguration r "
                    + "LEFT JOIN c.project p "
                    + "LEFT JOIN c.client cl "
                    + "LEFT JOIN c.currency cur "
                    + "LEFT JOIN c.taxRegion tr "
                    + "LEFT JOIN com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation tc "
                    + "ON tc.billingScheduleId = s.billingScheduleId "
                    + "LEFT JOIN com.AccountReceivableManagement.entity.invoice_generation.Invoice i "
                    + "ON i.billingScheduleId = s.billingScheduleId "
                    + "WHERE s.isActive = true AND s.periodStatus IN :periodStatuses";

    /**
     * Time &amp; Material billing snapshots.
     *
     * <p>A snapshot stores its project, client and tax region as plain ids, by
     * design, so that reading one never drags the master records in; those are
     * joined here on the id columns instead of through a mapped association.
     * Each is to-one and left-joined, for the same reason as above.</p>
     */
    private static final String SNAPSHOT_QUERY =
            "SELECT new com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineRowDto("
                    + "s.id, s.snapshotNumber, s.billingConfigurationId, "
                    + "s.projectId, p.projectName, p.projectCode, "
                    + "s.clientId, c.clientName, "
                    + "s.billingPeriodStart, s.billingPeriodEnd, s.currencyCode, "
                    + "COALESCE(tr.taxRegionName, s.taxRegionCode), s.taxRegionCode, "
                    + "s.subtotal, s.totalAmount, s.status, "
                    + "tc.taxCalculationId, tc.status, tc.taxableAmount, tc.totalTaxAmount, "
                    + "tc.grandTotal, tc.calculatedAt, "
                    + "i.invoiceId, i.invoiceNumber) "
                    + "FROM BillingSnapshot s "
                    + "LEFT JOIN com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference p "
                    + "ON p.pmsProjectId = s.projectId "
                    + "LEFT JOIN com.AccountReceivableManagement.entity.client_entity.Client c "
                    + "ON c.clientId = s.clientId "
                    + "LEFT JOIN com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster tr "
                    + "ON tr.taxRegionId = s.taxRegionId "
                    + "LEFT JOIN com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation tc "
                    + "ON tc.billingSnapshotId = s.id "
                    + "LEFT JOIN com.AccountReceivableManagement.entity.invoice_generation.Invoice i "
                    + "ON i.billingSnapshotId = s.id "
                    + "WHERE s.status IN :statuses";

    @PersistenceContext
    private EntityManager entityManager;

    /**
     * Every row in the tax pipeline, from both sources, each with its stage,
     * billing type and search text already worked out.
     *
     * <p>The rows come back unordered: the caller merges and orders them.</p>
     */
    public List<TaxPipelineRowDto> findPipelineRows() {
        List<TaxPipelineRowDto> rows = new ArrayList<>();
        rows.addAll(entityManager
                .createQuery(OCCURRENCE_QUERY, TaxPipelineRowDto.class)
                .setParameter("periodStatuses", PIPELINE_PERIOD_STATUSES)
                .getResultList());
        rows.addAll(entityManager
                .createQuery(SNAPSHOT_QUERY, TaxPipelineRowDto.class)
                .setParameter("statuses", PIPELINE_SNAPSHOT_STATUSES)
                .getResultList());

        rows.forEach(TaxPipelineRowDto::normalize);
        return rows;
    }
}
