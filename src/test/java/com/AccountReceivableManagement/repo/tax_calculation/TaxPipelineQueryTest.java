package com.AccountReceivableManagement.repo.tax_calculation;

import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineSnapshotDto;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxCalculationStatus;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Tax Calculation workspace's one-query listing against a real (in-memory
 * H2, MySQL mode) database.
 *
 * <p>The query joins across four aggregates on plain id columns rather than
 * mapped associations, so only a database can say whether it is valid at all.
 * What it has to get right: a snapshot with no tax calculation and no invoice
 * still appears, one with either carries its values, and snapshots that are not
 * in the tax pipeline stay out.</p>
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:tax_pipeline_query;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class TaxPipelineQueryTest {

    private static final EnumSet<BillingSnapshotStatus> PIPELINE_STATUSES = EnumSet.of(
            BillingSnapshotStatus.READY_FOR_TAX,
            BillingSnapshotStatus.IN_TAX,
            BillingSnapshotStatus.TAX_COMPLETED,
            BillingSnapshotStatus.INVOICED);

    @Autowired private BillingSnapshotRepository repository;
    @Autowired private TestEntityManager em;

    private Client client;
    private TaxRegionMaster indiaStandard;
    private long nextProjectId = 1L;
    private int nextSnapshotNumber = 1;

    @BeforeEach
    void setUp() {
        client = em.persist(Client.builder()
                .clientId(UUID.randomUUID()).clientName("Acme Corp").build());
        indiaStandard = em.persist(TaxRegionMaster.builder()
                .taxRegionCode("IN").taxRegionName("India (Standard)")
                .currencyCode("INR").isActive(true).build());
    }

    /** A snapshot of a freshly created project, in the given status. */
    private BillingSnapshot snapshot(String projectName, BillingSnapshotStatus status) {
        return snapshot(projectName, status, indiaStandard.getTaxRegionId(), "IN");
    }

    private BillingSnapshot snapshot(String projectName, BillingSnapshotStatus status,
                                     UUID taxRegionId, String taxRegionCode) {
        long projectId = nextProjectId++;
        em.persist(ProjectMasterReference.builder()
                .pmsProjectId(projectId)
                .projectName(projectName)
                .projectCode(projectName.replace(" ", "-").toUpperCase())
                .build());

        BillingSnapshot snapshot = em.persist(BillingSnapshot.builder()
                .snapshotNumber("BS-" + String.format("%06d", nextSnapshotNumber++))
                .billingConfigurationId(UUID.randomUUID())
                .clientId(client.getClientId())
                .projectId(projectId)
                .billingTypeId(UUID.randomUUID())
                .billingType("Timesheet Based")
                .currencyId(UUID.randomUUID())
                .currencyCode("USD")
                .taxRegionId(taxRegionId)
                .taxRegionCode(taxRegionCode)
                .billingPeriodStart(LocalDate.of(2026, 6, 1))
                .billingPeriodEnd(LocalDate.of(2026, 6, 30))
                .status(status)
                .subtotal(new BigDecimal("5000.00"))
                .totalAmount(new BigDecimal("5500.00"))
                .build());
        em.flush();
        return snapshot;
    }

    private TaxCalculation taxCalculation(BillingSnapshot snapshot) {
        TaxCalculation calculation = em.persist(TaxCalculation.builder()
                .billingSnapshotId(snapshot.getId())
                .taxRegionId(indiaStandard.getTaxRegionId())
                .taxConfigurationId(UUID.randomUUID())
                .currencyCode("USD")
                .taxableAmount(new BigDecimal("5500.00"))
                .totalTaxAmount(new BigDecimal("990.00"))
                .grandTotal(new BigDecimal("6490.00"))
                .status(TaxCalculationStatus.CALCULATED)
                .calculatedAt(LocalDateTime.of(2026, 7, 1, 10, 0))
                .createdAt(LocalDateTime.of(2026, 7, 1, 10, 0))
                .build());
        em.flush();
        return calculation;
    }

    private Invoice invoice(BillingSnapshot snapshot, String invoiceNumber, UUID taxCalculationId) {
        Invoice invoice = em.persist(Invoice.builder()
                .invoiceNumber(invoiceNumber)
                .billingSnapshotId(snapshot.getId())
                .taxCalculationId(taxCalculationId)
                .clientId(snapshot.getClientId())
                .projectId(snapshot.getProjectId())
                .billingPeriodStart(snapshot.getBillingPeriodStart())
                .billingPeriodEnd(snapshot.getBillingPeriodEnd())
                .currencyCode("USD")
                .subtotal(new BigDecimal("5500.00"))
                .totalTaxAmount(new BigDecimal("990.00"))
                .grandTotal(new BigDecimal("6490.00"))
                .invoiceDate(LocalDate.of(2026, 7, 2))
                .generatedAt(LocalDateTime.of(2026, 7, 2, 9, 0))
                .status(InvoiceStatus.GENERATED)
                .createdAt(LocalDateTime.of(2026, 7, 2, 9, 0))
                .build());
        em.flush();
        return invoice;
    }

    private List<TaxPipelineSnapshotDto> pipeline() {
        return repository.findTaxPipeline(PIPELINE_STATUSES, null);
    }

    @Test
    void aSnapshotAwaitingTaxIsListedWithItsProjectClientAndRegion_andNoTaxOrInvoiceValues() {
        snapshot("Atlas Migration", BillingSnapshotStatus.READY_FOR_TAX);

        List<TaxPipelineSnapshotDto> rows = pipeline();

        assertThat(rows).hasSize(1);
        TaxPipelineSnapshotDto row = rows.get(0);
        assertThat(row.getSnapshotId()).isNotNull();
        assertThat(row.getSnapshotNumber()).isEqualTo("BS-000001");
        assertThat(row.getProjectName()).isEqualTo("Atlas Migration");
        assertThat(row.getProjectCode()).isEqualTo("ATLAS-MIGRATION");
        assertThat(row.getClientName()).isEqualTo("Acme Corp");
        assertThat(row.getTaxRegionName()).isEqualTo("India (Standard)");
        assertThat(row.getCurrencyCode()).isEqualTo("USD");
        assertThat(row.getTotalAmount()).isEqualByComparingTo("5500.00");
        assertThat(row.getSnapshotStatus()).isEqualTo(BillingSnapshotStatus.READY_FOR_TAX);
        // The LEFT joins must not drop the row, and must leave these empty.
        assertThat(row.getTaxCalculationId()).isNull();
        assertThat(row.getTotalTaxAmount()).isNull();
        assertThat(row.getInvoiceId()).isNull();
        assertThat(row.getInvoiceNumber()).isNull();
    }

    @Test
    void aTaxedSnapshotCarriesItsTaxCalculationInTheSameRow() {
        BillingSnapshot taxed = snapshot("Borealis", BillingSnapshotStatus.TAX_COMPLETED);
        taxCalculation(taxed);

        TaxPipelineSnapshotDto row = pipeline().get(0);

        assertThat(row.getTaxCalculationId()).isNotNull();
        assertThat(row.getTaxCalculationStatus()).isEqualTo(TaxCalculationStatus.CALCULATED);
        assertThat(row.getTaxableAmount()).isEqualByComparingTo("5500.00");
        assertThat(row.getTotalTaxAmount()).isEqualByComparingTo("990.00");
        assertThat(row.getGrandTotal()).isEqualByComparingTo("6490.00");
        assertThat(row.getTaxCalculatedAt()).isEqualTo(LocalDateTime.of(2026, 7, 1, 10, 0));
        assertThat(row.getInvoiceId()).isNull();
    }

    @Test
    void anInvoicedSnapshotCarriesItsInvoiceInTheSameRow() {
        BillingSnapshot invoiced = snapshot("Cygnus", BillingSnapshotStatus.INVOICED);
        TaxCalculation calculation = taxCalculation(invoiced);
        invoice(invoiced, "INV-0001", calculation.getTaxCalculationId());

        TaxPipelineSnapshotDto row = pipeline().get(0);

        assertThat(row.getInvoiceId()).isNotNull();
        assertThat(row.getInvoiceNumber()).isEqualTo("INV-0001");
        assertThat(row.getTaxCalculationId()).isNotNull();
    }

    @Test
    void snapshotsOutsideTheTaxPipelineAreNotListed() {
        snapshot("Listed", BillingSnapshotStatus.READY_FOR_TAX);
        snapshot("Still Acquiring", BillingSnapshotStatus.IN_PROGRESS);
        snapshot("Cancelled", BillingSnapshotStatus.CANCELLED);

        assertThat(pipeline())
                .extracting(TaxPipelineSnapshotDto::getProjectName)
                .containsExactly("Listed");
    }

    @Test
    void everyTaxPipelineStatusIsListed() {
        snapshot("Awaiting Tax", BillingSnapshotStatus.READY_FOR_TAX);
        snapshot("Taxing", BillingSnapshotStatus.IN_TAX);
        snapshot("Taxed", BillingSnapshotStatus.TAX_COMPLETED);
        snapshot("Invoiced", BillingSnapshotStatus.INVOICED);

        assertThat(pipeline())
                .extracting(TaxPipelineSnapshotDto::getProjectName)
                .containsExactlyInAnyOrder("Awaiting Tax", "Taxing", "Taxed", "Invoiced");
    }

    @Test
    void aSnapshotWithNoTaxRegionRecordFallsBackToItsStoredRegionCode() {
        snapshot("Unmapped Region", BillingSnapshotStatus.READY_FOR_TAX, UUID.randomUUID(), "AE-DXB");

        assertThat(pipeline().get(0).getTaxRegionName()).isEqualTo("AE-DXB");
    }

    @Test
    void newestBillingPeriodComesFirst() {
        BillingSnapshot older = snapshot("Older", BillingSnapshotStatus.READY_FOR_TAX);
        older.setBillingPeriodEnd(LocalDate.of(2026, 1, 31));
        BillingSnapshot newer = snapshot("Newer", BillingSnapshotStatus.READY_FOR_TAX);
        newer.setBillingPeriodEnd(LocalDate.of(2026, 11, 30));
        em.flush();

        assertThat(pipeline())
                .extracting(TaxPipelineSnapshotDto::getProjectName)
                .containsExactly("Newer", "Older");
    }

    @Test
    void anEmptyPipelineReturnsAnEmptyListRatherThanFailing() {
        assertThat(pipeline()).isEmpty();
    }

    @Test
    void oneSnapshotIdNarrowsTheAnswerToThatRow() {
        BillingSnapshot wanted = snapshot("Wanted", BillingSnapshotStatus.READY_FOR_TAX);
        snapshot("Other", BillingSnapshotStatus.READY_FOR_TAX);

        assertThat(repository.findTaxPipeline(PIPELINE_STATUSES, wanted.getId()))
                .extracting(TaxPipelineSnapshotDto::getProjectName)
                .containsExactly("Wanted");
    }

    @Test
    void aSnapshotIdOutsideThePipelineReturnsNothingRatherThanFailing() {
        BillingSnapshot cancelled = snapshot("Cancelled", BillingSnapshotStatus.CANCELLED);

        assertThat(repository.findTaxPipeline(PIPELINE_STATUSES, cancelled.getId())).isEmpty();
        assertThat(repository.findTaxPipeline(PIPELINE_STATUSES, UUID.randomUUID())).isEmpty();
    }
}
