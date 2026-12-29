package com.AccountReceivableManagement.service_Imple.billing_data_acquisition;

import com.AccountReceivableManagement.dto.billing_data_acquisition.AcquisitionPeriodDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingAcquisitionSummaryDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingDataAcquisitionResponseDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.LastBilledDto;
import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingAcquisition;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.AcquisitionNextAction;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.AcquisitionViewStatus;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingAcquisitionStatus;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingType;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.integration.billing_data_acquisition.BillingConfigurationIntegrationImpl;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingAcquisitionRepository;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingTypeMasterRepository;
import com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl;
import com.AccountReceivableManagement.service_interface.billing_data_acquisition.BillingDataAcquisitionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Fetches active billing configurations and reports, for each one, where it
 * stands in the billing period that is open <em>now</em>.
 *
 * <p>Status is derived at read time, never stored, and is period-scoped:
 *   - resolve the current billing period (the latest that has started today)
 *   - find that period's BillingAcquisition batch, and that batch's invoice
 *   - status = the invoice's state when one exists (INVOICED / SENT), otherwise
 *     the batch's own acquisition status (READY / PARTIALLY_READY)
 *   - no batch for the current period = NOT_ACQUIRED
 *   - unless a BillingSnapshot of that period exists with no acquisition record
 *     of its own (persisted, but recording the acquisition never happened):
 *     treated as acquired, with the period/snapshotId from that snapshot. This
 *     read path is side-effect free; the record is reconciled the next time
 *     POST /billing-snapshots is called for that period.
 *
 * <p>Two consequences worth stating, because the previous "latest record for the
 * configuration, any period" logic got both wrong:
 *   - a configuration whose last period was billed and sent reads NOT_ACQUIRED
 *     again as soon as the next period starts, with no row reset and last
 *     period's history intact (it is reported separately as {@code lastBilled});
 *   - "sent" is read from the invoice, which owns it, so the console cannot
 *     disagree with the invoice about whether the client was billed.
 */
@Slf4j
@Service
@Transactional(readOnly = true)
public class BillingDataAcquisitionServiceImpl implements BillingDataAcquisitionService {

    private final BillingConfigurationRepository billingConfigurationRepository;
    private final BillingAcquisitionRepository billingAcquisitionRepository;
    private final BillingSnapshotRepository billingSnapshotRepository;
    private final BillingTypeMasterRepository billingTypeMasterRepository;
    private final InvoiceRepository invoiceRepository;
    /** Period arithmetic only (frequency + Effective From); reads no source system. */
    private final BillingOccurrenceServiceImpl billingOccurrenceService;
    private final Clock clock;

    /**
     * There is no {@code Clock} bean in this context - every class that needs one
     * supplies {@link Clock#systemDefaultZone()} here and keeps a package-private
     * constructor for tests to pin "today". Same pattern as
     * {@link BillingPeriodAcquisitionServiceImpl}.
     */
    @Autowired
    public BillingDataAcquisitionServiceImpl(BillingConfigurationRepository billingConfigurationRepository,
            BillingAcquisitionRepository billingAcquisitionRepository,
            BillingSnapshotRepository billingSnapshotRepository,
            BillingTypeMasterRepository billingTypeMasterRepository,
            InvoiceRepository invoiceRepository,
            BillingOccurrenceServiceImpl billingOccurrenceService) {
        this(billingConfigurationRepository, billingAcquisitionRepository, billingSnapshotRepository,
                billingTypeMasterRepository, invoiceRepository, billingOccurrenceService,
                Clock.systemDefaultZone());
    }

