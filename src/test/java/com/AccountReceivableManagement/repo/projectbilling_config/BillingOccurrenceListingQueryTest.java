package com.AccountReceivableManagement.repo.projectbilling_config;

import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculationComponent;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingScheduleType;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxCalculationStatus;
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The occurrence listing's two batched reads, against a real (in-memory H2,
 * MySQL mode) database.
 *
 * <p>Both exist to stop the listing issuing queries per row. These tests pin the
 * behaviour that makes that safe: several period statuses answered by one query,
 * the configuration (and the project / client / currency / tax region it
 * displays) already initialised on each row, and every occurrence's tax
 * calculation - components included - read in one go.</p>
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:occurrence_listing;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class BillingOccurrenceListingQueryTest {

    @Autowired private BillingScheduleRepository scheduleRepository;
    @Autowired private TaxCalculationRepository taxCalculationRepository;
    @Autowired private TestEntityManager em;

    private BillingConfiguration configuration;
    private int nextPeriodNumber = 1;

    @BeforeEach
    void setUp() {
        Client client = em.persist(Client.builder()
                .clientId(UUID.randomUUID()).clientName("Acme Corp")
                .countryName("India").countryCode("IN").build());
        ProjectMasterReference project = em.persist(ProjectMasterReference.builder()
                .pmsProjectId(1L).projectName("Atlas Migration").projectCode("ATLAS")
                .startDate(LocalDate.of(2026, 1, 1)).endDate(LocalDate.of(2026, 12, 31))
                .build());
        BillingTypeMaster billingType = em.persist(BillingTypeMaster.builder()
                .billingTypeName("Milestone Based").isActive(true).createdAt(LocalDateTime.now()).build());
        CurrencyMaster currency = em.persist(CurrencyMaster.builder()
                .currencyCode("USD").currencyName("US Dollar").build());
        TaxRegionMaster taxRegion = em.persist(TaxRegionMaster.builder()
                .taxRegionCode("IN").taxRegionName("India (Standard)")
                .currencyCode("INR").isActive(true).build());

        configuration = em.persist(BillingConfiguration.builder()
                .client(client)
                .project(project)
                .billingType(billingType)
                .currency(currency)
                .taxRegion(taxRegion)
                .approvalStatus(ApprovalStatus.APPROVED)
                .billingStatus(BillingConfigurationStatus.ACTIVE)
                .expenseBillingEligible(false)
                .build());
        em.flush();
    }

    private BillingSchedule occurrence(BillingPeriodStatus periodStatus, boolean active) {
        // One occurrence per month: (configuration, period start, period end) is
        // unique, so every occurrence needs a period of its own.
        int month = nextPeriodNumber;
        BillingSchedule schedule = em.persist(BillingSchedule.builder()
                .billingConfiguration(configuration)
                .periodNumber(nextPeriodNumber++)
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

    private TaxCalculation taxCalculation(BillingSchedule schedule) {
        TaxCalculation calculation = TaxCalculation.builder()
                .billingScheduleId(schedule.getBillingScheduleId())
                .taxRegionId(UUID.randomUUID())
                .taxConfigurationId(UUID.randomUUID())
                .currencyCode("USD")
                .taxableAmount(new BigDecimal("1000.00"))
                .totalTaxAmount(new BigDecimal("180.00"))
                .grandTotal(new BigDecimal("1180.00"))
                .status(TaxCalculationStatus.CALCULATED)
                .calculatedAt(LocalDateTime.of(2026, 7, 1, 10, 0))
                .createdAt(LocalDateTime.of(2026, 7, 1, 10, 0))
                .build();
        TaxCalculationComponent component = TaxCalculationComponent.builder()
                .taxCalculation(calculation)
                .taxTypeId(UUID.randomUUID())
                .taxTypeCode("GST")
                .taxTypeName("Goods & Services Tax")
                .appliedRate(new BigDecimal("18.00"))
                .taxAmount(new BigDecimal("180.00"))
                .applicabilityType(
                        com.AccountReceivableManagement.entity_enums.tax_calculation
                                .TaxApplicabilityType.ALL)
                .build();
        calculation.getComponents().add(component);
        em.persist(calculation);
        em.flush();
        return calculation;
    }

    @Test
    void severalPeriodStatusesComeBackFromOneQuery() {
        occurrence(BillingPeriodStatus.SCHEDULED, true);
        occurrence(BillingPeriodStatus.TAX_PENDING, true);
        occurrence(BillingPeriodStatus.TAX_CALCULATED, true);
        occurrence(BillingPeriodStatus.INVOICED, true);

        List<BillingSchedule> matches = scheduleRepository.findActiveByPeriodStatusInWithDisplayFields(
                List.of(BillingPeriodStatus.SCHEDULED,
                        BillingPeriodStatus.TAX_PENDING,
                        BillingPeriodStatus.TAX_CALCULATED));

        assertThat(matches)
                .extracting(BillingSchedule::getPeriodStatus)
                .containsExactlyInAnyOrder(
                        BillingPeriodStatus.SCHEDULED,
                        BillingPeriodStatus.TAX_PENDING,
                        BillingPeriodStatus.TAX_CALCULATED);
    }

    @Test
    void inactiveOccurrencesAreExcluded() {
        occurrence(BillingPeriodStatus.TAX_PENDING, true);
        occurrence(BillingPeriodStatus.TAX_PENDING, false);

        assertThat(scheduleRepository.findActiveByPeriodStatusInWithDisplayFields(
                List.of(BillingPeriodStatus.TAX_PENDING))).hasSize(1);
    }

    @Test
    void theRowsDisplayFieldsAreAlreadyLoaded_soMappingCostsNoFurtherQueries() {
        occurrence(BillingPeriodStatus.TAX_PENDING, true);
        // Detach everything: anything still lazy would now have to be re-read,
        // which is exactly the per-row cost this query exists to remove.
        em.clear();

        BillingSchedule row = scheduleRepository.findActiveByPeriodStatusInWithDisplayFields(
                List.of(BillingPeriodStatus.TAX_PENDING)).get(0);

        BillingConfiguration loaded = row.getBillingConfiguration();
        assertThat(Hibernate.isInitialized(loaded)).isTrue();
        assertThat(Hibernate.isInitialized(loaded.getProject())).isTrue();
        assertThat(Hibernate.isInitialized(loaded.getClient())).isTrue();
        assertThat(Hibernate.isInitialized(loaded.getCurrency())).isTrue();
        assertThat(Hibernate.isInitialized(loaded.getTaxRegion())).isTrue();

        // And they carry the values the listing renders.
        assertThat(loaded.getProject().getProjectName()).isEqualTo("Atlas Migration");
        assertThat(loaded.getProject().getStartDate()).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(loaded.getClient().getClientName()).isEqualTo("Acme Corp");
        assertThat(loaded.getClient().getCountryName()).isEqualTo("India");
        assertThat(loaded.getCurrency().getCurrencyCode()).isEqualTo("USD");
        assertThat(loaded.getTaxRegion().getTaxRegionName()).isEqualTo("India (Standard)");
        assertThat(loaded.getTaxRegion().getTaxRegionCode()).isEqualTo("IN");
    }

    @Test
    void everyOccurrencesTaxCalculationAndItsComponentsAreReadInOneQuery() {
        BillingSchedule taxed = occurrence(BillingPeriodStatus.TAX_CALCULATED, true);
        BillingSchedule alsoTaxed = occurrence(BillingPeriodStatus.TAX_CALCULATED, true);
        BillingSchedule untaxed = occurrence(BillingPeriodStatus.TAX_PENDING, true);
        taxCalculation(taxed);
        taxCalculation(alsoTaxed);
        em.clear();

        List<TaxCalculation> calculations = taxCalculationRepository
                .findAllByBillingScheduleIdInWithComponents(List.of(
                        taxed.getBillingScheduleId(),
                        alsoTaxed.getBillingScheduleId(),
                        untaxed.getBillingScheduleId()));

        assertThat(calculations).hasSize(2);
        assertThat(calculations)
                .extracting(TaxCalculation::getBillingScheduleId)
                .containsExactlyInAnyOrder(taxed.getBillingScheduleId(), alsoTaxed.getBillingScheduleId());
        // The fetch join is the point: components must not be a lazy read per row.
        calculations.forEach(calculation -> {
            assertThat(Hibernate.isInitialized(calculation.getComponents())).isTrue();
            assertThat(calculation.getComponents()).hasSize(1);
            assertThat(calculation.getComponents().get(0).getTaxTypeCode()).isEqualTo("GST");
        });
    }

    @Test
    void occurrencesWithoutATaxCalculationSimplyHaveNoEntry() {
        BillingSchedule untaxed = occurrence(BillingPeriodStatus.TAX_PENDING, true);

        assertThat(taxCalculationRepository.findAllByBillingScheduleIdInWithComponents(
                List.of(untaxed.getBillingScheduleId()))).isEmpty();
    }
}
