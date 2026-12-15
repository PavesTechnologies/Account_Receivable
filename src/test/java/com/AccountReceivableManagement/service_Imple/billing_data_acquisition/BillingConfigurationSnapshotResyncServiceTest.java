package com.AccountReceivableManagement.service_Imple.billing_data_acquisition;

import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingPeriodAcquisitionDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingPeriodDiscoveryResponseDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingPeriodReadiness;
import com.AccountReceivableManagement.dto.billing_data_acquisition.IncrementalBatchRequestDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingPeriodDto;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingFrequencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl;
import com.AccountReceivableManagement.service_interface.billing_data_acquisition.BillingPeriodAcquisitionService;
import com.AccountReceivableManagement.service_interface.billing_data_acquisition.BillingSnapshotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A changed Effective From / Effective To must leave no snapshot billing a period the configuration no
 * longer has, and must not touch a snapshot the client has already been invoiced from.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BillingConfigurationSnapshotResyncServiceTest {

    @Mock private BillingSnapshotRepository billingSnapshotRepository;
    @Mock private InvoiceRepository invoiceRepository;
    @Mock private BillingSnapshotService billingSnapshotService;
    @Mock private BillingPeriodAcquisitionService billingPeriodAcquisitionService;
    @Mock private BillingOccurrenceServiceImpl billingOccurrenceService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private BillingConfigurationSnapshotResyncService service;

    private final UUID configurationId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new BillingConfigurationSnapshotResyncService(
                billingSnapshotRepository, invoiceRepository, billingSnapshotService,
                billingPeriodAcquisitionService, billingOccurrenceService, eventPublisher,
                Clock.fixed(LocalDate.of(2026, 12, 11).atStartOfDay().toInstant(ZoneOffset.UTC),
                        ZoneOffset.UTC));
    }

    // =========================================================== edit time

    @Test
    void unchangedDates_leaveEverySnapshotAlone() {
        BillingConfiguration configuration = configuration(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        int cancelled = service.cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        assertThat(cancelled).isZero();
        assertThat(configuration.getSnapshotResyncPending()).isNull();
        verifyNoInteractions(billingSnapshotService);
    }

    @Test
    void shortenedWindow_cancelsOnlyTheSnapshotsBeyondTheNewEffectiveTo() {
        BillingSnapshot inside = snapshot(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7),
                BillingSnapshotStatus.READY_FOR_TAX);
        BillingSnapshot beyond = snapshot(LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 14),
                BillingSnapshotStatus.READY_FOR_TAX);
        when(billingSnapshotRepository.findAllByBillingConfigurationIdOrderByBillingPeriodStartDesc(configurationId))
                .thenReturn(List.of(beyond, inside));
        when(billingOccurrenceService.preservesPeriodBoundaries(any(), any(), any())).thenReturn(true);

        BillingConfiguration configuration = configuration(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));

        int cancelled = service.cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        assertThat(cancelled).isEqualTo(1);
        verify(billingSnapshotService).cancelBillingSnapshot(beyond.getId());
        verify(billingSnapshotService, never()).cancelBillingSnapshot(inside.getId());
        assertThat(configuration.getSnapshotResyncPending()).isTrue();
    }

    @Test
    void movedEffectiveFrom_reCutsEveryPeriod_soEveryLiveSnapshotIsCancelled() {
        BillingSnapshot first = snapshot(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9),
                BillingSnapshotStatus.READY_FOR_TAX);
        BillingSnapshot second = snapshot(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 16),
                BillingSnapshotStatus.IN_PROGRESS);
        when(billingSnapshotRepository.findAllByBillingConfigurationIdOrderByBillingPeriodStartDesc(configurationId))
                .thenReturn(List.of(second, first));
        // A weekly schedule moved from 3 Dec to 1 Dec does not land on the existing boundaries.
        when(billingOccurrenceService.preservesPeriodBoundaries(any(), any(), any())).thenReturn(false);

        BillingConfiguration configuration = configuration(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        int cancelled = service.cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 31));

        assertThat(cancelled).isEqualTo(2);
        verify(billingSnapshotService).cancelBillingSnapshot(first.getId());
        verify(billingSnapshotService).cancelBillingSnapshot(second.getId());
        assertThat(configuration.getSnapshotResyncPending()).isTrue();
    }

    @Test
    void invoicedSnapshot_isKeptWithItsClaims() {
        BillingSnapshot invoiced = snapshot(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7),
                BillingSnapshotStatus.INVOICED);
        BillingSnapshot ready = snapshot(LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 14),
                BillingSnapshotStatus.READY_FOR_TAX);
        when(billingSnapshotRepository.findAllByBillingConfigurationIdOrderByBillingPeriodStartDesc(configurationId))
                .thenReturn(List.of(ready, invoiced));
        when(billingOccurrenceService.preservesPeriodBoundaries(any(), any(), any())).thenReturn(false);

        BillingConfiguration configuration = configuration(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 31));

        int cancelled = service.cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        assertThat(cancelled).isEqualTo(1);
        verify(billingSnapshotService).cancelBillingSnapshot(ready.getId());
        verify(billingSnapshotService, never()).cancelBillingSnapshot(invoiced.getId());
        // The re-acquisition is still owed: the new window has periods nothing has acquired.
        assertThat(configuration.getSnapshotResyncPending()).isTrue();
    }

    @Test
    void cancelledSnapshotsAreNotCancelledAgain() {
        BillingSnapshot alreadyCancelled = snapshot(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7),
                BillingSnapshotStatus.CANCELLED);
        when(billingSnapshotRepository.findAllByBillingConfigurationIdOrderByBillingPeriodStartDesc(configurationId))
                .thenReturn(List.of(alreadyCancelled));

        BillingConfiguration configuration = configuration(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 31));

        int cancelled = service.cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        assertThat(cancelled).isZero();
        // Nothing live was ever acquired under the old window, so nothing is owed.
        assertThat(configuration.getSnapshotResyncPending()).isNull();
        verifyNoInteractions(billingSnapshotService);
    }

    // ======================================================= approval time

    @Test
    void approvingAnEffectiveDateChange_requestsTheReAcquisitionAndClearsTheFlag() {
        BillingConfiguration configuration = configuration(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        configuration.setSnapshotResyncPending(Boolean.TRUE);

        assertThat(service.requestResyncIfPending(configuration)).isTrue();

        assertThat(configuration.getSnapshotResyncPending()).isFalse();
        ArgumentCaptor<BillingConfigurationSnapshotResyncService.SnapshotResyncRequiredEvent> event =
                ArgumentCaptor.forClass(
                        BillingConfigurationSnapshotResyncService.SnapshotResyncRequiredEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().billingConfigurationId()).isEqualTo(configurationId);
    }

    @Test
    void approvalWithNothingOwed_requestsNothing() {
        BillingConfiguration configuration = configuration(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));

        assertThat(service.requestResyncIfPending(configuration)).isFalse();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void nonTimeAndMaterialConfiguration_isBilledFromItsOccurrences_notFromPeriodDiscovery() {
        BillingConfiguration configuration = configuration(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31));
        configuration.setBillingType(BillingTypeMaster.builder().billingTypeName("Fixed Price").build());
        configuration.setSnapshotResyncPending(Boolean.TRUE);

        assertThat(service.requestResyncIfPending(configuration)).isFalse();

        assertThat(configuration.getSnapshotResyncPending()).isFalse();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void resyncCancelsSnapshotsOutsideTheNewScheduleAndAcquiresTheReadyPeriods() {
        BillingPeriodDto first = period(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));
        BillingPeriodDto second = period(LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 14));
        when(billingOccurrenceService.resolveTimeAndMaterialBillingPeriods(eq(configurationId), any()))
                .thenReturn(List.of(first, second));

        // Survives an old window: its period is not one of the new schedule's.
        BillingSnapshot offSchedule = snapshot(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 9),
                BillingSnapshotStatus.READY_FOR_TAX);
        BillingSnapshot onSchedule = snapshot(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7),
                BillingSnapshotStatus.READY_FOR_TAX);
        when(billingSnapshotRepository.findAllByBillingConfigurationIdOrderByBillingPeriodStartDesc(configurationId))
                .thenReturn(List.of(offSchedule, onSchedule));

        when(billingPeriodAcquisitionService.discoverPeriods(configurationId, true))
                .thenReturn(BillingPeriodDiscoveryResponseDto.builder()
                        .billingConfigurationId(configurationId)
                        .periods(List.of(
                                acquirable(first, BillingPeriodReadiness.READY),
                                acquirable(second, BillingPeriodReadiness.NO_NEW_ITEMS)))
                        .build());

        service.resyncNow(configurationId);

        verify(billingSnapshotService).cancelBillingSnapshot(offSchedule.getId());
        verify(billingSnapshotService, never()).cancelBillingSnapshot(onSchedule.getId());

        ArgumentCaptor<IncrementalBatchRequestDto> request =
                ArgumentCaptor.forClass(IncrementalBatchRequestDto.class);
        verify(billingPeriodAcquisitionService).acquireBatch(eq(configurationId), request.capture());
        assertThat(request.getValue().getBillingPeriodStart()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(request.getValue().getBillingPeriodEnd()).isEqualTo(LocalDate.of(2026, 12, 7));
    }

    // ============================================================= fixtures

    private BillingConfiguration configuration(LocalDate effectiveFrom, LocalDate effectiveTo) {
        BillingConfiguration configuration = new BillingConfiguration();
        configuration.setBillingConfigurationId(configurationId);
        configuration.setEffectiveFrom(effectiveFrom);
        configuration.setEffectiveTo(effectiveTo);
        configuration.setBillingType(BillingTypeMaster.builder().billingTypeName("Timesheet Based").build());
        configuration.setBillingFrequency(BillingFrequencyMaster.builder()
                .billingFrequencyName("Weekly")
                .build());
        return configuration;
    }

    private BillingSnapshot snapshot(LocalDate start, LocalDate end, BillingSnapshotStatus status) {
        BillingSnapshot snapshot = new BillingSnapshot();
        snapshot.setId(UUID.randomUUID());
        snapshot.setSnapshotNumber("BS-" + start);
        snapshot.setBillingConfigurationId(configurationId);
        snapshot.setBillingPeriodStart(start);
        snapshot.setBillingPeriodEnd(end);
        snapshot.setStatus(status);
        return snapshot;
    }

    private static BillingPeriodDto period(LocalDate start, LocalDate end) {
        return BillingPeriodDto.builder()
                .periodStartDate(start)
                .periodEndDate(end)
                .billingDate(end)
                .build();
    }

    private static BillingPeriodAcquisitionDto acquirable(BillingPeriodDto period,
                                                          BillingPeriodReadiness readiness) {
        return BillingPeriodAcquisitionDto.builder()
                .billingPeriodStart(period.getPeriodStartDate())
                .billingPeriodEnd(period.getPeriodEndDate())
                .readiness(readiness)
                .build();
    }
}
