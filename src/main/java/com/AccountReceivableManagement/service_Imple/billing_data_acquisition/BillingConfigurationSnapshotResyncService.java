package com.AccountReceivableManagement.service_Imple.billing_data_acquisition;

import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingPeriodAcquisitionDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingPeriodDiscoveryResponseDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingPeriodReadiness;
import com.AccountReceivableManagement.dto.billing_data_acquisition.IncrementalBatchRequestDto;
import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingPeriodDto;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl;
import com.AccountReceivableManagement.service_interface.billing_data_acquisition.BillingPeriodAcquisitionService;
import com.AccountReceivableManagement.service_interface.billing_data_acquisition.BillingSnapshotService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Keeps a configuration's Billing Snapshots in step with its Effective From / Effective To.
 *
 * <p>Effective From anchors the whole billing calendar and Effective To closes it, so moving either one
 * re-cuts or drops billing periods that have already been acquired. A snapshot of a period the
 * configuration no longer has is stale: it would be invoiced for days the configuration no longer covers,
 * and its claims on the underlying timesheets and expenses would keep those records out of the periods of
 * the new window. Such snapshots are cancelled (which releases their claims), and the periods of the new
 * window are acquired again.
 *
 * <p>The two halves cannot happen at the same moment. Editing an approved configuration sends it back to
 * PENDING_APPROVAL, and acquisition only ever runs against an APPROVED configuration - so the stale
 * snapshots are cancelled at the edit, the configuration is marked
 * {@link BillingConfiguration#getSnapshotResyncPending() snapshotResyncPending}, and the re-acquisition
 * runs when that edit is approved.
 *
 * <p>A snapshot that has been invoiced is never cancelled: the client has already been billed from it.
 * It is left as it is, with its claims intact, and reported in the log; the records it holds therefore
 * stay out of the new periods, which is what keeps the same day from being billed twice.
 */
@Slf4j
@Service
public class BillingConfigurationSnapshotResyncService {

    private final BillingSnapshotRepository billingSnapshotRepository;
    private final InvoiceRepository invoiceRepository;
    private final BillingSnapshotService billingSnapshotService;
    private final BillingPeriodAcquisitionService billingPeriodAcquisitionService;
    private final BillingOccurrenceServiceImpl billingOccurrenceService;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public BillingConfigurationSnapshotResyncService(
            BillingSnapshotRepository billingSnapshotRepository,
            InvoiceRepository invoiceRepository,
            @Lazy BillingSnapshotService billingSnapshotService,
            @Lazy BillingPeriodAcquisitionService billingPeriodAcquisitionService,
            @Lazy BillingOccurrenceServiceImpl billingOccurrenceService,
            ApplicationEventPublisher eventPublisher) {

        this(billingSnapshotRepository, invoiceRepository, billingSnapshotService,
                billingPeriodAcquisitionService, billingOccurrenceService, eventPublisher,
                Clock.systemDefaultZone());
    }

    BillingConfigurationSnapshotResyncService(
            BillingSnapshotRepository billingSnapshotRepository,
            InvoiceRepository invoiceRepository,
            BillingSnapshotService billingSnapshotService,
            BillingPeriodAcquisitionService billingPeriodAcquisitionService,
            BillingOccurrenceServiceImpl billingOccurrenceService,
            ApplicationEventPublisher eventPublisher,
            Clock clock) {

        this.billingSnapshotRepository = billingSnapshotRepository;
        this.invoiceRepository = invoiceRepository;
        this.billingSnapshotService = billingSnapshotService;
        this.billingPeriodAcquisitionService = billingPeriodAcquisitionService;
        this.billingOccurrenceService = billingOccurrenceService;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    /** Published when an approved configuration still owes the re-acquisition of its new billing periods. */
    public record SnapshotResyncRequiredEvent(UUID billingConfigurationId) {
    }

    // ============================================================= edit time

    /**
     * Cancels the snapshots that the configuration's new Effective From / Effective To leaves stale, and
     * marks the configuration for re-acquisition on its next approval. Call it after the new dates have
     * been set on {@code configuration} but while the caller still holds it, so the
     * {@code snapshotResyncPending} flag is saved with the rest of the edit.
     *
     * @param previousFrom Effective From as it was before this edit
     * @param previousTo   Effective To as it was before this edit
     * @return how many snapshots were cancelled
     */
    @Transactional
    public int cancelSnapshotsStaleAfterEffectiveDateChange(BillingConfiguration configuration,
                                                            LocalDate previousFrom,
                                                            LocalDate previousTo) {

        if (configuration == null || configuration.getBillingConfigurationId() == null) {
            return 0;
        }
        LocalDate newFrom = configuration.getEffectiveFrom();
        LocalDate newTo = configuration.getEffectiveTo();

        if (Objects.equals(previousFrom, newFrom) && Objects.equals(previousTo, newTo)) {
            return 0;
        }

        UUID configurationId = configuration.getBillingConfigurationId();
        List<BillingSnapshot> live = liveSnapshots(configurationId);
        if (live.isEmpty()) {
            // Nothing has been acquired against this configuration yet, so the new window simply applies.
            return 0;
        }

        /*
         * Moving Effective From re-cuts every period of the schedule (a weekly configuration anchored on
         * 3 Dec bills 3-9 Dec; anchored on 1 Dec it bills 1-7 Dec), so every live snapshot is stale. Only
         * a move back by a whole number of periods leaves the existing boundaries where they are.
         */
        boolean reCutsEveryPeriod = !Objects.equals(previousFrom, newFrom)
                && !billingOccurrenceService.preservesPeriodBoundaries(
                        previousFrom, newFrom, configuration.getBillingFrequency());

        List<BillingSnapshot> stale = live.stream()
                .filter(snapshot -> reCutsEveryPeriod || !withinWindow(snapshot, newFrom, newTo))
                .toList();

        int cancelled = cancelAll(stale, "Effective dates changed from "
                + describe(previousFrom) + ".." + describe(previousTo) + " to "
                + describe(newFrom) + ".." + describe(newTo));

        // Even when nothing could be cancelled, the new window's periods still have to be acquired.
        configuration.setSnapshotResyncPending(Boolean.TRUE);

        log.info("[SnapshotResyncScheduled] configurationId={} effectiveDates {}..{} -> {}..{}, "
                        + "liveSnapshots={}, stale={}, cancelled={}",
                configurationId, describe(previousFrom), describe(previousTo),
                describe(newFrom), describe(newTo), live.size(), stale.size(), cancelled);

        return cancelled;
    }

    // ========================================================= approval time

    /**
     * Requests the re-acquisition owed by an earlier effective-date change, and clears the flag on
     * {@code configuration} so the caller saves it cleared. The acquisition itself reads the source
     * systems, so it runs after the approval has committed ({@link #onSnapshotResyncRequired}) and can
     * never roll an approval back.
     *
     * @return true when a re-acquisition was requested
     */
    public boolean requestResyncIfPending(BillingConfiguration configuration) {
        if (configuration == null || !Boolean.TRUE.equals(configuration.getSnapshotResyncPending())) {
            return false;
        }
        configuration.setSnapshotResyncPending(Boolean.FALSE);

        if (!isTimeAndMaterial(configuration.getBillingType())) {
            /*
             * The stale snapshots have already been cancelled. What replaces them is driven by the
             * Billing Occurrences this approval reconciles, not by period discovery.
             */
            log.info("[SnapshotResyncSkipped] configurationId={} is not Time & Material; its new window "
                            + "is billed from its reconciled Billing Occurrences.",
                    configuration.getBillingConfigurationId());
            return false;
        }

        eventPublisher.publishEvent(
                new SnapshotResyncRequiredEvent(configuration.getBillingConfigurationId()));
        return true;
    }

    /**
     * Cancels any snapshot whose period is not one of the approved schedule's periods, then acquires
     * every started period that has newly eligible records. Runs in its own transaction after the
     * approval has committed: a source system that cannot be read costs the configuration its
     * re-acquisition, not its approval.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onSnapshotResyncRequired(SnapshotResyncRequiredEvent event) {
        UUID configurationId = event.billingConfigurationId();
        try {
            resyncNow(configurationId);
        } catch (RuntimeException ex) {
            log.error("[SnapshotResyncFailed] configurationId={} - the configuration stays approved; "
                            + "acquire its billing periods from the acquisition workspace. Cause: {}",
                    configurationId, ex.getMessage(), ex);
        }
    }

    /**
     * The re-acquisition itself, separated from the event plumbing so it can be called directly (tests,
     * a manual replay). Only Time &amp; Material bills period by period; other billing types bill from
     * their Billing Occurrences, which approval reconciles on its own.
     */
    public void resyncNow(UUID configurationId) {
        List<BillingPeriodDto> periods =
                billingOccurrenceService.resolveTimeAndMaterialBillingPeriods(configurationId,
                        LocalDate.now(clock));

        cancelSnapshotsOutsideSchedule(configurationId, periods);
        acquireReadyPeriods(configurationId);
    }

    /**
     * Whether this configuration bills period by period, and so has snapshots that an effective-date
     * change re-cuts. Other billing types are driven by Billing Occurrences.
     */
    public static boolean isTimeAndMaterial(BillingTypeMaster billingType) {
        return com.AccountReceivableManagement.util.TmRateCardRules.isTimeAndMaterial(billingType);
    }

    // =============================================================== helpers

    /** Second pass, against the approved schedule: a period that no longer exists cannot be billed. */
    private void cancelSnapshotsOutsideSchedule(UUID configurationId, List<BillingPeriodDto> periods) {
        Set<String> scheduled = periods.stream()
                .map(period -> key(period.getPeriodStartDate(), period.getPeriodEndDate()))
                .collect(Collectors.toSet());

        List<BillingSnapshot> stale = liveSnapshots(configurationId).stream()
                .filter(snapshot -> !scheduled.contains(
                        key(snapshot.getBillingPeriodStart(), snapshot.getBillingPeriodEnd())))
                .toList();

        cancelAll(stale, "Billing period is no longer one of this configuration's periods");
    }

    /** Acquires every started period that has newly eligible, valid records as a new batch. */
    private void acquireReadyPeriods(UUID configurationId) {
        BillingPeriodDiscoveryResponseDto discovery =
                billingPeriodAcquisitionService.discoverPeriods(configurationId, true);

        List<BillingPeriodAcquisitionDto> ready = discovery.getPeriods() == null
                ? List.of()
                : discovery.getPeriods().stream()
                        .filter(period -> period.getReadiness() == BillingPeriodReadiness.READY)
                        .toList();

        for (BillingPeriodAcquisitionDto period : ready) {
            try {
                ApiResponse<?> response = billingPeriodAcquisitionService.acquireBatch(configurationId,
                        IncrementalBatchRequestDto.builder()
                                .billingPeriodStart(period.getBillingPeriodStart())
                                .billingPeriodEnd(period.getBillingPeriodEnd())
                                .build());

                log.info("[SnapshotResyncAcquired] configurationId={} period={}..{} success={} message={}",
                        configurationId, period.getBillingPeriodStart(), period.getBillingPeriodEnd(),
                        response != null && response.isSuccess(),
                        response == null ? null : response.getMessage());

            } catch (RuntimeException ex) {
                // One period that cannot be acquired must not stop the others.
                log.error("[SnapshotResyncPeriodFailed] configurationId={} period={}..{} cause={}",
                        configurationId, period.getBillingPeriodStart(), period.getBillingPeriodEnd(),
                        ex.getMessage(), ex);
            }
        }
    }

    private List<BillingSnapshot> liveSnapshots(UUID configurationId) {
        return billingSnapshotRepository
                .findAllByBillingConfigurationIdOrderByBillingPeriodStartDesc(configurationId).stream()
                .filter(snapshot -> snapshot.getStatus() != BillingSnapshotStatus.CANCELLED)
                .toList();
    }

    private int cancelAll(List<BillingSnapshot> stale, String reason) {
        int cancelled = 0;
        for (BillingSnapshot snapshot : stale) {
            if (isBilledToClient(snapshot)) {
                log.warn("[SnapshotResyncKept] snapshotId={} snapshotNumber={} period={}..{} is invoiced "
                                + "and was kept with its claims. {}.",
                        snapshot.getId(), snapshot.getSnapshotNumber(), snapshot.getBillingPeriodStart(),
                        snapshot.getBillingPeriodEnd(), reason);
                continue;
            }
            billingSnapshotService.cancelBillingSnapshot(snapshot.getId());
            cancelled++;
            log.info("[SnapshotResyncCancelled] snapshotId={} snapshotNumber={} period={}..{}. {}.",
                    snapshot.getId(), snapshot.getSnapshotNumber(), snapshot.getBillingPeriodStart(),
                    snapshot.getBillingPeriodEnd(), reason);
        }
        return cancelled;
    }

    private boolean isBilledToClient(BillingSnapshot snapshot) {
        return snapshot.getStatus() == BillingSnapshotStatus.INVOICED
                || (invoiceRepository != null && invoiceRepository.existsByBillingSnapshotId(snapshot.getId()));
    }

    /** A snapshot belongs to the window only if the whole of its period does. */
    private static boolean withinWindow(BillingSnapshot snapshot, LocalDate from, LocalDate to) {
        if (from != null && snapshot.getBillingPeriodStart() != null
                && snapshot.getBillingPeriodStart().isBefore(from)) {
            return false;
        }
        return to == null || snapshot.getBillingPeriodEnd() == null
                || !snapshot.getBillingPeriodEnd().isAfter(to);
    }

    private static String key(LocalDate start, LocalDate end) {
        return start + ".." + end;
    }

    private static String describe(LocalDate date) {
        return date == null ? "open-ended" : date.toString();
    }
}
