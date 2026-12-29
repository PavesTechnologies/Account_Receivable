package com.AccountReceivableManagement.repo.invoice_generation;

import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingScheduleType;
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
 * "Has this billing configuration already invoiced the client?" - the question
 * that closes a configuration to manual deactivation, asked of a real (in-memory
 * H2, MySQL mode) database.
 *
 * <p>An invoice does not store its configuration. It points at the billing
 * occurrence it was raised from, or - for Time &amp; Material - at the billing
 * snapshot, and the configuration is one hop further on. The two queries under
 * test each walk one of those paths, across plain id columns rather than mapped
 * associations, so only a database can say whether they are valid and whether
 * they really do reach the configuration.</p>
 *
 * @see com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingConfigurationServiceImpl#deactivateBillingConfiguration(UUID)
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:invoice_by_configuration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class InvoiceByBillingConfigurationQueryTest {

    /** What the deactivation guard asks for: delivered to the client, nothing less. */
    private static final EnumSet<InvoiceStatus> SENT = EnumSet.of(InvoiceStatus.SENT);

    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private TestEntityManager em;

    private Client client;
    private BillingConfiguration configuration;
    private UUID configurationId;
    private int nextPeriod = 1;
    private int nextSnapshotNumber = 1;
    private int nextInvoiceNumber = 1;

    @BeforeEach
    void setUp() {
        client = em.persist(Client.builder()
                .clientId(UUID.randomUUID()).clientName("Acme Corp")
                .countryName("India").countryCode("IN").build());
        ProjectMasterReference project = em.persist(ProjectMasterReference.builder()
                .pmsProjectId(1L).projectName("Atlas Migration").projectCode("ATLAS").build());
        BillingTypeMaster billingType = em.persist(BillingTypeMaster.builder()
                .billingTypeName("Milestone Plan").isActive(true).createdAt(LocalDateTime.now()).build());
        CurrencyMaster currency = em.persist(CurrencyMaster.builder()
                .currencyCode("USD").currencyName("US Dollar").build());
        TaxRegionMaster region = em.persist(TaxRegionMaster.builder()
                .taxRegionCode("IN").taxRegionName("India (Standard)")
                .currencyCode("INR").isActive(true).build());

        configuration = em.persist(BillingConfiguration.builder()
                .client(client)
                .project(project)
                .billingType(billingType)
                .currency(currency)
                .taxRegion(region)
                .approvalStatus(ApprovalStatus.APPROVED)
                .billingStatus(BillingConfigurationStatus.ACTIVE)
                .expenseBillingEligible(false)
                .build());
        configurationId = configuration.getBillingConfigurationId();
        em.flush();
    }

    /* ------------------------------------------------------------------ */
    /* Fixtures                                                            */
    /* ------------------------------------------------------------------ */

    private BillingSchedule occurrence() {
        int month = nextPeriod;
        BillingSchedule schedule = em.persist(BillingSchedule.builder()
                .billingConfiguration(configuration)
                .periodNumber(nextPeriod++)
                .periodStartDate(LocalDate.of(2026, month, 1))
                .periodEndDate(LocalDate.of(2026, month, 28))
                .billingDate(LocalDate.of(2026, month, 28))
                .billingAmount(new BigDecimal("1000.00"))
                .scheduleType(BillingScheduleType.PRIMARY)
                .isPartialPeriod(false)
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .taxStatus(BillingPeriodStatus.PENDING)
                .isInvoiced(false)
                .isActive(true)
                .build());
        em.flush();
        return schedule;
    }

    private BillingSnapshot snapshot(UUID ownerConfigurationId) {
        BillingSnapshot snapshot = em.persist(BillingSnapshot.builder()
                .snapshotNumber("BS-" + String.format("%06d", nextSnapshotNumber++))
                .billingConfigurationId(ownerConfigurationId)
                .clientId(client.getClientId())
                .projectId(1L)
                .billingTypeId(UUID.randomUUID())
                .billingType("Timesheet Based")
                .currencyId(UUID.randomUUID())
                .currencyCode("USD")
                .taxRegionCode("IN")
                .billingPeriodStart(LocalDate.of(2026, 6, 1))
                .billingPeriodEnd(LocalDate.of(2026, 6, 30))
                .status(BillingSnapshotStatus.INVOICED)
                .subtotal(new BigDecimal("5000.00"))
                .totalAmount(new BigDecimal("5500.00"))
                .build());
        em.flush();
        return snapshot;
    }

    private void invoice(BillingSchedule schedule, BillingSnapshot snapshot, InvoiceStatus status) {
        em.persist(Invoice.builder()
                .invoiceNumber(String.format("INV-%06d", nextInvoiceNumber++))
                .billingScheduleId(schedule == null ? null : schedule.getBillingScheduleId())
                .billingSnapshotId(snapshot == null ? null : snapshot.getId())
                .taxCalculationId(UUID.randomUUID())
                .clientId(client.getClientId())
                .projectId(1L)
                .billingPeriodStart(LocalDate.of(2026, 6, 1))
                .billingPeriodEnd(LocalDate.of(2026, 6, 30))
                .generatedAt(LocalDateTime.of(2026, 7, 2, 9, 0))
                .invoiceDate(LocalDate.of(2026, 7, 2))
                .dueDate(LocalDate.of(2026, 8, 1))
                .status(status)
                .subtotal(new BigDecimal("1000.00"))
                .totalTaxAmount(new BigDecimal("180.00"))
                .grandTotal(new BigDecimal("1180.00"))
                .build());
        em.flush();
    }

    /* ------------------------------------------------------------------ */
    /* Tests                                                               */
    /* ------------------------------------------------------------------ */

    @Test
    void sentInvoiceFromAnOccurrenceReachesItsConfiguration() {
        invoice(occurrence(), null, InvoiceStatus.SENT);
        em.clear();

        assertThat(invoiceRepository.findConfigurationIdsWithInvoiceFromOccurrences(
                List.of(configurationId), SENT))
                .containsExactly(configurationId);
    }

    @Test
    void sentInvoiceFromATimeAndMaterialSnapshotReachesItsConfiguration() {
        invoice(null, snapshot(configurationId), InvoiceStatus.SENT);
        em.clear();

        assertThat(invoiceRepository.findConfigurationIdsWithInvoiceFromSnapshots(
                List.of(configurationId), SENT))
                .containsExactly(configurationId);
    }

    /**
     * An invoice that exists but has never left the building keeps the
     * configuration open: it can still be corrected or rejected.
     */
    @Test
    void invoiceNotYetSentDoesNotReachTheConfiguration() {
        invoice(occurrence(), null, InvoiceStatus.GENERATED);
        invoice(occurrence(), null, InvoiceStatus.READY_TO_SEND);
        invoice(occurrence(), null, InvoiceStatus.REJECTED);
        em.clear();

        assertThat(invoiceRepository.findConfigurationIdsWithInvoiceFromOccurrences(
                List.of(configurationId), SENT))
                .isEmpty();
    }

    /** Another configuration's sent invoice is not this one's business. */
    @Test
    void sentInvoiceOfAnotherConfigurationIsNotReported() {
        invoice(null, snapshot(UUID.randomUUID()), InvoiceStatus.SENT);
        em.clear();

        assertThat(invoiceRepository.findConfigurationIdsWithInvoiceFromSnapshots(
                List.of(configurationId), SENT))
                .isEmpty();
    }

    /**
     * Several sent invoices of one configuration answer with its id once, so a
     * page of the overview can be marked from the result without de-duplicating
     * it again.
     */
    @Test
    void aConfigurationWithSeveralSentInvoicesIsReportedOnce() {
        invoice(occurrence(), null, InvoiceStatus.SENT);
        invoice(occurrence(), null, InvoiceStatus.SENT);
        em.clear();

        assertThat(invoiceRepository.findConfigurationIdsWithInvoiceFromOccurrences(
                List.of(configurationId), SENT))
                .containsExactly(configurationId);
    }
}
