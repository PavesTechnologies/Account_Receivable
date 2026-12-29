package com.AccountReceivableManagement.service_Imple.billing_data_acquisition;

import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingDataAcquisitionResponseDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingPeriodDto;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingAcquisition;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingFrequencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.AcquisitionNextAction;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.AcquisitionViewStatus;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingAcquisitionStatus;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.TriggerMode;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingAcquisitionRepository;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

/**
 * The Acquisition Console reports where a configuration stands in the billing
 * period that is open <em>now</em>.
 *
 * <p>Two things these tests pin down, because the previous "latest acquisition
 * record, whatever period it belonged to" logic got both wrong:
 * <ul>
 *   <li>a period that was billed and sent does not keep the row on READY - the
 *       next period reads NOT_ACQUIRED again, and last period moves to
 *       {@code lastBilled}, with no row reset and no history lost;</li>
 *   <li>the billing period reported is a real billing period, never the Billing
 *       Configuration's own effectiveFrom/effectiveTo validity window.</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BillingDataAcquisitionServiceImplTest {

    /** "Today" for every test: inside the September period, after August closed. */
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 15);

    private static final LocalDate AUGUST_START = LocalDate.of(2026, 8, 1);
    private static final LocalDate AUGUST_END = LocalDate.of(2026, 8, 31);
    private static final LocalDate SEPTEMBER_START = LocalDate.of(2026, 9, 1);
    private static final LocalDate SEPTEMBER_END = LocalDate.of(2026, 9, 30);

    @Mock
    private BillingConfigurationRepository billingConfigurationRepository;

    @Mock
    private BillingAcquisitionRepository billingAcquisitionRepository;

    @Mock
    private BillingSnapshotRepository billingSnapshotRepository;

    /** Only used by the paginated listing; this test exercises the unpaginated overview. */
    @Mock
    private com.AccountReceivableManagement.repo.projectbilling_config.BillingTypeMasterRepository
            billingTypeMasterRepository;

    @Mock
    private InvoiceRepository invoiceRepository;

    @Mock
    private BillingOccurrenceServiceImpl billingOccurrenceService;

    private BillingDataAcquisitionServiceImpl service;

    private BillingConfiguration configuration;
    private UUID billingConfigurationId;

    @BeforeEach
    void setUp() {
        service = new BillingDataAcquisitionServiceImpl(
                billingConfigurationRepository, billingAcquisitionRepository, billingSnapshotRepository,
                billingTypeMasterRepository, invoiceRepository, billingOccurrenceService,
                Clock.fixed(TODAY.atStartOfDay(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault()));

        billingConfigurationId = UUID.randomUUID();

        ProjectMasterReference project = ProjectMasterReference.builder()
                .pmsProjectId(101L)
                .projectName("Test Project")
                .startDate(LocalDate.of(2026, 8, 5))
                .endDate(LocalDate.of(2027, 1, 8))
                .build();

        Client client = Client.builder()
                .clientId(UUID.randomUUID())
                .clientName("Test Client")
                .build();

        BillingTypeMaster billingType = BillingTypeMaster.builder()
                .billingTypeId(UUID.randomUUID())
                .billingTypeName("Time & Material")
                .build();

        BillingFrequencyMaster billingFrequency = BillingFrequencyMaster.builder()
                .billingFrequencyId(UUID.randomUUID())
                .billingFrequencyName("Monthly")
                .build();

        CurrencyMaster currency = CurrencyMaster.builder()
                .currencyId(UUID.randomUUID())
                .currencyCode("USD")
                .build();

        configuration = BillingConfiguration.builder()
                .billingConfigurationId(billingConfigurationId)
                .project(project)
                .client(client)
                .billingType(billingType)
                .billingFrequency(billingFrequency)
                .currency(currency)
                .approvalStatus(ApprovalStatus.APPROVED)
                .billingStatus(BillingConfigurationStatus.ACTIVE)
                // The overall configuration/project validity window - must never
                // leak into the console's Billing Period column.
                .effectiveFrom(LocalDate.of(2026, 8, 5))
                .effectiveTo(LocalDate.of(2027, 1, 8))
                .build();

        when(billingConfigurationRepository.findByApprovalStatusAndBillingStatus(
                ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE))
                .thenReturn(List.of(configuration));

        // The configuration's schedule: August closed, September open as of TODAY.
        when(billingOccurrenceService.resolveTimeAndMaterialBillingPeriods(billingConfigurationId, TODAY))
                .thenReturn(List.of(period(AUGUST_START, AUGUST_END), period(SEPTEMBER_START, SEPTEMBER_END)));

        // Defaults: nothing acquired, nothing invoiced. Tests override as needed.
        when(billingAcquisitionRepository
                .findTop12ByBillingConfiguration_BillingConfigurationIdOrderByBillingPeriodEndDescCreatedAtDesc(
                        billingConfigurationId))
                .thenReturn(List.of());
        when(billingSnapshotRepository.findFirstByBillingConfigurationIdOrderByCreatedDateDesc(billingConfigurationId))
                .thenReturn(Optional.empty());
        when(invoiceRepository.findAllByBillingSnapshotIdIn(anyCollection())).thenReturn(List.of());
    }

    // ================================================================ fixtures

    private static BillingPeriodDto period(LocalDate start, LocalDate end) {
        return BillingPeriodDto.builder().periodStartDate(start).periodEndDate(end).build();
    }

    private BillingSnapshot snapshot(LocalDate start, LocalDate end, LocalDateTime createdDate) {
        return BillingSnapshot.builder()
                .id(UUID.randomUUID())
                .snapshotNumber("BS-20260930101500-1A2B3C4D")
                .billingConfigurationId(billingConfigurationId)
                .projectId(101L)
                .billingPeriodStart(start)
                .billingPeriodEnd(end)
                .status(BillingSnapshotStatus.TAX_COMPLETED)
                .createdDate(createdDate)
                .build();
    }

    private BillingAcquisition acquisition(LocalDate start, LocalDate end, LocalDateTime createdAt,
            String finalInvoiceId) {
        return BillingAcquisition.builder()
                .id(UUID.randomUUID())
                .billingConfiguration(configuration)
                .projectId(101L)
                .billingPeriodStart(start)
                .billingPeriodEnd(end)
                .snapshotId(UUID.randomUUID())
                .triggerMode(TriggerMode.MANUAL)
                .status(BillingAcquisitionStatus.READY)
                .finalInvoiceId(finalInvoiceId)
                .createdAt(createdAt)
                .build();
    }

    private static Invoice invoice(UUID snapshotId, LocalDate start, LocalDate end, String number,
            InvoiceStatus status) {
        Invoice invoice = new Invoice();
        invoice.setInvoiceId(UUID.randomUUID());
        invoice.setBillingSnapshotId(snapshotId);
        invoice.setBillingPeriodStart(start);
        invoice.setBillingPeriodEnd(end);
        invoice.setInvoiceNumber(number);
        invoice.setStatus(status);
        return invoice;
    }

    private void acquiredBatches(BillingAcquisition... batches) {
        when(billingAcquisitionRepository
                .findTop12ByBillingConfiguration_BillingConfigurationIdOrderByBillingPeriodEndDescCreatedAtDesc(
                        billingConfigurationId))
                .thenReturn(List.of(batches));
    }

    private BillingDataAcquisitionResponseDto listed() {
        List<BillingDataAcquisitionResponseDto> result = service.getActiveConfigurations();
        assertThat(result).hasSize(1);
        return result.get(0);
    }

    // ================================================ the current billing period

    @Test
    void reportsTheCurrentPeriodsAcquisition_notTheConfigurationValidityWindow() {
        acquiredBatches(acquisition(SEPTEMBER_START, SEPTEMBER_END, LocalDateTime.of(2026, 9, 10, 9, 0), null));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getBillingPeriodStart()).isEqualTo(SEPTEMBER_START);
        assertThat(dto.getBillingPeriodEnd()).isEqualTo(SEPTEMBER_END);
        assertThat(dto.getCurrentPeriod().start()).isEqualTo(SEPTEMBER_START);
        assertThat(dto.getCurrentPeriod().end()).isEqualTo(SEPTEMBER_END);
        // Sanity check the fixture: the billing period differs from the
        // configuration's own effectiveFrom/effectiveTo validity window.
        assertThat(dto.getBillingPeriodStart()).isNotEqualTo(configuration.getEffectiveFrom());
        assertThat(dto.getBillingPeriodEnd()).isNotEqualTo(configuration.getEffectiveTo());
        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.READY.name());
        assertThat(dto.getNextAction()).isEqualTo(AcquisitionNextAction.GENERATE_INVOICE.name());
    }

    @Test
    void neverAcquired_isNotAcquiredForTheCurrentPeriod() {
        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getBillingPeriodStart()).isNull();
        assertThat(dto.getBillingPeriodEnd()).isNull();
        assertThat(dto.getSnapshotId()).isNull();
        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.NOT_ACQUIRED.name());
        assertThat(dto.getNextAction()).isEqualTo(AcquisitionNextAction.ACQUIRE.name());
        assertThat(dto.getCurrentPeriod().start()).isEqualTo(SEPTEMBER_START);
        assertThat(dto.getLastBilled()).isNull();
    }

    /**
     * The behaviour this whole change exists for: last period was billed and the
     * invoice went to the client, so the open period is work to do again - without
     * resetting or losing the record of what was billed.
     */
    @Test
    void previousPeriodSentAndCurrentPeriodNotAcquired_readsNotAcquiredAgain_keepingLastBilled() {
        BillingAcquisition august = acquisition(AUGUST_START, AUGUST_END, LocalDateTime.of(2026, 9, 1, 10, 0), null);
        acquiredBatches(august);
        when(invoiceRepository.findAllByBillingSnapshotIdIn(anyCollection())).thenReturn(List.of(
                invoice(august.getSnapshotId(), AUGUST_START, AUGUST_END, "INV-2026-0008", InvoiceStatus.SENT)));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.NOT_ACQUIRED.name());
        assertThat(dto.getNextAction()).isEqualTo(AcquisitionNextAction.ACQUIRE.name());
        assertThat(dto.getCurrentPeriod().start()).isEqualTo(SEPTEMBER_START);
        assertThat(dto.getLastBilled()).isNotNull();
        assertThat(dto.getLastBilled().invoiceNumber()).isEqualTo("INV-2026-0008");
        assertThat(dto.getLastBilled().invoiceStatus()).isEqualTo(InvoiceStatus.SENT.name());
        assertThat(dto.getLastBilled().period().start()).isEqualTo(AUGUST_START);
        assertThat(dto.getLastBilled().period().end()).isEqualTo(AUGUST_END);
        // August's record is untouched: nothing was reset to produce NOT_ACQUIRED.
        assertThat(august.getStatus()).isEqualTo(BillingAcquisitionStatus.READY);
    }

    @Test
    void currentPeriodInvoicedButNotDelivered_readsInvoiced_andOffersToSend() {
        BillingAcquisition september =
                acquisition(SEPTEMBER_START, SEPTEMBER_END, LocalDateTime.of(2026, 9, 12, 9, 0), null);
        acquiredBatches(september);
        when(invoiceRepository.findAllByBillingSnapshotIdIn(anyCollection())).thenReturn(List.of(
                invoice(september.getSnapshotId(), SEPTEMBER_START, SEPTEMBER_END, "INV-2026-0009",
                        InvoiceStatus.READY_TO_SEND)));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.INVOICED.name());
        assertThat(dto.getNextAction()).isEqualTo(AcquisitionNextAction.SEND_INVOICE.name());
    }

    @Test
    void currentPeriodSent_readsSent_andOffersNothing() {
        BillingAcquisition september =
                acquisition(SEPTEMBER_START, SEPTEMBER_END, LocalDateTime.of(2026, 9, 12, 9, 0), null);
        acquiredBatches(september);
        when(invoiceRepository.findAllByBillingSnapshotIdIn(anyCollection())).thenReturn(List.of(
                invoice(september.getSnapshotId(), SEPTEMBER_START, SEPTEMBER_END, "INV-2026-0009",
                        InvoiceStatus.SENT)));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.SENT.name());
        assertThat(dto.getNextAction()).isEqualTo(AcquisitionNextAction.NONE.name());
        assertThat(dto.getLastBilled().invoiceStatus()).isEqualTo(InvoiceStatus.SENT.name());
    }

    @Test
    void partiallyReadyCurrentPeriod_asksForAReview() {
        BillingAcquisition september =
                acquisition(SEPTEMBER_START, SEPTEMBER_END, LocalDateTime.of(2026, 9, 12, 9, 0), null);
        september.setStatus(BillingAcquisitionStatus.PARTIALLY_READY);
        acquiredBatches(september);

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.PARTIALLY_READY.name());
        assertThat(dto.getNextAction()).isEqualTo(AcquisitionNextAction.REVIEW.name());
    }

    // =========================================================
    // Orphaned snapshots (persisted without an acquisition record)
    // =========================================================

    @Test
    void orphanedSnapshotOfTheCurrentPeriod_isNotReportedAsNotAcquired() {
        BillingSnapshot orphan = snapshot(SEPTEMBER_START, SEPTEMBER_END, LocalDateTime.of(2026, 9, 12, 9, 0));
        when(billingSnapshotRepository.findFirstByBillingConfigurationIdOrderByCreatedDateDesc(billingConfigurationId))
                .thenReturn(Optional.of(orphan));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.READY.name());
        assertThat(dto.getBillingPeriodStart()).isEqualTo(SEPTEMBER_START);
        assertThat(dto.getBillingPeriodEnd()).isEqualTo(SEPTEMBER_END);
        assertThat(dto.getSnapshotId()).isEqualTo(orphan.getId());
        assertThat(dto.getLastInvoice()).isNull();
    }

    @Test
    void orphanedSnapshotNewerThanAnAcquisitionOfAnEarlierPeriod_isReported() {
        LocalDateTime augustAcquiredAt = LocalDateTime.of(2026, 9, 1, 10, 0);
        acquiredBatches(acquisition(AUGUST_START, AUGUST_END, augustAcquiredAt, "INV-0008"));
        BillingSnapshot septemberOrphan =
                snapshot(SEPTEMBER_START, SEPTEMBER_END, augustAcquiredAt.plusDays(11));
        when(billingSnapshotRepository.findFirstByBillingConfigurationIdOrderByCreatedDateDesc(billingConfigurationId))
                .thenReturn(Optional.of(septemberOrphan));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getBillingPeriodStart()).isEqualTo(SEPTEMBER_START);
        assertThat(dto.getSnapshotId()).isEqualTo(septemberOrphan.getId());
        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.READY.name());
    }

    @Test
    void snapshotWithItsOwnAcquisitionRecord_reportsTheAcquisitionRecord() {
        LocalDateTime acquiredAt = LocalDateTime.of(2026, 9, 12, 9, 0);
        BillingAcquisition recorded = acquisition(SEPTEMBER_START, SEPTEMBER_END, acquiredAt, "INV-0009");
        acquiredBatches(recorded);
        when(billingSnapshotRepository.findFirstByBillingConfigurationIdOrderByCreatedDateDesc(billingConfigurationId))
                .thenReturn(Optional.of(snapshot(SEPTEMBER_START, SEPTEMBER_END, acquiredAt.minusSeconds(1))));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.READY.name());
        assertThat(dto.getLastInvoice()).isEqualTo("INV-0009");
        assertThat(dto.getSnapshotId()).isEqualTo(recorded.getSnapshotId());
    }

    /** A snapshot left over from a period that has already closed is not the current period's work. */
    @Test
    void orphanedSnapshotOfAClosedPeriod_doesNotMakeTheCurrentPeriodLookAcquired() {
        when(billingSnapshotRepository.findFirstByBillingConfigurationIdOrderByCreatedDateDesc(billingConfigurationId))
                .thenReturn(Optional.of(snapshot(AUGUST_START, AUGUST_END, LocalDateTime.of(2026, 9, 1, 10, 0))));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.NOT_ACQUIRED.name());
        assertThat(dto.getCurrentPeriod().start()).isEqualTo(SEPTEMBER_START);
    }

    // ---------------------------------------------------------------- billing frequency

    @Test
    void milestonePlanWithoutBillingFrequency_isListed_withItsPaymentScheduleAsFrequency() {
        configuration.setBillingType(BillingTypeMaster.builder()
                .billingTypeId(UUID.randomUUID()).billingTypeName("Milestone Plan").build());
        configuration.setBillingFrequency(null);

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getBillingType()).isEqualTo("Milestone Plan");
        assertThat(dto.getFrequency()).isEqualTo(BillingDataAcquisitionServiceImpl.MILESTONE_PLAN_FREQUENCY);
        // Periods of a Milestone Plan come from its Billing Occurrences, which this
        // listing does not resolve: it keeps the legacy reading rather than guessing.
        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.NOT_ACQUIRED.name());
        assertThat(dto.getCurrentPeriod()).isNull();
    }

    @Test
    void timeAndMaterialWithoutBillingFrequency_saysItsPeriodCannotBeDerived() {
        // Invalid data (T&M needs a frequency) is reported in the log; it must not break the console.
        configuration.setBillingFrequency(null);
        when(billingOccurrenceService.resolveTimeAndMaterialBillingPeriods(any(UUID.class), any(LocalDate.class)))
                .thenThrow(new com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler
                        .ValidationException("Billing Frequency is required"));

        BillingDataAcquisitionResponseDto dto = listed();

        assertThat(dto.getBillingConfigurationId()).isEqualTo(billingConfigurationId);
        assertThat(dto.getFrequency()).isNull();
        assertThat(dto.getStatus()).isEqualTo(AcquisitionViewStatus.PERIOD_UNAVAILABLE.name());
        assertThat(dto.getNextAction()).isEqualTo(AcquisitionNextAction.NONE.name());
        assertThat(dto.getCurrentPeriod()).isNull();
    }

    @Test
    void configurationWithBillingFrequency_keepsItsFrequencyName() {
        assertThat(listed().getFrequency()).isEqualTo("Monthly");
    }
}
