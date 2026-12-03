package com.AccountReceivableManagement.service_Imple.billing_data_acquisition;

import com.AccountReceivableManagement.builder.billing_data_acquisition.BillingSnapshotBuilder;
import com.AccountReceivableManagement.dependency.billing_data_acquisition.ProjectMasterDataService;
import com.AccountReceivableManagement.dto.billing_data_acquisition.AcquisitionScope;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingAcquisitionResultDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingConfigurationResponseDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingSnapshotCreateRequestDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingSnapshotResponseDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.SnapshotRefreshPreviewDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.TimesheetDto;
import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshotItem;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingItemType;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingType;
import com.AccountReceivableManagement.integration.billing_data_acquisition.BillingConfigurationIntegration;
import com.AccountReceivableManagement.mapper.billing_data_acquisition.BillingSnapshotMapper;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.project.ProjectMasterReferenceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.CurrencyMasterRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.TaxRegionMasterRepository;
import com.AccountReceivableManagement.service_interface.billing_data_acquisition.BillingAcquisitionService;
import com.AccountReceivableManagement.strategy.billing_data_acquisition.BillingAcquisitionStrategy;
import com.AccountReceivableManagement.validator.billing_data_acquisition.BillingAcquisitionValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Confirm-and-refresh of a not-yet-taxed Billing Snapshot: the preview writes nothing, the confirm applies
 * exactly what was previewed, and a snapshot that has been taxed or invoiced is refused outright.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BillingSnapshotRefreshTest {

    @Mock
    private BillingSnapshotRepository billingSnapshotRepository;
    @Mock
    private BillingConfigurationIntegration billingConfigurationIntegration;
    @Mock
    private ProjectMasterDataService projectMasterDataService;
    @Mock
    private CurrencyMasterRepository currencyMasterRepository;
    @Mock
    private ProjectMasterReferenceRepository projectMasterReferenceRepository;
    @Mock
    private TaxRegionMasterRepository taxRegionMasterRepository;
    @Mock
    private BillingAcquisitionStrategy timeAndMaterialStrategy;
    @Mock
    private BillingAcquisitionService billingAcquisitionService;
    @Mock
    private PlatformTransactionManager transactionManager;
    @Mock
    private com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotItemRepository
            billingSnapshotItemRepository;
    @Mock
    private com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository invoiceRepository;

    private final BillingSnapshotBuilder billingSnapshotBuilder = new BillingSnapshotBuilder();
    private final BillingSnapshotMapper billingSnapshotMapper = new BillingSnapshotMapper();

    private BillingSnapshotServiceImpl service;

    private static final Long PROJECT_ID = 23L;
    private static final LocalDate PERIOD_START = LocalDate.of(2026, 11, 16);
    private static final LocalDate PERIOD_END = LocalDate.of(2026, 11, 22);

    private UUID snapshotId;
    private UUID configurationId;
    private BillingConfigurationResponseDto configuration;

    @BeforeEach
    void setUp() {
        when(timeAndMaterialStrategy.getSupportedBillingType()).thenReturn(BillingType.TIME_AND_MATERIAL);

        service = new BillingSnapshotServiceImpl(
                billingSnapshotRepository,
                billingConfigurationIntegration,
                projectMasterDataService,
                new BillingAcquisitionValidator(billingSnapshotItemRepository),
                billingSnapshotBuilder,
                billingSnapshotMapper,
                currencyMasterRepository,
                projectMasterReferenceRepository,
                taxRegionMasterRepository,
                List.of(timeAndMaterialStrategy),
                billingAcquisitionService,
                transactionManager,
                invoiceRepository);

        snapshotId = UUID.randomUUID();
        configurationId = UUID.randomUUID();

        configuration = BillingConfigurationResponseDto.builder()
                .billingConfigurationId(configurationId)
                .billingType(BillingType.TIME_AND_MATERIAL)
                .billingTypeName("Timesheet Based")
                .currencyCode("USD")
                .taxRegionCode("DOM")
                .approved(true)
                .build();
        when(billingConfigurationIntegration.getApprovedBillingConfigurationById(configurationId))
                .thenReturn(configuration);

        // Nothing invoiced unless a test says otherwise.
        when(invoiceRepository.existsByBillingSnapshotId(any())).thenReturn(false);
    }

    // ---------------------------------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------------------------------

    /** The stored batch: one approved timesheet, 8h x 800 = 6,400, awaiting tax. */
    private BillingSnapshot snapshotAwaitingTax() {
        BillingSnapshotItem stored = BillingSnapshotItem.builder()
                .billingSnapshotItemId(UUID.randomUUID())
                .itemType(BillingItemType.TIME_ENTRY)
                .itemName("Jane Doe")
                .sourceReferenceId("TMS-001")
                .billedSourceReferenceId("TMS-001")
                .quantity(BigDecimal.valueOf(8))
                .rate(BigDecimal.valueOf(800))
                .amount(new BigDecimal("6400.00"))
                .workDate(LocalDate.of(2026, 11, 17))
                .approvalStatus("APPROVED")
                .role("Developer")
                .resourceName("Jane Doe")
                .resourceId(1L)
                .build();

        return BillingSnapshot.builder()
                .id(snapshotId)
                .snapshotNumber("BS-20261122120000-A1B2C3D4")
                .batchSequence(1)
                .billingConfigurationId(configurationId)
                .clientId(UUID.randomUUID())
                .projectId(PROJECT_ID)
                .billingPeriodStart(PERIOD_START)
                .billingPeriodEnd(PERIOD_END)
                .status(BillingSnapshotStatus.READY_FOR_TAX)
                .subtotal(new BigDecimal("6400.00"))
                .expenseAmount(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("6400.00"))
                .items(new ArrayList<>(List.of(stored)))
                .build();
    }

    private TimesheetDto timesheet(String sourceReferenceId, String resourceName, long resourceId,
                                   int day, BigDecimal hours) {
        return TimesheetDto.builder()
                .resourceId(resourceId)
                .resourceName(resourceName)
                .sourceReferenceId(sourceReferenceId)
                .workDate(LocalDate.of(2026, 11, day))
                .hours(hours)
                .hourlyRate(BigDecimal.valueOf(800))
                .role("Developer")
                .approvalStatus("APPROVED")
                .approved(true)
                .billable(true)
                .build();
    }

    /** The timesheet already on the snapshot, re-acquired unchanged. */
    private TimesheetDto unchangedTimesheet() {
        return timesheet("TMS-001", "Jane Doe", 1L, 17, BigDecimal.valueOf(8));
    }

    /** A timesheet approved after the batch was acquired: 4h x 800 = 3,200. */
    private TimesheetDto newlyApprovedTimesheet() {
        return timesheet("TMS-002", "John Roe", 2L, 19, BigDecimal.valueOf(4));
    }

    private void stubAcquisition(TimesheetDto... timesheets) {
        when(timeAndMaterialStrategy.acquire(eq(configuration), any(BillingSnapshotCreateRequestDto.class),
                eq(AcquisitionScope.rebuildOf(snapshotId))))
                .thenReturn(BillingAcquisitionResultDto.builder()
                        .billingConfigurationId(configurationId)
                        .timesheets(List.of(timesheets))
                        .build());
    }

    // ---------------------------------------------------------------------------------------------
    // Guards
    // ---------------------------------------------------------------------------------------------

    @ParameterizedTest
    @EnumSource(value = BillingSnapshotStatus.class,
            names = {"IN_PROGRESS", "IN_TAX", "TAX_COMPLETED", "INVOICED", "CANCELLED"})
    void preview_refusesAnySnapshotThatIsNotReadyForTax(BillingSnapshotStatus status) {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        snapshot.setStatus(status);
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));

        ApiResponse<SnapshotRefreshPreviewDto> response = service.previewSnapshotRefresh(snapshotId);

        assertThat(response.isSuccess()).isTrue();
        SnapshotRefreshPreviewDto preview = response.getData();
        assertThat(preview.isRefreshAllowed()).isFalse();
        assertThat(preview.getBlockingReason())
                .contains(status.name())
                .contains("READY_FOR_TAX")
                .contains("new billing batch");
        assertThat(preview.getConfirmationToken()).isNull();

        // The source systems are never called for a snapshot that cannot be refreshed.
        verify(timeAndMaterialStrategy, never()).acquire(any(), any(), any());
        verify(billingSnapshotRepository, never()).save(any());
    }

    @Test
    void preview_refusesASnapshotThatAlreadyHasAnInvoice() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        when(invoiceRepository.existsByBillingSnapshotId(snapshotId)).thenReturn(true);

        SnapshotRefreshPreviewDto preview = service.previewSnapshotRefresh(snapshotId).getData();

        assertThat(preview.isRefreshAllowed()).isFalse();
        assertThat(preview.getBlockingReason()).contains("invoice has already been generated");
        verify(timeAndMaterialStrategy, never()).acquire(any(), any(), any());
    }

    @Test
    void confirm_refusesWhenTheSnapshotWasTaxedBetweenPreviewAndConfirm() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        stubAcquisition(unchangedTimesheet(), newlyApprovedTimesheet());

        String token = service.previewSnapshotRefresh(snapshotId).getData().getConfirmationToken();

        // Tax ran in between.
        snapshot.setStatus(BillingSnapshotStatus.TAX_COMPLETED);

        ApiResponse<BillingSnapshotResponseDto> response = service.confirmSnapshotRefresh(snapshotId, token);

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).contains("TAX_COMPLETED").contains("READY_FOR_TAX");
        assertThat(snapshot.getItems()).hasSize(1);
        verify(billingSnapshotRepository, never()).save(any());
    }

    // ---------------------------------------------------------------------------------------------
    // Preview
    // ---------------------------------------------------------------------------------------------

    @Test
    void preview_reportsNewlyApprovedWorkAndWritesNothing() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        stubAcquisition(unchangedTimesheet(), newlyApprovedTimesheet());

        SnapshotRefreshPreviewDto preview = service.previewSnapshotRefresh(snapshotId).getData();

        assertThat(preview.isRefreshAllowed()).isTrue();
        assertThat(preview.isChanged()).isTrue();
        assertThat(preview.getAddedLineCount()).isEqualTo(1);
        assertThat(preview.getRemovedLineCount()).isZero();
        assertThat(preview.getRepricedLineCount()).isZero();
        assertThat(preview.getCurrentTotalAmount()).isEqualByComparingTo("6400.00");
        assertThat(preview.getRevisedSubtotal()).isEqualByComparingTo("9600.00");
        assertThat(preview.getRevisedTotalAmount()).isEqualByComparingTo("9600.00");
        assertThat(preview.getChanges()).singleElement().asString().contains("TMS-002").contains("added");
        assertThat(preview.getConfirmationToken()).isNotBlank();
        assertThat(preview.getStatus()).isEqualTo(BillingSnapshotStatus.READY_FOR_TAX);

        // Strictly read-only: the stored snapshot is exactly as it was.
        assertThat(snapshot.getItems()).hasSize(1);
        assertThat(snapshot.getSubtotal()).isEqualByComparingTo("6400.00");
        assertThat(snapshot.getTotalAmount()).isEqualByComparingTo("6400.00");
        verify(billingSnapshotRepository, never()).save(any());
        verify(billingSnapshotRepository, never()).flush();
    }

    @Test
    void preview_reportsNoChangeWhenTheSourceSystemsStillHoldTheSameWork() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        stubAcquisition(unchangedTimesheet());

        SnapshotRefreshPreviewDto preview = service.previewSnapshotRefresh(snapshotId).getData();

        assertThat(preview.isRefreshAllowed()).isTrue();
        assertThat(preview.isChanged()).isFalse();
        assertThat(preview.getChanges()).isEmpty();
        assertThat(preview.getAddedLineCount()).isZero();
        assertThat(preview.getRepricedLineCount()).isZero();
        assertThat(preview.getSummary()).contains("No change");
        assertThat(preview.getConfirmationToken()).isNotBlank();
    }

    @Test
    void preview_reportsRepricedAndRemovedLinesRatherThanFailing() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        snapshot.getItems().add(BillingSnapshotItem.builder()
                .billingSnapshotItemId(UUID.randomUUID())
                .itemType(BillingItemType.TIME_ENTRY)
                .itemName("John Roe")
                .sourceReferenceId("TMS-009")
                .billedSourceReferenceId("TMS-009")
                .quantity(BigDecimal.valueOf(2))
                .rate(BigDecimal.valueOf(800))
                .amount(new BigDecimal("1600.00"))
                .workDate(LocalDate.of(2026, 11, 20))
                .approvalStatus("APPROVED")
                .role("Developer")
                .resourceName("John Roe")
                .resourceId(2L)
                .build());
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));

        // TMS-001 corrected from 8h to 6h; TMS-009 withdrawn at source.
        stubAcquisition(timesheet("TMS-001", "Jane Doe", 1L, 17, BigDecimal.valueOf(6)));

        SnapshotRefreshPreviewDto preview = service.previewSnapshotRefresh(snapshotId).getData();

        assertThat(preview.getRepricedLineCount()).isEqualTo(1);
        assertThat(preview.getRemovedLineCount()).isEqualTo(1);
        assertThat(preview.getAddedLineCount()).isZero();
        assertThat(preview.getRevisedTotalAmount()).isEqualByComparingTo("4800.00");
        assertThat(preview.getChanges())
                .anySatisfy(change -> assertThat(change).contains("TMS-001").contains("re-priced"))
                .anySatisfy(change -> assertThat(change).contains("TMS-009").contains("removed"));
    }

    @Test
    void preview_reportsAnAcquisitionFailureAsABlockingReasonRatherThanAnError() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));

        // An unapproved timesheet fails validation, exactly as it would at first acquisition.
        TimesheetDto unapproved = unchangedTimesheet();
        unapproved.setApproved(false);
        stubAcquisition(unapproved);

        SnapshotRefreshPreviewDto preview = service.previewSnapshotRefresh(snapshotId).getData();

        assertThat(preview.isRefreshAllowed()).isFalse();
        assertThat(preview.getBlockingReason()).contains("TMS-001").contains("not approved");
        assertThat(snapshot.getItems()).hasSize(1);
        verify(billingSnapshotRepository, never()).save(any());
    }

    // ---------------------------------------------------------------------------------------------
    // Confirm
    // ---------------------------------------------------------------------------------------------

    @Test
    void confirm_appliesExactlyWhatWasPreviewedAndLeavesTheSnapshotReadyForTax() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        when(billingSnapshotRepository.save(any(BillingSnapshot.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        stubAcquisition(unchangedTimesheet(), newlyApprovedTimesheet());

        SnapshotRefreshPreviewDto preview = service.previewSnapshotRefresh(snapshotId).getData();
        ApiResponse<BillingSnapshotResponseDto> response =
                service.confirmSnapshotRefresh(snapshotId, preview.getConfirmationToken());

        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getMessage()).contains("1 added").contains("6400.00 -> 9600.00");

        // Same row, now carrying both timesheets.
        assertThat(snapshot.getItems()).hasSize(2);
        assertThat(snapshot.getItems()).allSatisfy(item ->
                assertThat(item.getBillingSnapshot()).isSameAs(snapshot));
        assertThat(snapshot.getItems()).extracting(BillingSnapshotItem::getSourceReferenceId)
                .containsExactlyInAnyOrder("TMS-001", "TMS-002");
        // Each line still claims its source record, so no other batch can bill it.
        assertThat(snapshot.getItems()).extracting(BillingSnapshotItem::getBilledSourceReferenceId)
                .containsExactlyInAnyOrder("TMS-001", "TMS-002");

        assertThat(snapshot.getSubtotal()).isEqualByComparingTo("9600.00");
        assertThat(snapshot.getTotalAmount()).isEqualByComparingTo("9600.00");

        // Identity and lifecycle untouched: tax and invoicing proceed exactly as before.
        assertThat(snapshot.getStatus()).isEqualTo(BillingSnapshotStatus.READY_FOR_TAX);
        assertThat(snapshot.getId()).isEqualTo(snapshotId);
        assertThat(snapshot.getSnapshotNumber()).isEqualTo("BS-20261122120000-A1B2C3D4");
        assertThat(snapshot.getBatchSequence()).isEqualTo(1);
        assertThat(snapshot.getBillingPeriodStart()).isEqualTo(PERIOD_START);
        assertThat(snapshot.getBillingPeriodEnd()).isEqualTo(PERIOD_END);

        // Old items are flushed away before the refreshed ones re-claim the same source records.
        verify(billingSnapshotRepository).flush();
        verify(billingSnapshotRepository).save(snapshot);
    }

    @Test
    void confirm_refusesATokenThatDoesNotMatchTheCurrentSourceData() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        stubAcquisition(unchangedTimesheet(), newlyApprovedTimesheet());

        ApiResponse<BillingSnapshotResponseDto> response =
                service.confirmSnapshotRefresh(snapshotId, "not-the-previewed-token");

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).contains("changed since this refresh was previewed");
        assertThat(snapshot.getItems()).hasSize(1);
        assertThat(snapshot.getTotalAmount()).isEqualByComparingTo("6400.00");
        verify(billingSnapshotRepository, never()).save(any());
    }

    @Test
    void confirm_refusesWhenTheSourceDataMovedBetweenPreviewAndConfirm() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        stubAcquisition(unchangedTimesheet(), newlyApprovedTimesheet());

        String token = service.previewSnapshotRefresh(snapshotId).getData().getConfirmationToken();

        // A third timesheet was approved after the user saw the preview.
        Mockito.reset(timeAndMaterialStrategy);
        when(timeAndMaterialStrategy.getSupportedBillingType()).thenReturn(BillingType.TIME_AND_MATERIAL);
        stubAcquisition(unchangedTimesheet(), newlyApprovedTimesheet(),
                timesheet("TMS-003", "Ann Poe", 3L, 20, BigDecimal.valueOf(5)));

        ApiResponse<BillingSnapshotResponseDto> response = service.confirmSnapshotRefresh(snapshotId, token);

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).contains("changed since this refresh was previewed");
        assertThat(snapshot.getItems()).hasSize(1);
        verify(billingSnapshotRepository, never()).save(any());
    }

    @Test
    void confirm_writesNothingWhenThePreviewFoundNoChange() {
        BillingSnapshot snapshot = snapshotAwaitingTax();
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        stubAcquisition(unchangedTimesheet());

        SnapshotRefreshPreviewDto preview = service.previewSnapshotRefresh(snapshotId).getData();
        ApiResponse<BillingSnapshotResponseDto> response =
                service.confirmSnapshotRefresh(snapshotId, preview.getConfirmationToken());

        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getMessage()).contains("already up to date");
        assertThat(snapshot.getItems()).hasSize(1);
        // No pointless re-claim of the same source records.
        verify(billingSnapshotRepository, never()).save(any());
        verify(billingSnapshotRepository, never()).flush();
    }

    @Test
    void confirm_requiresAConfirmationToken() {
        ApiResponse<BillingSnapshotResponseDto> response = service.confirmSnapshotRefresh(snapshotId, "  ");

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).contains("confirmation token");
        verify(billingSnapshotRepository, never()).findById(any());
    }

    @Test
    void preview_reportsAnUnknownSnapshotAsAFailure() {
        when(billingSnapshotRepository.findById(snapshotId)).thenReturn(Optional.empty());

        ApiResponse<SnapshotRefreshPreviewDto> response = service.previewSnapshotRefresh(snapshotId);

        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getMessage()).contains("not found");
    }
}