    BillingDataAcquisitionServiceImpl(BillingConfigurationRepository billingConfigurationRepository,
            BillingAcquisitionRepository billingAcquisitionRepository,
            BillingSnapshotRepository billingSnapshotRepository,
            BillingTypeMasterRepository billingTypeMasterRepository,
            InvoiceRepository invoiceRepository,
            BillingOccurrenceServiceImpl billingOccurrenceService,
            Clock clock) {
        this.billingConfigurationRepository = billingConfigurationRepository;
        this.billingAcquisitionRepository = billingAcquisitionRepository;
        this.billingSnapshotRepository = billingSnapshotRepository;
        this.billingTypeMasterRepository = billingTypeMasterRepository;
        this.invoiceRepository = invoiceRepository;
        this.billingOccurrenceService = billingOccurrenceService;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<BillingDataAcquisitionResponseDto> getActiveConfigurations() {

        return billingConfigurationRepository
                .findByApprovalStatusAndBillingStatus(
                        ApprovalStatus.APPROVED,
                        BillingConfigurationStatus.ACTIVE
                )
                .stream()
                .sorted(Comparator.comparing(
                        bc -> bc.getProject().getProjectName(),
                        Comparator.nullsLast(String::compareToIgnoreCase)
                ))
                .map(this::mapToDto)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PagedResponse<BillingAcquisitionSummaryDto> getAcquisitionOverview(
            BillingType billingType, int page, int size) {

        // Unsorted on purpose: the ordering (project start date DESC, nulls last,
        // id as tiebreaker) is part of the repository query itself.
        Pageable pageable = PageRequest.of(page, size);

        Page<BillingConfiguration> result;
        if (billingType == null) {
            result = billingConfigurationRepository.findAcquisitionOverviewPage(
                    ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, pageable);
        } else {
            Set<String> billingTypeNames = resolveBillingTypeNames(billingType);
            if (billingTypeNames.isEmpty()) {
                // No master row maps to this billing type, so no configuration can
                // match. Returning an empty page keeps "nothing configured" distinct
                // from an error, and avoids an `IN ()` query.
                log.warn("[BillingDataAcquisition] No billing_type_master row maps to billing type {}; "
                        + "the listing has nothing to return for it.", billingType);
                return PagedResponse.empty(page, size);
            }
            result = billingConfigurationRepository.findAcquisitionOverviewPageByBillingTypeNames(
                    ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE, billingTypeNames, pageable);
        }

        List<BillingAcquisitionSummaryDto> content = result.getContent().stream()
                .map(this::mapToSummaryDto)
                .toList();

        return PagedResponse.of(result, content);
    }

    /**
     * The {@code billing_type_master} names that classify as {@code billingType}.
     *
     * Derived from master data through the same normalizer automatic billing uses
     * ({@link BillingConfigurationIntegrationImpl#toBillingTypeEnum}) rather than
     * from a hardcoded list, so a new spelling added to the master table is picked
     * up without a code change. Names are lower-cased and trimmed to match the
     * {@code LOWER(TRIM(...))} comparison in the query.
     */
    private Set<String> resolveBillingTypeNames(BillingType billingType) {
        return billingTypeMasterRepository.findAll().stream()
                .map(BillingTypeMaster::getBillingTypeName)
                .filter(Objects::nonNull)
                .filter(name -> BillingConfigurationIntegrationImpl.toBillingTypeEnum(name) == billingType)
                .map(name -> name.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
    }

    // -----------------------------------------------------------------------
    // Private mapping helpers
    // -----------------------------------------------------------------------

    private BillingAcquisitionSummaryDto mapToSummaryDto(BillingConfiguration bc) {
        AcquisitionState state = resolveAcquisitionState(bc);
        return BillingAcquisitionSummaryDto.builder()
                .billingConfigurationId(bc.getBillingConfigurationId())
                .clientName(bc.getClient().getClientName())
                .projectName(bc.getProject().getProjectName())
                // The real project_master_reference.project_code column, null when unset.
                // getActiveConfigurations() instead synthesises a legacy "PRJ-{id}" string.
                .projectCode(bc.getProject().getProjectCode())
                .billingType(bc.getBillingType().getBillingTypeName())
                .status(state.status())
                .currentPeriod(state.currentPeriod())
                .nextAction(state.nextAction())
                .lastBilled(state.lastBilled())
                .build();
    }

    private BillingDataAcquisitionResponseDto mapToDto(BillingConfiguration bc) {

        // Legacy project code: pmsProjectId formatted as PRJ-{id}. A real
        // project_code column does exist on project_master_reference, but this
        // endpoint's existing consumers are built against the synthesised value,
        // so it is left alone; the paginated listing exposes the real column.
        String projectCode = "PRJ-" + bc.getProject().getPmsProjectId();

        // Generation mode: read from invoice_generation_type column
        // (InvoiceGenerationType enum: MANUAL / AUTOMATIC).
        String generationMode = bc.getInvoiceGenerationType() != null
                ? bc.getInvoiceGenerationType().name()
                : null;

        AcquisitionState state = resolveAcquisitionState(bc);

        return BillingDataAcquisitionResponseDto.builder()
                .billingConfigurationId(bc.getBillingConfigurationId())
                .projectId(bc.getProject().getPmsProjectId())
                .projectName(bc.getProject().getProjectName())
                .projectCode(projectCode)
                .clientName(bc.getClient().getClientName())
                .billingType(bc.getBillingType().getBillingTypeName())
                .frequency(resolveFrequency(bc))
                .currency(bc.getCurrency() != null ? bc.getCurrency().getCurrencyCode() : null)
                .billingPeriodStart(state.billingPeriodStart())
                .billingPeriodEnd(state.billingPeriodEnd())
                .generationMode(generationMode)
                .status(state.status())
                .currentPeriod(state.currentPeriod())
                .nextAction(state.nextAction())
                .lastBilled(state.lastBilled())
                .lastInvoice(state.lastInvoice())
                .snapshotId(state.snapshotId())
                .build();
    }

    /**
     * Acquisition-level state of one configuration, as both the unpaginated
     * overview and the paginated listing report it.
     */
    private record AcquisitionState(
            String status,
            String nextAction,
            AcquisitionPeriodDto currentPeriod,
            LastBilledDto lastBilled,
            String lastInvoice,
            LocalDate billingPeriodStart,
            LocalDate billingPeriodEnd,
            UUID snapshotId) {
    }

    /**
     * Resolves the acquisition-level state of {@code billingConfigurationId}.
     *
     * Shared by every Billing Data Acquisition read path so the two listings
     * cannot report different statuses for the same configuration. Costs two
     * queries per configuration, which is why the paginated listing bounds the
     * row count.
     */
    private AcquisitionState resolveAcquisitionState(BillingConfiguration bc) {

        UUID billingConfigurationId = bc.getBillingConfigurationId();

        // The period the console is reporting on: the latest one that has started.
        // Only Time & Material has a schedule this listing can resolve; every other
        // billing type keeps the legacy "latest batch, any period" reading.
        boolean timeAndMaterial = isTimeAndMaterial(bc);
        AcquisitionPeriodDto currentPeriod = timeAndMaterial ? resolveCurrentPeriod(bc) : null;

        // Recent batches, newest period first, and their invoices - two queries,
        // the same budget the previous "latest record + latest snapshot" pair used.
        List<BillingAcquisition> recentBatches = billingAcquisitionRepository
                .findTop12ByBillingConfiguration_BillingConfigurationIdOrderByBillingPeriodEndDescCreatedAtDesc(
                        billingConfigurationId);
        Map<UUID, Invoice> invoicesBySnapshot = loadInvoicesOf(recentBatches);

        // The batch of the current period. When the period cannot be derived there
        // is nothing to match on, so the newest batch is reported as before.
        BillingAcquisition currentBatch = recentBatches.stream()
                .filter(batch -> currentPeriod == null || coversPeriod(batch, currentPeriod))
                .findFirst()
                .orElse(null);

        // A persisted snapshot whose acquisition record was never written must
        // not be reported as NOT_ACQUIRED, or the console offers to acquire it again.
        BillingSnapshot orphanedSnapshot = billingSnapshotRepository
                .findFirstByBillingConfigurationIdOrderByCreatedDateDesc(billingConfigurationId)
                .filter(snapshot -> isNewerThanAcquisition(snapshot, Optional.ofNullable(currentBatch)))
                .filter(snapshot -> currentPeriod == null || coversPeriod(snapshot, currentPeriod))
                .orElse(null);

        String lastInvoice = null;
        LocalDate billingPeriodStart = null;
        LocalDate billingPeriodEnd = null;
        UUID snapshotId = null;
        AcquisitionViewStatus status;

        if (orphanedSnapshot != null) {
            // Same status reconciliation records for it (BillingAcquisitionService#recordAcquisitionForSnapshot).
            billingPeriodStart = orphanedSnapshot.getBillingPeriodStart();
            billingPeriodEnd = orphanedSnapshot.getBillingPeriodEnd();
            snapshotId = orphanedSnapshot.getId();
            status = statusOf(BillingAcquisitionStatus.READY, invoiceOf(invoicesBySnapshot, snapshotId));
        } else if (currentBatch != null) {
            lastInvoice = currentBatch.getFinalInvoiceId();
            billingPeriodStart = currentBatch.getBillingPeriodStart();
            billingPeriodEnd = currentBatch.getBillingPeriodEnd();
            snapshotId = currentBatch.getSnapshotId();
            status = statusOf(currentBatch.getStatus(), invoiceOf(invoicesBySnapshot, snapshotId));
        } else if (timeAndMaterial && currentPeriod == null) {
            // A T&M configuration whose schedule cannot be resolved (no frequency,
            // no Effective From): say so instead of inviting the user to acquire a
            // period nothing can name.
            status = AcquisitionViewStatus.PERIOD_UNAVAILABLE;
        } else {
            // No batch for the current period - the next period opens as
            // NOT_ACQUIRED on its own, with last period's record left intact.
            status = AcquisitionViewStatus.NOT_ACQUIRED;
        }

        // History: the most recent batch that produced an invoice, in any period.
        LastBilledDto lastBilled = recentBatches.stream()
                .map(batch -> invoiceOf(invoicesBySnapshot, batch.getSnapshotId()))
                .filter(Objects::nonNull)
                .findFirst()
                .map(invoice -> new LastBilledDto(
                        AcquisitionPeriodDto.of(invoice.getBillingPeriodStart(), invoice.getBillingPeriodEnd()),
                        invoice.getInvoiceId(),
                        invoice.getInvoiceNumber(),
                        invoice.getStatus() != null ? invoice.getStatus().name() : null))
                .orElse(null);

        return new AcquisitionState(status.name(), AcquisitionNextAction.of(status).name(), currentPeriod,
                lastBilled, lastInvoice, billingPeriodStart, billingPeriodEnd, snapshotId);
    }

    /**
     * The billing period that is open now: the latest of the configuration's
     * periods that has started as of today.
     *
     * <p>Only Time & Material configurations have a recurring schedule that can be
     * resolved this cheaply (frequency plus Effective From, no source-system
     * reads). Every other billing type bills from its generated Billing
     * Occurrences, which this listing does not resolve, so it reports no current
     * period rather than guessing one.
     *
     * <p>Returns null instead of throwing: a configuration missing a frequency or
     * an Effective From is invalid data, and one bad row must never break the
     * whole console.
     */
    private AcquisitionPeriodDto resolveCurrentPeriod(BillingConfiguration bc) {

        LocalDate today = LocalDate.now(clock);
        try {
            return billingOccurrenceService
                    .resolveTimeAndMaterialBillingPeriods(bc.getBillingConfigurationId(), today).stream()
                    .filter(period -> !period.getPeriodStartDate().isAfter(today))
                    .reduce((earlier, later) -> later)
                    .map(period -> new AcquisitionPeriodDto(period.getPeriodStartDate(), period.getPeriodEndDate()))
                    .orElse(null);
        } catch (RuntimeException ex) {
            log.warn("[BillingDataAcquisition] Current billing period of configuration {} could not be derived: {}",
                    bc.getBillingConfigurationId(), ex.getMessage());
            return null;
        }
    }

    /**
     * The invoice of each batch, by snapshot id, in one query.
     *
     * <p>Read live from the invoice rather than copied onto the acquisition record:
     * "invoiced" and "sent" are facts the invoice and its delivery own, and a
     * second stored copy is a second thing that can be wrong.
     */
    private Map<UUID, Invoice> loadInvoicesOf(List<BillingAcquisition> batches) {
        List<UUID> snapshotIds = batches.stream()
                .map(BillingAcquisition::getSnapshotId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (snapshotIds.isEmpty()) {
            return Map.of();
        }
        return invoiceRepository.findAllByBillingSnapshotIdIn(snapshotIds).stream()
                .filter(invoice -> invoice.getBillingSnapshotId() != null)
                .collect(Collectors.toMap(Invoice::getBillingSnapshotId, invoice -> invoice, (first, second) -> first));
    }

    /**
     * The invoice of one batch, or null when the batch has no snapshot.
     * {@code snapshot_id} is nullable, and {@link Map#of()} throws on a null key,
     * so the lookup is never handed one.
     */
    private static Invoice invoiceOf(Map<UUID, Invoice> invoicesBySnapshot, UUID snapshotId) {
        return snapshotId == null ? null : invoicesBySnapshot.get(snapshotId);
    }

    /**
     * The acquisition status of one batch, advanced by whatever happened to its
     * invoice. The invoice is the system of record for INVOICED/SENT, so nothing
     * has to be written back to the acquisition record for the console to be right.
     */
    private static AcquisitionViewStatus statusOf(BillingAcquisitionStatus acquired, Invoice invoice) {
        if (invoice != null) {
            return invoice.getStatus() == InvoiceStatus.SENT
                    ? AcquisitionViewStatus.SENT
                    : AcquisitionViewStatus.INVOICED;
        }
        if (acquired == null) {
            return AcquisitionViewStatus.NOT_ACQUIRED;
        }
        return switch (acquired) {
            case READY -> AcquisitionViewStatus.READY;
            case PARTIALLY_READY -> AcquisitionViewStatus.PARTIALLY_READY;
            // Legacy rows only: nothing writes ALREADY_BILLED, the invoice says so now.
            case ALREADY_BILLED -> AcquisitionViewStatus.INVOICED;
            case NOT_ACQUIRED -> AcquisitionViewStatus.NOT_ACQUIRED;
        };
    }

    private static boolean isTimeAndMaterial(BillingConfiguration bc) {
        String billingTypeName = bc.getBillingType() != null ? bc.getBillingType().getBillingTypeName() : null;
        return BillingConfigurationIntegrationImpl.toBillingTypeEnum(billingTypeName) == BillingType.TIME_AND_MATERIAL;
    }

    private static boolean coversPeriod(BillingAcquisition batch, AcquisitionPeriodDto period) {
        return period.start().equals(batch.getBillingPeriodStart())
                && period.end().equals(batch.getBillingPeriodEnd());
    }

    private static boolean coversPeriod(BillingSnapshot snapshot, AcquisitionPeriodDto period) {
        return period.start().equals(snapshot.getBillingPeriodStart())
                && period.end().equals(snapshot.getBillingPeriodEnd());
    }

    /** Shown as the frequency of a Milestone Plan: its billing dates come from the plan's payment entries. */
    static final String MILESTONE_PLAN_FREQUENCY = "As per Milestone Plan";

    /**
     * The configuration's billing frequency name. A Milestone Plan has no
     * recurring frequency - each installment carries its own billing date -
     * so its absence is legitimate there. Every other billing type needs one
     * to derive its periods; a configuration without it is invalid data and is
     * reported (one listing row is never allowed to break the whole console).
     */
    private String resolveFrequency(BillingConfiguration bc) {
        if (bc.getBillingFrequency() != null) {
            return bc.getBillingFrequency().getBillingFrequencyName();
        }
        String billingTypeName = bc.getBillingType() != null ? bc.getBillingType().getBillingTypeName() : null;
        if (BillingConfigurationIntegrationImpl.toBillingTypeEnum(billingTypeName) == BillingType.MILESTONE) {
            return MILESTONE_PLAN_FREQUENCY;
        }
        log.warn("[BillingDataAcquisition] Billing Configuration {} ({}) is APPROVED and ACTIVE but has no billing "
                        + "frequency; its billing periods cannot be derived until a frequency is configured.",
                bc.getBillingConfigurationId(), billingTypeName);
        return null;
    }

    /**
     * True when {@code snapshot} has no acquisition record of its own: either
     * none exists for the configuration, or the latest one belongs to a
     * different batch - another billing period, or another acquisition batch
     * of the same period - and predates the snapshot.
     */
    private boolean isNewerThanAcquisition(BillingSnapshot snapshot, Optional<BillingAcquisition> acquisitionOpt) {
        if (acquisitionOpt.isEmpty()) {
            return true;
        }
        BillingAcquisition acquisition = acquisitionOpt.get();
        boolean sameBatch = acquisition.getSnapshotId() != null
                ? acquisition.getSnapshotId().equals(snapshot.getId())
                : snapshot.getBillingPeriodStart().equals(acquisition.getBillingPeriodStart())
                        && snapshot.getBillingPeriodEnd().equals(acquisition.getBillingPeriodEnd());
        return !sameBatch
                && snapshot.getCreatedDate() != null
                && acquisition.getCreatedAt() != null
                && snapshot.getCreatedDate().isAfter(acquisition.getCreatedAt());
    }
}
