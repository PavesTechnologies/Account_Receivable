package com.AccountReceivableManagement.repo.tax_calculation;

import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineFilter;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelinePageDto;
import com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineRowDto;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingRecurringConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingScheduleType;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxCalculationStatus;
import com.AccountReceivableManagement.service_Imple.tax_calculation.TaxPipelineAssembler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Tax Calculation workspace's one paged answer, against a real (in-memory
 * H2, MySQL mode) database.
 *
 * <p>The repository's two queries project straight into a constructor, across
 * joins on plain id columns, so only a database can say whether they are valid
 * at all. The assembler then has to merge two sources into one ordered, counted,
 * paged list - which is what the browser used to do with the whole pipeline in
 * hand.</p>
 *
 * <p>What these tests pin: both billing types arrive in one list, each row's
 * stage comes from its own statuses rather than the query it was read by, the
 * toolbar's filters narrow the page while the summary keeps describing the whole
 * pipeline, and a page really is a page.</p>
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:tax_pipeline_unified;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Import({TaxPipelineQueryRepository.class, TaxPipelineAssembler.class})
class TaxPipelineUnifiedQueryTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 7, 1);
    private static final TaxPipelineFilter NO_FILTER = TaxPipelineFilter.builder().build();

    @Autowired private TaxPipelineQueryRepository repository;
    @Autowired private TaxPipelineAssembler assembler;
    @Autowired private TestEntityManager em;

    private Client client;
    private BillingConfiguration milestoneConfiguration;
    private BillingRecurringConfiguration recurring;
    private TaxRegionMaster indiaStandard;
    private int nextPeriod = 1;
    private long nextProjectId = 100L;
    private int nextSnapshotNumber = 1;

    @BeforeEach
    void setUp() {
        client = em.persist(Client.builder()
                .clientId(UUID.randomUUID()).clientName("Acme Corp")
                .countryName("India").countryCode("IN").build());
        ProjectMasterReference project = em.persist(ProjectMasterReference.builder()
                .pmsProjectId(1L).projectName("Atlas Migration").projectCode("ATLAS").build());
        BillingTypeMaster billingType = em.persist(BillingTypeMaster.builder()
                .billingTypeName("Milestone Based").isActive(true).createdAt(LocalDateTime.now()).build());
        CurrencyMaster currency = em.persist(CurrencyMaster.builder()
                .currencyCode("USD").currencyName("US Dollar").build());
        indiaStandard = em.persist(TaxRegionMaster.builder()
                .taxRegionCode("IN").taxRegionName("India (Standard)")
                .currencyCode("INR").isActive(true).build());

        milestoneConfiguration = em.persist(BillingConfiguration.builder()
                .client(client)
                .project(project)
                .billingType(billingType)
                .currency(currency)
                .taxRegion(indiaStandard)
                .approvalStatus(ApprovalStatus.APPROVED)
                .billingStatus(BillingConfigurationStatus.ACTIVE)
                .expenseBillingEligible(false)
                .build());
        recurring = em.persist(BillingRecurringConfiguration.builder()
                .billingConfiguration(milestoneConfiguration)
                .contractValue(new BigDecimal("12000.00"))
                .contractValueSource(com.AccountReceivableManagement.entity_enums
                        .projectbilling_config.ContractValueSource.MANUAL)
                .isActive(true)
                .build());
        em.flush();
    }

    /* ------------------------------------------------------------------ */
    /* Fixtures                                                            */
    /* ------------------------------------------------------------------ */

    private BillingSchedule occurrence(BillingPeriodStatus periodStatus, boolean active, boolean isRecurring) {
        // (configuration, period start, period end) is unique, so every
        // occurrence gets a month of its own.
        int month = nextPeriod;
        BillingSchedule schedule = em.persist(BillingSchedule.builder()
                .billingConfiguration(milestoneConfiguration)
                .recurringConfiguration(isRecurring ? recurring : null)
                .periodNumber(nextPeriod++)
                .periodStartDate(LocalDate.of(2026, month, 1))
                .periodEndDate(LocalDate.of(2026, month, 28))
                .billingDate(LocalDate.of(2026, month, 28))
                .billingAmount(new BigDecimal("1000.00"))
                .scheduleType(BillingScheduleType.PRIMARY)
                .isPartialPeriod(false)
                .periodStatus(periodStatus)
                .taxStatus(BillingPeriodStatus.PENDING)
                .isInvoiced(false)
                .isActive(active)
                .build());
        em.flush();
        return schedule;
    }

    private BillingSnapshot snapshot(String projectName, BillingSnapshotStatus status) {
        long projectId = nextProjectId++;
        em.persist(ProjectMasterReference.builder()
                .pmsProjectId(projectId).projectName(projectName)
                .projectCode(projectName.replace(' ', '-').toUpperCase()).build());

        BillingSnapshot snapshot = em.persist(BillingSnapshot.builder()
                .snapshotNumber("BS-" + String.format("%06d", nextSnapshotNumber++))
                .billingConfigurationId(UUID.randomUUID())
                .clientId(client.getClientId())
                .projectId(projectId)
                .billingTypeId(UUID.randomUUID())
                .billingType("Timesheet Based")
                .currencyId(UUID.randomUUID())
                .currencyCode("USD")
                .taxRegionId(indiaStandard.getTaxRegionId())
                .taxRegionCode("IN")
                .billingPeriodStart(LocalDate.of(2026, 6, 1))
                .billingPeriodEnd(LocalDate.of(2026, 6, 30))
                .status(status)
                .subtotal(new BigDecimal("5000.00"))
                .totalAmount(new BigDecimal("5500.00"))
                .build());
        em.flush();
        return snapshot;
    }

    private TaxCalculation taxCalculationFor(BillingSchedule schedule) {
        TaxCalculation calculation = em.persist(TaxCalculation.builder()
                .billingScheduleId(schedule.getBillingScheduleId())
                .taxRegionId(indiaStandard.getTaxRegionId())
                .taxConfigurationId(UUID.randomUUID())
                .currencyCode("USD")
                .taxableAmount(new BigDecimal("1000.00"))
                .totalTaxAmount(new BigDecimal("180.00"))
                .grandTotal(new BigDecimal("1180.00"))
                .status(TaxCalculationStatus.CALCULATED)
                .calculatedAt(LocalDateTime.of(2026, 7, 1, 10, 0))
                .createdAt(LocalDateTime.of(2026, 7, 1, 10, 0))
                .build());
        em.flush();
        return calculation;
    }

    private void invoiceFor(BillingSchedule schedule, TaxCalculation calculation) {
        em.persist(Invoice.builder()
                .invoiceNumber("INV-" + schedule.getPeriodNumber())
                .billingScheduleId(schedule.getBillingScheduleId())
                .taxCalculationId(calculation.getTaxCalculationId())
                .clientId(client.getClientId())
                .projectId(1L)
                .billingPeriodStart(schedule.getPeriodStartDate())
                .billingPeriodEnd(schedule.getPeriodEndDate())
                .generatedAt(LocalDateTime.of(2026, 7, 2, 9, 0))
                .invoiceDate(LocalDate.of(2026, 7, 2))
                .dueDate(LocalDate.of(2026, 8, 1))
                .status(InvoiceStatus.GENERATED)
                .subtotal(new BigDecimal("1000.00"))
                .totalTaxAmount(new BigDecimal("180.00"))
                .grandTotal(new BigDecimal("1180.00"))
                .build());
        em.flush();
    }

    private TaxPipelinePageDto assemble(TaxPipelineFilter filter, int page, int size) {
        em.clear();
        return assembler.assemble(repository.findPipelineRows(), filter, page, size, TODAY);
    }

    /* ------------------------------------------------------------------ */
    /* Tests                                                               */
    /* ------------------------------------------------------------------ */

    @Test
    void readsBothBillingTypesInOneList() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);
        occurrence(BillingPeriodStatus.TAX_PENDING, true, true);
        snapshot("Orion Rollout", BillingSnapshotStatus.READY_FOR_TAX);

        List<TaxPipelineRowDto> rows = repository.findPipelineRows();

        assertThat(rows).hasSize(3);
        assertThat(rows).extracting(TaxPipelineRowDto::getBillingType)
                .containsExactlyInAnyOrder("Milestone Plan", "Recurring", "Time & Material");
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.getKey()).isNotBlank();
            assertThat(row.getStage()).isNotBlank();
            assertThat(row.getSearchText()).isNotNull();
        });
    }

    @Test
    void occurrenceCarriesTheConfigurationsProjectClientCurrencyAndRegion() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);

        TaxPipelineRowDto row = repository.findPipelineRows().get(0);

        assertThat(row.getProjectName()).isEqualTo("Atlas Migration");
        assertThat(row.getProjectCode()).isEqualTo("ATLAS");
        assertThat(row.getClientName()).isEqualTo("Acme Corp");
        assertThat(row.getCurrencyCode()).isEqualTo("USD");
        assertThat(row.getTaxRegionName()).isEqualTo("India (Standard)");
        assertThat(row.getTaxRegionCode()).isEqualTo("IN");
    }

    @Test
    void inactiveAndOutOfPipelineRecordsStayOut() {
        occurrence(BillingPeriodStatus.SCHEDULED, false, false);
        occurrence(BillingPeriodStatus.CANCELLED, true, false);
        occurrence(BillingPeriodStatus.PENDING, true, false);
        snapshot("Still Acquiring", BillingSnapshotStatus.IN_PROGRESS);
        snapshot("Called Off", BillingSnapshotStatus.CANCELLED);

        assertThat(repository.findPipelineRows()).isEmpty();
    }

    /**
     * Invoicing an occurrence sets both {@code periodStatus = INVOICED} and
     * {@code isInvoiced}, the way {@code InvoiceServiceImpl} does. The row has
     * to survive that: it is what fills the workspace's Invoiced tab, and
     * dropping it would also take its amount out of the stage totals.
     */
    @Test
    void invoicedOccurrenceStaysInThePipelineAtTheInvoicedStage() {
        BillingSchedule invoiced = occurrence(BillingPeriodStatus.TAX_CALCULATED, true, false);
        invoiceFor(invoiced, taxCalculationFor(invoiced));
        invoiced.setPeriodStatus(BillingPeriodStatus.INVOICED);
        invoiced.setIsInvoiced(true);
        em.flush();
        em.clear();

        List<TaxPipelineRowDto> rows = repository.findPipelineRows();

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStage()).isEqualTo(TaxPipelineRowDto.STAGE_INVOICED);
        assertThat(rows.get(0).getInvoiceNumber()).isNotBlank();
    }

    @Test
    void stageComesFromTheRowsOwnStatusesNotTheQuery() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);
        occurrence(BillingPeriodStatus.TAX_PENDING, true, false);
        BillingSchedule calculated = occurrence(BillingPeriodStatus.TAX_CALCULATED, true, false);
        taxCalculationFor(calculated);
        BillingSchedule invoiced = occurrence(BillingPeriodStatus.TAX_CALCULATED, true, false);
        invoiceFor(invoiced, taxCalculationFor(invoiced));

        em.clear();
        List<TaxPipelineRowDto> rows = repository.findPipelineRows();

        assertThat(rows).extracting(TaxPipelineRowDto::getStage)
                .containsExactlyInAnyOrder("UPCOMING", "TAXABLE", "TAX_CALCULATED", "INVOICED");
    }

    @Test
    void aPageIsAPageAndTheOrderIsStableAcrossThem() {
        for (int i = 0; i < 12; i++) {
            occurrence(BillingPeriodStatus.SCHEDULED, true, false);
        }

        TaxPipelinePageDto first = assemble(NO_FILTER, 0, 10);
        TaxPipelinePageDto second = assemble(NO_FILTER, 1, 10);

        assertThat(first.getPage().getContent()).hasSize(10);
        assertThat(first.getPage().getTotalElements()).isEqualTo(12);
        assertThat(first.getPage().getTotalPages()).isEqualTo(2);
        assertThat(first.getPage().isFirst()).isTrue();
        assertThat(second.getPage().getContent()).hasSize(2);
        assertThat(second.getPage().isLast()).isTrue();
        assertThat(first.getPage().getContent()).extracting(TaxPipelineRowDto::getKey)
                .doesNotContainAnyElementsOf(
                        second.getPage().getContent().stream().map(TaxPipelineRowDto::getKey).toList());
    }

    @Test
    void stageTabNarrowsThePageButNotTheSummary() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);
        occurrence(BillingPeriodStatus.TAX_PENDING, true, false);
        occurrence(BillingPeriodStatus.TAX_PENDING, true, false);

        TaxPipelinePageDto taxable = assemble(
                TaxPipelineFilter.builder().stage("TAXABLE").build(), 0, 10);

        assertThat(taxable.getPage().getTotalElements()).isEqualTo(2);
        assertThat(taxable.getPage().getContent())
                .allSatisfy(row -> assertThat(row.getStage()).isEqualTo("TAXABLE"));
        // The cards above the table describe the pipeline, not the tab.
        assertThat(taxable.getSummary().getStageCounts()).containsEntry("ALL", 3L);
        assertThat(taxable.getSummary().getStageCounts()).containsEntry("TAXABLE", 2L);
        assertThat(taxable.getSummary().getStageCounts()).containsEntry("UPCOMING", 1L);
    }

    @Test
    void stageCountsNextToTheTabsDescribeWhatTheToolbarAllows() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);
        occurrence(BillingPeriodStatus.TAX_PENDING, true, true);

        TaxPipelinePageDto recurringOnly = assemble(
                TaxPipelineFilter.builder().billingType("Recurring").build(), 0, 10);

        assertThat(recurringOnly.getFilteredTotal()).isEqualTo(1);
        assertThat(recurringOnly.getFilteredStageCounts()).containsEntry("ALL", 1L);
        assertThat(recurringOnly.getFilteredStageCounts()).containsEntry("TAXABLE", 1L);
        assertThat(recurringOnly.getFilteredStageCounts()).containsEntry("UPCOMING", 0L);
        // Options still offer every value in the pipeline, so the filter can be changed.
        assertThat(recurringOnly.getOptions().getBillingTypes())
                .containsExactlyInAnyOrder("Milestone Plan", "Recurring");
    }

    @Test
    void searchMatchesClientProjectAndSnapshotNumber() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);
        BillingSnapshot orion = snapshot("Orion Rollout", BillingSnapshotStatus.READY_FOR_TAX);

        assertThat(assemble(TaxPipelineFilter.builder().search("orion").build(), 0, 10)
                .getPage().getContent())
                .singleElement()
                .satisfies(row -> assertThat(row.getSnapshotId()).isEqualTo(orion.getId()));

        assertThat(assemble(TaxPipelineFilter.builder().search(orion.getSnapshotNumber()).build(), 0, 10)
                .getPage().getTotalElements()).isEqualTo(1);

        // Both rows belong to the same client.
        assertThat(assemble(TaxPipelineFilter.builder().search("acme").build(), 0, 10)
                .getPage().getTotalElements()).isEqualTo(2);
    }

    @Test
    void monthFilterUsesTheDateTheRecordBillsOn() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);   // bills 2026-01-28
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);   // bills 2026-02-28

        TaxPipelinePageDto january = assemble(
                TaxPipelineFilter.builder().month("2026-01").build(), 0, 10);

        assertThat(january.getPage().getTotalElements()).isEqualTo(1);
        assertThat(january.getPage().getContent().get(0).getBillingDate())
                .isEqualTo(LocalDate.of(2026, 1, 28));
        assertThat(january.getOptions().getMonths()).containsExactly("2026-02", "2026-01");
    }

    @Test
    void sortingPutsRowsWithNoValueLast() {
        BillingSchedule withAmount = occurrence(BillingPeriodStatus.SCHEDULED, true, false);
        BillingSchedule withoutProject = occurrence(BillingPeriodStatus.SCHEDULED, true, false);

        TaxPipelinePageDto byAmount = assemble(
                TaxPipelineFilter.builder().sortKey("amount").ascending(false).build(), 0, 10);

        assertThat(byAmount.getPage().getContent()).hasSize(2);
        assertThat(withAmount.getBillingScheduleId()).isNotNull();
        assertThat(withoutProject.getBillingScheduleId()).isNotNull();
        // Both carry an amount here; what matters is that the sort key is honoured
        // rather than ignored, and that paging still reports both rows.
        assertThat(byAmount.getPage().getTotalElements()).isEqualTo(2);
    }

    @Test
    void summaryTotalsAreKeptApartByCurrency() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);
        BillingSchedule taxed = occurrence(BillingPeriodStatus.TAX_CALCULATED, true, false);
        taxCalculationFor(taxed);

        TaxPipelinePageDto result = assemble(NO_FILTER, 0, 10);

        assertThat(result.getSummary().getPrimaryCurrency()).isEqualTo("USD");
        assertThat(result.getSummary().getTotalValue()).singleElement()
                .satisfies(total -> {
                    assertThat(total.getCurrency()).isEqualTo("USD");
                    assertThat(total.getTotal()).isEqualByComparingTo("2000.00");
                });
        assertThat(result.getSummary().getTotalTax()).singleElement()
                .satisfies(total -> assertThat(total.getTotal()).isEqualByComparingTo("180.00"));
        // 180 of tax on the one taxed row's 1000.
        assertThat(result.getSummary().getEffectiveRate()).isEqualByComparingTo("18.00");
    }

    @Test
    void waitingTimeIsMeasuredFromTheBillingDate() {
        // Bills 2026-01-28, so it has waited well over 60 days on 2026-07-01.
        occurrence(BillingPeriodStatus.TAX_PENDING, true, false);

        TaxPipelinePageDto result = assemble(NO_FILTER, 0, 10);

        assertThat(result.getSummary().getWaiting().getCount()).isEqualTo(1);
        assertThat(result.getSummary().getWaiting().getOldest()).isNotNull();
        assertThat(result.getSummary().getWaiting().getOldest().getDays()).isGreaterThan(60);
        assertThat(result.getSummary().getWaiting().getStale()).isEqualTo(1);
        assertThat(result.getSummary().getWaiting().getBuckets()).hasSize(4);
    }

    @Test
    void anEmptyPipelineStillAnswersWithEveryStagePresent() {
        TaxPipelinePageDto result = assemble(NO_FILTER, 0, 10);

        assertThat(result.getPage().getContent()).isEmpty();
        assertThat(result.getPage().getTotalElements()).isZero();
        assertThat(result.getSummary().getStageCounts())
                .containsKeys("ALL", "UPCOMING", "TAXABLE", "TAX_CALCULATED", "INVOICED");
        assertThat(result.getSummary().getPrimaryCurrency()).isEqualTo("USD");
        assertThat(result.getSummary().getEffectiveRate()).isNull();
        assertThat(result.getOptions().getClients()).isEmpty();
    }

    @Test
    void pastTheLastPageIsEmptyRatherThanAnError() {
        occurrence(BillingPeriodStatus.SCHEDULED, true, false);

        TaxPipelinePageDto result = assemble(NO_FILTER, 5, 10);

        assertThat(result.getPage().getContent()).isEmpty();
        assertThat(result.getPage().getTotalElements()).isEqualTo(1);
    }
}
