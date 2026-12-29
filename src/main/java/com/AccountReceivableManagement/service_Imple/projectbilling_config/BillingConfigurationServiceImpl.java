package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.*;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.*;
import com.AccountReceivableManagement.entity_enums.client.RecordStatus;
import com.AccountReceivableManagement.entity_enums.common.LockResourceType;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingContext;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PricingModel;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.project.ProjectMasterReferenceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.*;
import com.AccountReceivableManagement.service_interface.concurrency_approval.RecordActionLockService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingMilestonePlanService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingPeriodCalculatorService;
import com.AccountReceivableManagement.util.TmRateCalculator;
import com.AccountReceivableManagement.util.TmRateCardRules;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler.ResourceNotFoundException;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler.ValidationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class BillingConfigurationServiceImpl implements BillingConfigurationService {
    private final BillingConfigurationRepository billingConfigurationRepository;
    private final BillingConfigurationOverviewQueryRepository billingConfigurationOverviewQueryRepository;
    private final ClientRepository clientRepository;
    private final ProjectMasterReferenceRepository projectRepository;
    private final BillingTypeMasterRepository billingTypeRepository;
    private final CurrencyMasterRepository currencyRepository;
    private final PaymentTermsMasterRepository paymentTermsRepository;
    private final BillingFrequencyMasterRepository billingFrequencyRepository;
    private final TaxRegionMasterRepository taxRegionRepository;
    private final BillingTMRateCardRepository billingTMRateCardRepository;
    private final BillingFixedPriceRepository billingFixedPriceRepository;
    private final BillingRecurringConfigurationRepository billingRecurringConfigurationRepository;
    private final ProjectMasterReferenceRepository projectMasterReferenceRepository;
    private final BillingScheduleRepository billingScheduleRepository;
    private final com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository billingSnapshotRepository;
    private final BillingOccurrenceServiceImpl billingOccurrenceService;
    private final ProjectEligibilityRepository projectEligibilityRepository;
    private final BillingPeriodCalculatorService billingPeriodCalculatorService;

    private final com.AccountReceivableManagement.security.FinancialActionAuthorizer financialActionAuthorizer;
    private final BillingMilestonePlanRepository billingMilestonePlanRepository;
    private final BillingPaymentEntryRepository billingPaymentEntryRepository;
    private final BillingMilestonePlanService billingMilestonePlanService;
    private final BillingConfigurationChangeTrackingService changeTrackingService;
    private final RecordActionLockService recordActionLockService;
    private final com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationSnapshotRepository snapshotRepository;
    private final com.AccountReceivableManagement.repo.billing_data_acquisition.BillingAcquisitionRepository billingAcquisitionRepository;
    private final com.AccountReceivableManagement.repo.automatic_billing.AutomaticBillingRunRepository automaticBillingRunRepository;
    private final com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository invoiceRepository;

    /**
     * Keeps the Billing Snapshots of a configuration in step with its Effective From / Effective To:
     * cancels the ones a changed window leaves stale, and re-acquires the new window's periods on the
     * approval of that change.
     */
    private final com.AccountReceivableManagement.service_Imple.billing_data_acquisition
            .BillingConfigurationSnapshotResyncService snapshotResyncService;

    /**
     * Tax region given to a configuration saved without one (ar.billing.default-tax-region-code). Field-injected,
     * not a constructor argument, so existing constructions of this service are unchanged; unset = no default.
     */
    @org.springframework.beans.factory.annotation.Value("${ar.billing.default-tax-region-code:}")
    private String defaultTaxRegionCode;

    void setDefaultTaxRegionCode(String defaultTaxRegionCode) {
        this.defaultTaxRegionCode = defaultTaxRegionCode;
    }

    // =========================================================
    // CREATE BILLING CONFIGURATION
    // =========================================================

    @Override
    @Transactional
    public BillingConfigurationResponseDto create(
            BillingConfigurationRequestDto request) {

        Client client = clientRepository.findById(request.getClientId())
                .orElseThrow(() ->
                        new ResourceNotFoundException("Client not found."));

        // Validate billing context and project requirements
        BillingContext billingContext = request.getBillingContext();
        if (billingContext == null) {
            // Default to PROJECT for backward compatibility
            billingContext = BillingContext.PROJECT;
        }

        ProjectMasterReference project = null;
        if (billingContext == BillingContext.PROJECT) {
            if (request.getProjectId() == null) {
                throw new ValidationException("Project is required for PROJECT billing context.");
            }
            project = projectRepository.findById(request.getProjectId())
                    .orElseThrow(() ->
                            new ResourceNotFoundException("Project not found."));
        } else {
            // PRODUCT_SERVICE context
            if (request.getProjectId() != null) {
                throw new ValidationException("Project must be null for PRODUCT_SERVICE billing context.");
            }
            if (request.getProductName() == null || request.getProductName().trim().isEmpty()) {
                throw new ValidationException("Product name is required for PRODUCT_SERVICE billing context.");
            }
        }

        BillingTypeMaster billingType =
                billingTypeRepository.findById(request.getBillingTypeId())
                        .orElseThrow(() ->
                                new ValidationException(
                                        "Selected Billing Type is inactive or does not exist."));

        if (!billingType.getIsActive()) {
            throw new ValidationException(
                    "Selected Billing Type is inactive or does not exist.");
        }

        PaymentTermsMaster paymentTerm =
                paymentTermsRepository.findById(
                                request.getPaymentTermId())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Payment Term not found."));

        BillingFrequencyMaster billingFrequency = null;
        if (request.getBillingFrequencyId() != null) {
            billingFrequency =
                    billingFrequencyRepository.findById(
                                    request.getBillingFrequencyId())
                            .orElseThrow(() ->
                                    new ResourceNotFoundException(
                                            "Billing Frequency not found."));
        }

        TaxRegionMaster taxRegion =
                resolveTaxRegion(request.getTaxRegionId(), null);

        /*
         * Validate project belongs to selected client (only for PROJECT context).
         */
        CurrencyMaster currency;
        if (billingContext == BillingContext.PROJECT) {
            if (!Objects.equals(
                    project.getClientId(),
                    client.getClientId())) {

                throw new ValidationException(
                        "Selected project does not belong to the selected client.");
            }

            /*
             * Validate currency from PMS project.
             */
            String projectCurrencyCode = project.getProjectBudgetCurrency();
            if (projectCurrencyCode == null
                    || projectCurrencyCode.isBlank()) {

                throw new ValidationException(
                        "Project Currency is not available from PMS.");
            }

            currency =
                    currencyRepository
                            .findByCurrencyCodeIgnoreCase(projectCurrencyCode)
                            .orElseThrow(() ->
                                    new ResourceNotFoundException(
                                            "Currency not found: " + projectCurrencyCode));

            /*
             * Validate effective dates against project duration.
             */
            validateEffectiveDatesAgainstProjectDuration(
                    project,
                    request.getEffectiveFrom(),
                    request.getEffectiveTo());
        } else {
            // For PRODUCT_SERVICE, use the provided currency
            String currencyCode = request.getCurrency();
            currency =
                    currencyRepository
                            .findByCurrencyCodeIgnoreCase(currencyCode)
                            .orElseThrow(() ->
                                    new ResourceNotFoundException(
                                            "Currency not found: " + currencyCode));
        }

        /*
         * Validate general effective dates.
         */
        validateEffectiveDates(
                request.getEffectiveFrom(),
                request.getEffectiveTo());

        /*
         * Time & Material validation.
         */
        if (TmRateCardRules.isTimeAndMaterial(billingType)) {

            if (request.getPricingModel() == null) {
                throw new ValidationException(
                        "Pricing Model is required for Time & Material billing.");
            }

            if (request.getPricingModel() == PricingModel.STANDARD) {

                if (request.getHourlyRate() == null
                        || request.getHourlyRate()
                        .compareTo(BigDecimal.ZERO) <= 0) {

                    throw new ValidationException(
                            "Hourly Rate is required for Standard Rate pricing.");
                }
            }
        }

        /*
         * Create configuration.
         */
        BillingConfiguration configuration =
                new BillingConfiguration();

        configuration.setClient(client);
        configuration.setProject(project);
        configuration.setBillingType(billingType);
        configuration.setCurrency(currency);
        configuration.setPaymentTerm(paymentTerm);
        if (billingFrequency != null) {
            configuration.setBillingFrequency(billingFrequency);
        }
        configuration.setTaxRegion(taxRegion);
        configuration.setSacCode(requireApprovedSac(request.getSacCode()));

        configuration.setBillingContext(billingContext);
        configuration.setProductName(request.getProductName());
        configuration.setProductDescription(request.getProductDescription());

        configuration.setExpenseBillingEligible(
                request.getExpenseBillingEligible());

        configuration.setEffectiveFrom(
                request.getEffectiveFrom());

        configuration.setEffectiveTo(
                request.getEffectiveTo());

        configuration.setPricingModel(
                request.getPricingModel());

        configuration.setInvoiceGenerationType(
                request.getInvoiceGenerationType());

        /*
         * Hourly rate is applicable only for Standard pricing.
         */
        if (request.getPricingModel() == PricingModel.STANDARD) {
            configuration.setHourlyRate(
                    request.getHourlyRate());
        } else {
            configuration.setHourlyRate(null);
        }

        /*
         * New configuration always starts as:
         *
         * Approval = DRAFT
         * Billing  = INACTIVE
         */
        configuration.setApprovalStatus(
                ApprovalStatus.DRAFT);

        configuration.setBillingStatus(
                BillingConfigurationStatus.INACTIVE);

        configuration.setManuallyDeactivated(false);

        configuration.setRejectionReason(null);

        configuration.setContractValue(
                request.getContractValue()
        );

        LocalDateTime now = LocalDateTime.now();

        configuration.setCreatedAt(now);
        configuration.setUpdatedAt(now);

        BillingConfiguration saved =
                billingConfigurationRepository.save(
                        configuration);

        return mapToResponse(saved);
    }


    // =========================================================
    // GET APPROVED CONFIGURATION
    // =========================================================

    public BillingConfigurationResponseDto getApprovedByProjectId(
            Long projectId) {

        BillingConfiguration config =
                billingConfigurationRepository
                        .findByProject_PmsProjectIdAndApprovalStatusAndBillingStatus(
                                projectId,
                                ApprovalStatus.APPROVED,
                                BillingConfigurationStatus.ACTIVE
                        )
                        .orElseThrow(() ->
                                new RuntimeException(
                                        "No active approved billing configuration found for project"
                                ));

        return mapToResponse(config);
    }


    // =========================================================
    // APPROVE
    // =========================================================

    @Override
    @Transactional
    public BillingConfigurationResponseDto approve(UUID id) {

        com.AccountReceivableManagement.security.Actor approver = financialActionAuthorizer.requirePermission(
                com.AccountReceivableManagement.security.FinancialAction.BILLING_CONFIGURATION_APPROVAL);

        BillingConfiguration configuration =
                billingConfigurationRepository.findById(id)
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Billing Configuration not found."));

        // =========================================================
        // VALIDATE APPROVAL LOCK
        // =========================================================

        recordActionLockService.validateLockOwner(LockResourceType.BILLING_CONFIGURATION, id,
                com.AccountReceivableManagement.entity_enums.common.LockActionType.APPROVAL);

        if (configuration.getApprovalStatus()
                != ApprovalStatus.PENDING_APPROVAL) {

            throw new ValidationException(
                    "Only configurations pending approval can be approved.");
        }

        validateEffectiveDates(configuration);

        // Maker-checker: whoever submitted it for approval cannot approve it.
        financialActionAuthorizer.requireDifferentFromMaker(
                configuration.getSubmittedByUserId(), approver, "billing configuration");

        validateTimeAndMaterialRateCards(configuration);

        // Re-checked here as well as at submission: a configuration submitted before this check existed, or whose
        // terms were removed while it waited, must not be approved into a configuration that bills nothing.
        requireBillingTermsConfigured(configuration, "approved");

        /*
         * The milestone claim made when the plan was saved can have been overtaken since (another plan claimed the
         * milestone while this one waited). Re-check under the milestone locks before approving.
         */
        revalidateMilestoneClaims(configuration);

        /*
         * The edit this snapshot guarded is now accepted. Close it, so a later rejection can never restore it
         * (or an older generation) over a newer state.
         */
        closePendingSnapshots(configuration);

        requireNoOtherLiveConfigurationForProject(configuration);

        /*
         * Approval is successful.
         */
        configuration.setApprovalStatus(
                ApprovalStatus.APPROVED);
        recordApprovalDecision(configuration, approver);

        /*
         * The approved edit is now the approved state: its pre-edit snapshot
         * must never be restored by a later rejection.
         */
        snapshotRepository.findByBillingConfigurationAndIsRestoredFalseOrderByCreatedAtDesc(configuration)
                .forEach(changeTrackingService::markSnapshotAsRestored);

        /*
         * A newly approved configuration must not inherit
         * manual deactivation.
         */
        configuration.setManuallyDeactivated(false);

        /*
         * Determine whether it should immediately become ACTIVE
         * or wait until effectiveFrom.
         */
        LocalDate today = LocalDate.now();

        BillingConfigurationStatus calculatedStatus =
                calculateBillingStatus(
                        configuration,
                        today);

        configuration.setBillingStatus(
                calculatedStatus);

        configuration.setRejectionReason(null);

        configuration.setUpdatedAt(
                LocalDateTime.now());

        /*
         * An approved edit of the effective dates owes the acquisition of its new billing periods: the
         * snapshots of the old window were cancelled when the edit was saved, and acquisition only runs
         * against an APPROVED configuration. This clears the flag and requests the acquisition, which
         * reads the source systems and therefore runs once this approval has committed - a source system
         * that cannot be read must never roll an approval back.
         */
        snapshotResyncService.requestResyncIfPending(configuration);

        BillingConfiguration saved =
                billingConfigurationRepository.save(
                        configuration);

        /*
         * Reconcile billing occurrences after approval.
         * This handles both new approvals and re-approvals after edits.
         * The reconciliation logic will:
         * 1. For new approvals: generate new occurrences
         * 2. For re-approvals: reconcile existing occurrences with new configuration
         */
        /*
         * Mandatory and atomic with the approval. A failure here must never
         * be swallowed: the failing repository call has already marked this
         * transaction rollback-only, so catching it would only turn the real
         * cause into "Transaction silently rolled back..." at commit while
         * leaving the caller no way to see why. Let it propagate so the
         * approval and every occurrence change roll back together, and
         * report the real cause as a business error.
         */
        try {
            billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(
                    saved.getBillingConfigurationId());

            billingOccurrenceService.promoteDueOccurrencesToTaxPending(
                    saved.getBillingConfigurationId());

            log.info(
                    "Billing occurrences reconciled successfully for configuration {}",
                    saved.getBillingConfigurationId());

        } catch (ValidationException | ResourceNotFoundException e) {
            throw e;

        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            log.error(
                    "Approval of configuration {} rolled back: data integrity violation while generating billing occurrences: {}",
                    saved.getBillingConfigurationId(),
                    e.getMostSpecificCause().getMessage(),
                    e);
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "Billing Configuration could not be approved because its billing occurrences conflict with existing data: "
                            + e.getMostSpecificCause().getMessage());

        } catch (RuntimeException e) {
            log.error(
                    "Approval of configuration {} rolled back: billing occurrences could not be generated",
                    saved.getBillingConfigurationId(),
                    e);
            throw new ValidationException(
                    "Billing Configuration could not be approved because its billing occurrences could not be generated: "
                            + e.getMessage());
        }

        return mapToResponse(saved);
    }

    /**
     * A Fixed Price, Recurring or Milestone Plan configuration bills only through the occurrences generated from its
     * type-specific terms on approval. Without those terms approval generates nothing - silently - and the
     * configuration is approved and ACTIVE while nothing ever reaches tax calculation or invoicing. Time &amp;
     * Material is checked by {@link #validateTimeAndMaterialRateCards}; other or unknown billing types have no such
     * terms and are not checked here.
     */
    private void requireBillingTermsConfigured(BillingConfiguration configuration, String action) {
        if (configuration.getBillingType() == null) {
            return;
        }
        com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingType type =
                com.AccountReceivableManagement.integration.billing_data_acquisition.BillingConfigurationIntegrationImpl
                        .toBillingTypeEnum(configuration.getBillingType().getBillingTypeName());
        if (type == null) {
            return;
        }
        switch (type) {
            case FIXED_PRICE -> {
                if (billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(configuration).isEmpty()) {
                    throw new ValidationException("This Fixed Price billing configuration cannot be " + action
                            + ": add its fixed price details (contract value and billing schedule) first - without "
                            + "them no billing occurrences can be generated.");
                }
            }
            case RETAINER -> {
                if (!billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration)) {
                    throw new ValidationException("This Recurring billing configuration cannot be " + action
                            + ": add its recurring details (start date, end date, amount and billing frequency) first "
                            + "- without them no billing occurrences can be generated.");
                }
            }
            case MILESTONE -> {
                BillingMilestonePlan plan = billingMilestonePlanRepository
                        .findByBillingConfigurationAndIsActiveTrue(configuration).orElse(null);
                if (plan == null || billingPaymentEntryRepository
                        .findByMilestonePlanAndIsActiveTrueOrderBySequenceAsc(plan).isEmpty()) {
                    throw new ValidationException("This Milestone Plan billing configuration cannot be " + action
                            + ": add its milestone plan with at least one payment entry first - without it no "
                            + "billing occurrences can be generated.");
                }
            }
            default -> {
                // Time & Material and Manual billing have no occurrence terms to check here.
            }
        }
    }

    /**
     * The tax region of a configuration: the one requested, else the one it already has, else the configured default
     * ({@code ar.billing.default-tax-region-code}). Under GST the region only selects the GST tax configuration - the
     * intra-state / inter-state / export split comes from the company GST registration and the customer's tax profile
     * - so users need not choose it; an explicit choice is still honoured (e.g. a future non-GST entity).
     */
    private TaxRegionMaster resolveTaxRegion(UUID requestedTaxRegionId, TaxRegionMaster current) {
        if (requestedTaxRegionId != null) {
            return taxRegionRepository.findById(requestedTaxRegionId)
                    .orElseThrow(() -> new ResourceNotFoundException("Tax Region not found."));
        }
        if (current != null) {
            return current;
        }
        return defaultTaxRegion().orElseThrow(() -> new ValidationException(
                defaultTaxRegionCode == null || defaultTaxRegionCode.isBlank()
                        ? "Tax Region is required: none was selected and no default tax region is configured "
                        + "(ar.billing.default-tax-region-code)."
                        : "Tax Region is required: none was selected and the default tax region "
                        + defaultTaxRegionCode + " does not exist or is inactive."));
    }

    /** The active tax region named by {@code ar.billing.default-tax-region-code}, if one is configured. */
    private java.util.Optional<TaxRegionMaster> defaultTaxRegion() {
        if (defaultTaxRegionCode == null || defaultTaxRegionCode.isBlank()) {
            return java.util.Optional.empty();
        }
        return taxRegionRepository.findByTaxRegionCodeIgnoreCase(defaultTaxRegionCode.trim())
                .filter(region -> !Boolean.FALSE.equals(region.getIsActive()));
    }

    private void revalidateMilestoneClaims(BillingConfiguration configuration) {
        if (configuration.getBillingType() != null
                && "Milestone Plan".equalsIgnoreCase(configuration.getBillingType().getBillingTypeName())) {
            billingMilestonePlanService.revalidateMilestoneClaims(configuration);
        }
    }

    private void closePendingSnapshots(BillingConfiguration configuration) {
        List<BillingConfigurationSnapshot> open =
                snapshotRepository.findByBillingConfigurationAndIsRestoredFalseOrderByCreatedAtDesc(configuration);
        if (open != null && !open.isEmpty()) {
            open.forEach(s -> s.setIsRestored(true));
            snapshotRepository.saveAll(open);
        }
    }

    /**
     * A project has at most one live billing configuration on any date: the
     * project is read as "the" APPROVED + ACTIVE configuration
     * ({@link #getApprovedByProjectId}, T&amp;M snapshot resolution), and two
     * of them would both be billed. Live means APPROVED, not manually
     * deactivated and not EXPIRED - an approved configuration that is not yet
     * effective counts, because the status scheduler activates it on its
     * effective date. Only one whose effective period overlaps this one
     * conflicts, so a replacement can follow a deactivated, expired or ending
     * configuration. Configurations without a project are not checked.
     * <p>
     * The project's configurations are read with a row lock, so concurrent
     * approvals on the same project are serialized and see each other.
     */
    private void requireNoOtherLiveConfigurationForProject(BillingConfiguration configuration) {
        if (configuration.getProject() == null || configuration.getProject().getPmsProjectId() == null) {
            return;
        }
        Long projectId = configuration.getProject().getPmsProjectId();
        for (BillingConfiguration other : billingConfigurationRepository.findByProjectIdForUpdate(projectId)) {
            if (other.getBillingConfigurationId().equals(configuration.getBillingConfigurationId())
                    || other.getApprovalStatus() != ApprovalStatus.APPROVED
                    || Boolean.TRUE.equals(other.getManuallyDeactivated())
                    || other.getBillingStatus() == BillingConfigurationStatus.EXPIRED
                    || !effectivePeriodsOverlap(configuration, other)) {
                continue;
            }
            throw new ValidationException(
                    "Project " + projectId + " already has a live billing configuration ("
                            + other.getBillingConfigurationId() + ", " + other.getBillingStatus()
                            + ", effective " + other.getEffectiveFrom() + " to "
                            + (other.getEffectiveTo() == null ? "open-ended" : other.getEffectiveTo())
                            + ") whose effective period overlaps this one. Deactivate it, or end it before "
                            + "this configuration starts, before approving this configuration.");
        }
    }

    /** Inclusive date ranges; a missing start or end is unbounded. */
    private static boolean effectivePeriodsOverlap(BillingConfiguration a, BillingConfiguration b) {
        boolean aStartsAfterBEnds = a.getEffectiveFrom() != null && b.getEffectiveTo() != null
                && a.getEffectiveFrom().isAfter(b.getEffectiveTo());
        boolean bStartsAfterAEnds = b.getEffectiveFrom() != null && a.getEffectiveTo() != null
                && b.getEffectiveFrom().isAfter(a.getEffectiveTo());
        return !aStartsAfterBEnds && !bStartsAfterAEnds;
    }

    /**
     * Approval gate for Time &amp; Material rate data, so an inconsistent configuration is refused here with a
     * clear message instead of failing later, during snapshot creation.
     *
     * ROLE_BASED: at least one active card; every card has a role and an HOURLY rate; no role has two cards
     * whose (inclusive) date windows overlap. STANDARD: role-specific cards are ignored by Standard billing, so
     * a configuration that still carries them is contradictory and must be cleaned up before approval. Other
     * billing types and configurations without a pricing model are not checked.
     */
    private void validateTimeAndMaterialRateCards(BillingConfiguration configuration) {
        if (!TmRateCardRules.isTimeAndMaterial(configuration.getBillingType())) {
            return;
        }
        PricingModel model = configuration.getPricingModel();
        if (model == null) {
            return;
        }

        List<BillingTMRateCard> cards = billingTMRateCardRepository
                .findByBillingConfiguration_BillingConfigurationIdAndIsActiveTrue(
                        configuration.getBillingConfigurationId());
        if (cards == null) {
            cards = List.of();
        }

        if (model == PricingModel.ROLE_BASED) {
            if (cards.isEmpty()) {
                throw new ValidationException(
                        "Role-Based pricing requires at least one active role rate card before approval.");
            }
            for (BillingTMRateCard card : cards) {
                String role = com.AccountReceivableManagement.util.TmRateCardRules.normalizeRole(card.getRoleName());
                if (role == null) {
                    throw new ValidationException(
                            "Role-Based pricing requires a role name on every rate card; a rate card has none.");
                }
                if (card.getRatePeriod() != com.AccountReceivableManagement.entity_enums.projectbilling_config
                        .BillingRatePeriod.HOURLY) {
                    throw new ValidationException("The rate card for role '" + role + "' uses a "
                            + card.getRatePeriod() + " rate; Role-Based timesheet billing needs an HOURLY rate.");
                }
                com.AccountReceivableManagement.util.TmRateCardRules.assertNoRoleConflict(
                        cards, card.getRateCardId(), role, card.getEffectiveFrom(), card.getEffectiveTo());
            }
        } else if (model == PricingModel.STANDARD) {
            /*
             * Standard billing prices a timesheet from a role-less rate card, falling back to the
             * configuration's own hourly rate. With neither, nothing can ever be priced: every acquisition
             * fails at the rate check instead, long after approval and with a message about one work date
             * rather than about the configuration being unpriceable. Refuse it here, as Role-Based already
             * refuses an empty rate schedule.
             */
            if (cards.isEmpty() && configuration.getHourlyRate() == null) {
                throw new ValidationException(
                        "Standard pricing requires an active rate card (without a role), or an hourly rate on "
                                + "the billing configuration itself, before approval. This configuration has "
                                + "neither, so no timesheet could be priced.");
            }
            for (BillingTMRateCard card : cards) {
                if (com.AccountReceivableManagement.util.TmRateCardRules.normalizeRole(card.getRoleName()) != null) {
                    throw new ValidationException("Standard pricing does not use role-specific rate cards, but the "
                            + "rate card for role '" + card.getRoleName().trim() + "' is still active. Delete it or "
                            + "switch the configuration to Role-Based pricing before approval.");
                }
                com.AccountReceivableManagement.util.TmRateCardRules.assertNoRoleConflict(
                        cards, card.getRateCardId(), null, card.getEffectiveFrom(), card.getEffectiveTo());
            }
        }
    }


    // =========================================================
    // REJECT
    // =========================================================

    @Override
    @Transactional
    public BillingConfigurationResponseDto reject(
            UUID id,
            BillingConfigurationRejectRequestDto request) {

        com.AccountReceivableManagement.security.Actor approver = financialActionAuthorizer.requirePermission(
                com.AccountReceivableManagement.security.FinancialAction.BILLING_CONFIGURATION_APPROVAL);

        BillingConfiguration configuration =
                billingConfigurationRepository.findById(id)
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Billing Configuration not found."));

        recordActionLockService.validateLockOwner(LockResourceType.BILLING_CONFIGURATION, id,
                com.AccountReceivableManagement.entity_enums.common.LockActionType.APPROVAL);

        if (configuration.getApprovalStatus()
                != ApprovalStatus.PENDING_APPROVAL) {

            throw new ValidationException(
                    "Only configurations pending approval can be rejected.");
        }

        // =========================================================
        // RESTORE PREVIOUS APPROVED STATE IF SNAPSHOT EXISTS
        // =========================================================
        snapshotRepository.findFirstByBillingConfigurationAndIsRestoredFalseOrderByCreatedAtDesc(configuration);
        /*
         * Only a snapshot taken by the edit now being rejected - i.e. after
         * the last approval decision - describes the state to restore. An
         * older open snapshot belongs to an edit that was already approved
         * (snapshots created before approvals closed them are still open in
         * existing data) and restoring it would silently undo that approved
         * edit.
         */
        LocalDateTime lastDecision = configuration.getApprovalDecidedAt();
        snapshotRepository.findByBillingConfigurationAndIsRestoredFalseOrderByCreatedAtDesc(configuration)
                .stream()
                .findFirst()
                .filter(snapshot -> lastDecision == null || snapshot.getCreatedAt().isAfter(lastDecision))
                .ifPresent(snapshot -> {
                    log.info("Restoring configuration {} from snapshot {}", id, snapshot.getSnapshotId());
                    changeTrackingService.restoreConfigurationFromSnapshot(configuration, snapshot);
                });

        configuration.setApprovalStatus(
                ApprovalStatus.REJECTED);
        recordApprovalDecision(configuration, approver);

        /*
         * A renewal awaiting this approval is rejected with it: it stays
         * inactive and is never activated by a later approval.
         */
        billingRecurringConfigurationRepository
                .findByBillingConfigurationAndRenewalApprovalStatus(configuration, ApprovalStatus.PENDING_APPROVAL)
                .forEach(renewal -> {
                    renewal.setRenewalApprovalStatus(ApprovalStatus.REJECTED);
                    renewal.setUpdatedAt(LocalDateTime.now());
                    billingRecurringConfigurationRepository.save(renewal);
                });

        configuration.setBillingStatus(
                BillingConfigurationStatus.INACTIVE);

        /*
         * Rejected configurations must never be considered
         * manually deactivated.
         */
        configuration.setManuallyDeactivated(false);

        configuration.setRejectionReason(
                request.getRejectionReason());

        configuration.setUpdatedAt(
                LocalDateTime.now());

        BillingConfiguration saved =
                billingConfigurationRepository.save(
                        configuration);

        return mapToResponse(saved);
    }


    // =========================================================
    // MAP TO RESPONSE
    // =========================================================

    private BillingConfigurationResponseDto mapToResponse(
            BillingConfiguration configuration) {

        if (configuration == null) {
            return null;
        }

        BillingConfigurationResponseDto.BillingConfigurationResponseDtoBuilder builder = 
                BillingConfigurationResponseDto.builder()
                .billingConfigurationId(configuration.getBillingConfigurationId())

                .clientId(
                        configuration.getClient() != null
                                ? configuration.getClient().getClientId()
                                : null)

                .clientName(
                        configuration.getClient() != null
                                ? configuration.getClient().getClientName()
                                : null)

                .countryCode(
                        configuration.getClient() != null
                                ? configuration.getClient().getCountryCode()
                                : null)

                .countryName(
                        configuration.getClient() != null
                                ? configuration.getClient().getCountryName()
                                : null)

                .email(
                        configuration.getClient() != null
                                ? configuration.getClient().getEmail()
                                : null)

                .phone(
                        configuration.getClient() != null
                                ? configuration.getClient().getPhoneNumber()
                                : null)

                .projectId(
                        configuration.getProject() != null
                                ? configuration.getProject().getPmsProjectId()
                                : null)
                .pmsProjectId(
                        configuration.getProject() != null
                                ? configuration.getProject().getPmsProjectId()
                                : null)

                .primaryLocation(
                        configuration.getProject() != null
                                ? configuration.getProject().getPrimaryLocation()
                                : null)

                .projectStartDate(
                        configuration.getProject() != null
                                ? configuration.getProject().getStartDate()
                                : null)

                .projectEndDate(
                        configuration.getProject() != null
                                ? configuration.getProject().getEndDate()
                                : null)

                .projectName(
                        configuration.getProject() != null
                                ? configuration.getProject().getProjectName()
                                : null)

                .projectCode(
                        configuration.getProject() != null
                                ? configuration.getProject().getProjectCode()
                                : null)

                .projectBudget(
                        configuration.getProject() != null
                                ? configuration.getProject().getProjectBudget()
                                : null
                )
                .projectBudgetCurrency(
                        configuration.getProject() != null
                                ? configuration.getProject().getProjectBudgetCurrency()
                                : null
                )

                .contractValue(
                        configuration.getContractValue())

                .billingTypeId(
                        configuration.getBillingType() != null
                                ? configuration.getBillingType().getBillingTypeId()
                                : null)

                .billingTypeName(
                        configuration.getBillingType() != null
                                ? configuration.getBillingType().getBillingTypeName()
                                : null)

                .currencyId(
                        configuration.getCurrency() != null
                                ? configuration.getCurrency().getCurrencyId()
                                : null)

                .currencyCode(
                        configuration.getCurrency() != null
                                ? configuration.getCurrency().getCurrencyCode()
                                : null)

                .paymentTermId(
                        configuration.getPaymentTerm() != null
                                ? configuration.getPaymentTerm().getPaymentTermId()
                                : null)

                .paymentTermName(
                        configuration.getPaymentTerm() != null
                                ? configuration.getPaymentTerm().getPaymentTermName()
                                : null)

                .paymentTermCode(
                        configuration.getPaymentTerm() != null
                                ? String.valueOf(
                                configuration.getPaymentTerm().getPaymentDays())
                                : null)

                .billingFrequencyId(
                        configuration.getBillingFrequency() != null
                                ? configuration.getBillingFrequency()
                                .getBillingFrequencyId()
                                : null)

                .billingFrequencyName(
                        configuration.getBillingFrequency() != null
                                ? configuration.getBillingFrequency()
                                .getBillingFrequencyName()
                                : null)

                .taxRegionId(
                        configuration.getTaxRegion() != null
                                ? configuration.getTaxRegion().getTaxRegionId()
                                : null)

                .taxRegionName(
                        configuration.getTaxRegion() != null
                                ? configuration.getTaxRegion().getTaxRegionName()
                                : null)

                .sacCode(configuration.getSacCode())
                .taxRegionCode(
                        configuration.getTaxRegion() != null
                                ? configuration.getTaxRegion().getTaxRegionCode()
                                : null)

                .pricingModel(configuration.getPricingModel())

                .invoiceGenerationType(
                        configuration.getInvoiceGenerationType())

                .expenseBillingEligible(
                        configuration.getExpenseBillingEligible())

                .approvalStatus(
                        configuration.getApprovalStatus())

                .billingStatus(
                        configuration.getBillingStatus())

                .rejectionReason(
                        configuration.getRejectionReason())

                .effectiveFrom(
                        configuration.getEffectiveFrom())

                .effectiveTo(
                        configuration.getEffectiveTo())

                .hourlyRate(
                        configuration.getHourlyRate())

                .billingContext(
                        configuration.getBillingContext())

                .productName(
                        configuration.getProductName())

                .productDescription(
                        configuration.getProductDescription())

                .createdAt(
                        configuration.getCreatedAt())

                .updatedAt(
                        configuration.getUpdatedAt());

        // Populate billing-specific data based on billing type
        if (configuration.getBillingType() != null) {
            String billingTypeName = configuration.getBillingType().getBillingTypeName();

            if ("Fixed Price".equalsIgnoreCase(billingTypeName)) {
                builder.fixedPriceDetails(getFixedPriceDetails(configuration));
            } else if ("Recurring".equalsIgnoreCase(billingTypeName) || "Subscription".equalsIgnoreCase(billingTypeName)) {
                builder.recurringDetails(getRecurringDetails(configuration));
            } else if (TmRateCardRules.isTimeAndMaterial(billingTypeName)) {
                builder.tmRateCards(getTMRateCards(configuration));
            } else if ("Milestone Plan".equalsIgnoreCase(billingTypeName)) {
                builder.milestoneSchedules(getMilestoneSchedules(configuration));

                BillingMilestonePlanResponseDto milestonePlan = getMilestonePlanDetails(configuration);
                if (milestonePlan != null) {
                    builder.milestonePlanDetails(milestonePlan);
                    builder.paymentStructure(milestonePlan.getPaymentStructure());
                }
            }
        }

        // Add change tracking information if configuration is PENDING_APPROVAL
        if (configuration.getApprovalStatus() == ApprovalStatus.PENDING_APPROVAL) {
            snapshotRepository.findFirstByBillingConfigurationOrderByCreatedAtDesc(configuration)
                    .ifPresent(snapshot -> {
                        List<com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationChangeDto> changes =
                                changeTrackingService.getChangesForConfiguration(configuration);

                        builder.changes(changes);
                        builder.previousApprovalStatus(snapshot.getPreviousApprovalStatus().name());
                        builder.previousBillingStatus(snapshot.getPreviousBillingStatus().name());
                    });
        }

        return builder.build();
    }

    private BillingFixedPriceResponseDto getFixedPriceDetails(BillingConfiguration configuration) {
        try {
            return billingFixedPriceRepository
                    .findByBillingConfigurationAndIsActiveTrue(configuration)
                    .map(this::mapFixedPriceToResponse)
                    .orElse(null);
        } catch (Exception e) {
            log.error("Error fetching fixed price details for configuration: {}", 
                    configuration.getBillingConfigurationId(), e);
            return null;
        }
    }

    private BillingFixedPriceResponseDto mapFixedPriceToResponse(
            com.AccountReceivableManagement.entity.projectbilling_config.BillingFixedPriceConfiguration fixedPrice) {
        
        java.math.BigDecimal contractValue = fixedPrice.getContractValue();
        java.math.BigDecimal retentionPercentage = fixedPrice.getRetentionPercentage();
        java.math.BigDecimal advanceReceived = fixedPrice.getAdvanceReceived();

        // Calculate retention amount: Contract Value × Retention % / 100
        java.math.BigDecimal retentionAmount = contractValue
                .multiply(retentionPercentage)
                .divide(java.math.BigDecimal.valueOf(100), 2, 
                        java.math.RoundingMode.HALF_UP);

        // Calculate billable amount: Contract Value − Retention Amount
        java.math.BigDecimal billableAmount = contractValue.subtract(retentionAmount);

        // Calculate remaining receivable: Billable Amount − Advance Received
        java.math.BigDecimal remainingReceivable = billableAmount.subtract(advanceReceived);

        return BillingFixedPriceResponseDto.builder()
                .fixedPriceConfigurationId(fixedPrice.getFixedPriceConfigurationId())
                .billingConfigurationId(
                        fixedPrice.getBillingConfiguration() != null
                                ? fixedPrice.getBillingConfiguration().getBillingConfigurationId()
                                : null)
                .contractValue(contractValue)
                .pmsProjectBudget(fixedPrice.getPmsProjectBudget())
                .contractValueSource(fixedPrice.getContractValueSource())
                .retentionPercentage(retentionPercentage)
                .retentionAmount(retentionAmount)
                .billableAmount(billableAmount)
                .advanceReceived(advanceReceived)
                .remainingReceivable(remainingReceivable)
                .effectiveFrom(fixedPrice.getEffectiveFrom())
                .effectiveTo(fixedPrice.getEffectiveTo())
                .remarks(fixedPrice.getRemarks())
                .isActive(fixedPrice.getIsActive())
                .createdAt(fixedPrice.getCreatedAt())
                .updatedAt(fixedPrice.getUpdatedAt())
                .build();
    }

    private RecurringBillingResponseDto getRecurringDetails(BillingConfiguration configuration) {
        try {
            // The current term: the latest active one (an approved renewal follows its original).
            return billingRecurringConfigurationRepository
                    .findAllByBillingConfigurationAndIsActiveTrue(configuration).stream()
                    .max(java.util.Comparator.comparing(
                            (com.AccountReceivableManagement.entity.projectbilling_config.BillingRecurringConfiguration term)
                                    -> term.getRecurringStartDate() != null ? term.getRecurringStartDate()
                                    : java.time.LocalDate.MIN))
                    .map(this::mapRecurringToResponse)
                    .orElse(null);
        } catch (Exception e) {
            log.error("Error fetching recurring details for configuration: {}", 
                    configuration.getBillingConfigurationId(), e);
            return null;
        }
    }

    private RecurringBillingResponseDto mapRecurringToResponse(
            com.AccountReceivableManagement.entity.projectbilling_config.BillingRecurringConfiguration recurring) {
        
        return RecurringBillingResponseDto.builder()
                .recurringConfigurationId(recurring.getRecurringConfigurationId())
                .recurringName(recurring.getRecurringName())
                .contractValue(recurring.getContractValue())
                .contractValueSource(recurring.getContractValueSource())
                .billingFrequencyId(
                        recurring.getBillingFrequency() != null
                                ? recurring.getBillingFrequency().getBillingFrequencyId()
                                : null)
                .billingFrequencyName(
                        recurring.getBillingFrequency() != null
                                ? recurring.getBillingFrequency().getBillingFrequencyName()
                                : null)
                .recurringStartDate(recurring.getRecurringStartDate())
                .recurringEndDate(recurring.getRecurringEndDate())
                .renewalType(recurring.getRenewalType())
                .renewalDurationType(recurring.getRenewalDurationType())
                .renewalDurationValue(recurring.getRenewalDurationValue())
                .renewalDurationUnit(recurring.getRenewalDurationUnit())
                .renewalPricingType(recurring.getRenewalPricingType())
                .renewalContractValue(recurring.getRenewalContractValue())
                .renewalBillingFrequencyId(
                        recurring.getRenewalBillingFrequency() != null
                                ? recurring.getRenewalBillingFrequency().getBillingFrequencyId()
                                : null)
                .renewalBillingFrequencyName(
                        recurring.getRenewalBillingFrequency() != null
                                ? recurring.getRenewalBillingFrequency().getBillingFrequencyName()
                                : null)
                .renewalEffectiveFrom(recurring.getRenewalEffectiveFrom())
                .remarks(recurring.getRemarks())
                .createdAt(recurring.getCreatedAt())
                .updatedAt(recurring.getUpdatedAt())
                .build();
    }

    private java.util.List<BillingTMRateCardResponseDto> getTMRateCards(BillingConfiguration configuration) {
        try {
            return billingTMRateCardRepository
                    .findByBillingConfigurationAndIsActiveTrueOrderByRoleNameAsc(configuration)
                    .stream()
                    .map(this::mapTMRateCardToResponse)
                    .toList();
        } catch (Exception e) {
            log.error("Error fetching T&M rate cards for configuration: {}", 
                    configuration.getBillingConfigurationId(), e);
            return java.util.Collections.emptyList();
        }
    }

    private BillingTMRateCardResponseDto mapTMRateCardToResponse(
            com.AccountReceivableManagement.entity.projectbilling_config.BillingTMRateCard rateCard) {
        
        return BillingTMRateCardResponseDto.builder()
                .rateCardId(rateCard.getRateCardId())
                .roleName(rateCard.getRoleName())
                .rate(rateCard.getRate())
                .ratePeriod(rateCard.getRatePeriod())
                // Normalised the same way the rate card endpoint does, so a card read through the
                // configuration and through /tm-rate-cards never disagree about the base rate.
                .includeBaseRateInInvoice(TmRateCalculator.isIncluded(rateCard.getIncludeBaseRateInInvoice()))
                .effectiveFrom(rateCard.getEffectiveFrom())
                .effectiveTo(rateCard.getEffectiveTo())
                .remarks(rateCard.getRemarks())
                .createdAt(rateCard.getCreatedAt())
                .updatedAt(rateCard.getUpdatedAt())
                .build();
    }

    private java.util.List<BillingScheduleResponseDto> getMilestoneSchedules(BillingConfiguration configuration) {
        try {
            // Return billing schedules for the milestone plan configuration
            // These are generated from BillingPaymentEntry records
            return billingScheduleRepository
                    .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration)
                    .stream()
                    .map(this::mapScheduleToResponse)
                    .toList();
        } catch (Exception e) {
            log.error("Error fetching milestone schedules for configuration: {}",
                    configuration.getBillingConfigurationId(), e);
            return java.util.Collections.emptyList();
        }
    }

    private BillingMilestonePlanResponseDto getMilestonePlanDetails(BillingConfiguration configuration) {
        try {
            return billingMilestonePlanService
                    .findActiveByBillingConfiguration(configuration)
                    .orElse(null);
        } catch (Exception e) {
            log.error("Error fetching milestone plan details for configuration: {}",
                    configuration.getBillingConfigurationId(), e);
            return null;
        }
    }

    private BillingScheduleResponseDto mapScheduleToResponse(
            com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule schedule) {
        
        return BillingScheduleResponseDto.builder()
                .billingScheduleId(schedule.getBillingScheduleId())
                .periodNumber(schedule.getPeriodNumber())
                .periodStartDate(schedule.getPeriodStartDate())
                .periodEndDate(schedule.getPeriodEndDate())
                .billingAmount(schedule.getBillingAmount())
                .scheduleType(schedule.getScheduleType())
                .isPartialPeriod(schedule.getIsPartialPeriod())
                .periodStatus(schedule.getPeriodStatus())
                .isInvoiced(schedule.getIsInvoiced())
                .invoiceDate(schedule.getInvoiceDate())
                .remarks(schedule.getRemarks())
                .build();
    }


    // =========================================================
    // GET CLIENTS
    // =========================================================

    @Override
    public List<ClientResponseDto> getClients() {

        return clientRepository
                .findByStatusOrderByClientNameAsc(
                        RecordStatus.ACTIVE)
                .stream()
                .map(client ->
                        ClientResponseDto.builder()
                                .clientId(client.getClientId())
                                .clientName(client.getClientName())
                                .countryCode(client.getCountryCode())
                                .email(client.getEmail())
                                .phone(client.getPhoneNumber())
                                .build())
                .toList();
    }


    // =========================================================
    // GET PROJECTS
    // =========================================================

    @Override
    @Transactional(readOnly = true)
    public List<ProjectResponseDto> getProjects(UUID clientId) {

        // Get all projects for the client
        List<ProjectMasterReference> allProjects =
                projectRepository.findByClientIdOrderByProjectNameAsc(clientId);

        log.info("Available projects - clientId: {}, total projects: {}",
                clientId,
                allProjects.size());

        for (ProjectMasterReference project : allProjects) {
            log.info(
                    "Project ID: {}, Name: {}, Primary Location: {}",
                    project.getPmsProjectId(),
                    project.getProjectName(),
                    project.getPrimaryLocation()
            );
        }

        // Get projects that already have an APPROVED and ACTIVE
        // billing configuration.
        List<Long> configuredProjectIds =
                billingConfigurationRepository
                        .findByClientClientId(clientId)
                        .stream()
                        .filter(config ->
                                config.getApprovalStatus()
                                        == ApprovalStatus.APPROVED
                                        &&
                                        config.getBillingStatus()
                                                == BillingConfigurationStatus.ACTIVE
                        )
                        .map(config ->
                                config.getProject() != null
                                        ? config.getProject().getPmsProjectId()
                                        : null
                        )
                        .filter(java.util.Objects::nonNull)
                        .toList();

        return allProjects
                .stream()

                // Do not show projects that already have
                // an approved + active billing configuration.
                .filter(project ->
                        !configuredProjectIds.contains(
                                project.getPmsProjectId()
                        )
                )

                .map(project -> {

                    String projectDuration =
                            calculateProjectDuration(
                                    project.getStartDate(),
                                    project.getEndDate()
                            );

                    return ProjectResponseDto.builder()
                            .projectId(
                                    project.getPmsProjectId()
                            )
                            .pmsProjectId(
                                    project.getPmsProjectId()
                            )
                            .projectName(
                                    project.getProjectName()
                            )
                            .projectCode(
                                    project.getProjectCode()
                            )
                            .projectDuration(
                                    projectDuration
                            )
                            .projectBudget(
                                    project.getProjectBudget()
                            )
                            .projectBudgetCurrency(
                                    project.getProjectBudgetCurrency()
                            )
                            .primaryLocation(
                                    project.getPrimaryLocation())
                            .build();
                })
                .toList();
    }


    // =========================================================
    // PROJECT DURATION
    // =========================================================

    private String calculateProjectDuration(
            LocalDate startDate,
            LocalDate endDate) {

        if (startDate == null || endDate == null) {
            return null;
        }

        DateTimeFormatter formatter =
                DateTimeFormatter.ofPattern(
                        "dd-MMM-yyyy");

        return startDate.format(formatter)
                + " to "
                + endDate.format(formatter);
    }


    // =========================================================
    // EFFECTIVE DATE VALIDATION AGAINST PROJECT DURATION
    // =========================================================

    private void validateEffectiveDatesAgainstProjectDuration(
            ProjectMasterReference project,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        LocalDate projectStart = project.getStartDate();
        LocalDate projectEnd = project.getEndDate();

        // If project dates are not available, skip validation
        if (projectStart == null || projectEnd == null) {
            return;
        }

        // Validate effectiveFrom is not before project start
        if (effectiveFrom != null && effectiveFrom.isBefore(projectStart)) {
            throw new ValidationException(
                    "Effective From date cannot be before Project Start Date (" 
                    + projectStart + ").");
        }

        // Validate effectiveFrom is not after project end.
        // effectiveTo is optional, so without this check a configuration whose
        // whole window sits past the end of the project is accepted whenever
        // effectiveTo is omitted.
        if (effectiveFrom != null && effectiveFrom.isAfter(projectEnd)) {
            throw new ValidationException(
                    "Effective From date cannot be after Project End Date ("
                    + projectEnd + ").");
        }

        // Validate effectiveTo is not after project end
        if (effectiveTo != null && effectiveTo.isAfter(projectEnd)) {
            throw new ValidationException(
                    "Effective To date cannot be after Project End Date (" 
                    + projectEnd + ").");
        }

        // Validate effectiveFrom is not after effectiveTo
        if (effectiveFrom != null && effectiveTo != null 
                && effectiveFrom.isAfter(effectiveTo)) {
            throw new ValidationException(
                    "Effective From date cannot be after Effective To date.");
        }
    }


    // =========================================================
    // GET BILLING CONFIGURATION
    // =========================================================

    @Override
    public BillingConfigurationResponseDto getBillingConfiguration(
            UUID billingConfigurationId) {

        BillingConfiguration billingConfiguration =
                billingConfigurationRepository
                        .findById(billingConfigurationId)
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Billing Configuration not found with id: "
                                                + billingConfigurationId));

        return mapToResponse(billingConfiguration);
    }


    // =========================================================
    // GET ALL BILLING CONFIGURATIONS
    // =========================================================

    @Override
    @Transactional(readOnly = true)
    public List<BillingConfigurationResponseDto> getAllBillingConfigurations() {

        List<BillingConfiguration> configurations =
                billingConfigurationRepository.findAll();

        return configurations.stream()
                .map(this::mapToResponse)
                .toList();
    }


    // =========================================================
    // BILLING CONFIGURATION OVERVIEW (PAGED)
    // =========================================================

    /**
     * One page of the overview list.
     *
     * This exists because {@link #getAllBillingConfigurations()} returns every
     * configuration as a full {@code BillingConfigurationResponseDto}, and each of
     * those costs extra queries for its fixed price / recurring / rate card /
     * milestone details plus, while pending, its change snapshot. The overview
     * table shows none of that, so the page is read as a flat projection instead.
     */
    @Override
    @Transactional(readOnly = true)
    public com.AccountReceivableManagement.dto.centralizeddto.PagedResponse<BillingConfigurationSummaryDto>
    getBillingConfigurationOverview(
            BillingConfigurationOverviewFilter filter,
            int page,
            int size) {

        org.springframework.data.domain.Page<BillingConfigurationSummaryDto> result =
                billingConfigurationOverviewQueryRepository.findOverviewPage(
                        filter,
                        org.springframework.data.domain.PageRequest.of(page, size));

        /*
         * Mark the rows the Deactivate action is closed for, so the table can
         * disable it rather than offer a call that deactivateBillingConfiguration
         * will refuse. Two queries for the whole page, not two per row.
         */
        java.util.Set<UUID> alreadyInvoiced = findConfigurationIdsWithInvoiceSentToClient(
                result.getContent().stream()
                        .map(BillingConfigurationSummaryDto::getBillingConfigurationId)
                        .toList());

        result.getContent().forEach(row -> row.setInvoiceSentToClient(
                alreadyInvoiced.contains(row.getBillingConfigurationId())));

        return com.AccountReceivableManagement.dto.centralizeddto.PagedResponse.of(
                result, result.getContent());
    }

    @Override
    @Transactional(readOnly = true)
    public BillingConfigurationOverviewStatsDto getBillingConfigurationOverviewStats() {
        return billingConfigurationOverviewQueryRepository.getOverviewStats();
    }


    // =========================================================
    // UPDATE BILLING CONFIGURATION
    // =========================================================

    @Override
    @Transactional
    public BillingConfigurationResponseDto updateBillingConfiguration(
            UUID billingConfigurationId,
            BillingConfigurationRequestDto request) {

        BillingConfiguration configuration =
                billingConfigurationRepository.findById(
                                billingConfigurationId)
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Billing Configuration not found."));

        // =========================================================
        // VALIDATE EDIT LOCK
        // This endpoint serves both the new-configuration wizard
        // (final save before submit, no lock held) and the Edit
        // session on existing records (EDIT lock held). Only block
        // when another user holds the BILLING_CONFIGURATION lock;
        // @Version still guards concurrent writes without a lock.
        // =========================================================

        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                billingConfigurationId
        );

        Client client =
                clientRepository.findById(request.getClientId())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Client not found."));

        ProjectMasterReference project =
                projectRepository.findById(request.getProjectId())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Project not found."));

        BillingTypeMaster billingType =
                billingTypeRepository.findById(request.getBillingTypeId())
                        .orElseThrow(() ->
                                new ValidationException(
                                        "Selected Billing Type is inactive or does not exist."));

        if (!billingType.getIsActive()) {
            throw new ValidationException(
                    "Selected Billing Type is inactive or does not exist.");
        }

        PaymentTermsMaster paymentTerm =
                paymentTermsRepository.findById(
                                request.getPaymentTermId())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Payment Term not found."));

        BillingFrequencyMaster billingFrequency = null;
        if (request.getBillingFrequencyId() != null) {
            billingFrequency =
                    billingFrequencyRepository.findById(
                                    request.getBillingFrequencyId())
                            .orElseThrow(() ->
                                    new ResourceNotFoundException(
                                            "Billing Frequency not found."));
        }

        // Not sent (the field is defaulted, not chosen): keep the configuration's region, else the default.
        TaxRegionMaster taxRegion =
                resolveTaxRegion(request.getTaxRegionId(), configuration.getTaxRegion());

        /*
         * Currency comes from the project/PMS.
         */
        if (project.getProjectBudgetCurrency() == null
                || project.getProjectBudgetCurrency().isBlank()) {

            throw new ValidationException(
                    "Project Currency is not available from PMS.");
        }

        CurrencyMaster currency =
                currencyRepository
                        .findByCurrencyCodeIgnoreCase(
                                project.getProjectBudgetCurrency())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Currency not found: "
                                                + project.getProjectBudgetCurrency()));

        /*
         * Validate dates.
         * For Milestone Plan billing type, effectiveTo is not used for billing - the schedule
         * is driven by payment entry billingDate fields. Skip effectiveTo validation for Milestone Plan.
         */
        validateEffectiveDates(
                request.getEffectiveFrom(),
                request.getEffectiveTo());

        // Only validate effectiveTo against project duration if NOT Milestone Plan
        if (billingType == null || !"Milestone Plan".equalsIgnoreCase(billingType.getBillingTypeName())) {
            validateEffectiveDatesAgainstProjectDuration(
                    project,
                    request.getEffectiveFrom(),
                    request.getEffectiveTo());
        }

        /*
         * Update master-data relationships.
         */
        configuration.setClient(client);
        configuration.setProject(project);
        configuration.setBillingType(billingType);
        configuration.setCurrency(currency);
        configuration.setPaymentTerm(paymentTerm);
        if (billingFrequency != null) {
            configuration.setBillingFrequency(billingFrequency);
        }
        configuration.setTaxRegion(taxRegion);
        configuration.setSacCode(requireApprovedSac(request.getSacCode()));

        configuration.setExpenseBillingEligible(
                request.getExpenseBillingEligible());

        /*
         * The window as it was, so the snapshots acquired under it can be reconciled with the new one
         * below (see snapshotResyncService).
         */
        LocalDate previousEffectiveFrom = configuration.getEffectiveFrom();
        LocalDate previousEffectiveTo = configuration.getEffectiveTo();

        configuration.setEffectiveFrom(
                request.getEffectiveFrom());

        // For Milestone Plan billing type, effectiveTo is not used for billing - the schedule
        // is driven by payment entry billingDate fields. Only update effectiveTo if NOT Milestone Plan.
        if (billingType == null || !"Milestone Plan".equalsIgnoreCase(billingType.getBillingTypeName())) {
            configuration.setEffectiveTo(
                    request.getEffectiveTo());
        }

        configuration.setPricingModel(
                request.getPricingModel());

        configuration.setInvoiceGenerationType(
                request.getInvoiceGenerationType());

        /*
         * Hourly rate only applies to Standard pricing.
         */
        if (request.getPricingModel() == PricingModel.STANDARD) {
            configuration.setHourlyRate(
                    request.getHourlyRate());
        } else {
            configuration.setHourlyRate(null);
        }

        /*
         * Update contract value from request.
         * Note: For billing types with specific configurations (Fixed Price, Recurring),
         * the contract value will be updated by those services after their specific calculations.
         * This update handles cases where contract value is set directly on the configuration.
         */
        configuration.setContractValue(
                request.getContractValue()
        );

        /*
         * Handle approval state transitions based on current status.
         * This implements the required workflow:
         * - DRAFT → Edit → DRAFT (stay in draft)
         * - PENDING_APPROVAL → Edit → PENDING_APPROVAL (stay pending)
         * - APPROVED + ACTIVE → Edit → PENDING_APPROVAL + INACTIVE (require re-approval)
         * - REJECTED → Edit → DRAFT (allow correction)
         */
        boolean needsStateTransitionSave = handleApprovalStateTransition(configuration);

        if (!needsStateTransitionSave) {
            // Only update timestamp if no state transition occurred
            configuration.setUpdatedAt(LocalDateTime.now());
        }

        /*
         * A changed Effective From / Effective To re-cuts or drops billing periods that have already
         * been acquired. Cancel the snapshots the new window leaves stale (which releases their claims
         * on the underlying timesheets and expenses) and mark the configuration so that approving this
         * edit acquires the periods of the new window.
         */
        snapshotResyncService.cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, previousEffectiveFrom, previousEffectiveTo);

        BillingConfiguration saved =
                billingConfigurationRepository.save(
                        configuration);


        return mapToResponse(saved);
    }


    // =========================================================
    // APPROVAL STATE TRANSITION HELPER
    // =========================================================

    /**
     * Handles approval state transitions when a billing configuration is edited.
     * 
     * Workflow:
     * - DRAFT → Edit → DRAFT (stay in draft)
     * - PENDING_APPROVAL → Edit → PENDING_APPROVAL (stay pending)
     * - APPROVED + ACTIVE → Edit → PENDING_APPROVAL + INACTIVE (require re-approval)
     * - REJECTED → Edit → DRAFT (allow correction)
     * 
     * @param configuration The billing configuration being edited
     * @return true if the parent configuration needs to be saved with updated approval state
     */
    private boolean handleApprovalStateTransition(BillingConfiguration configuration) {
        ApprovalStatus currentStatus = configuration.getApprovalStatus();
        BillingConfigurationStatus currentBillingStatus = configuration.getBillingStatus();
        
        boolean needsSave = false;
        
        switch (currentStatus) {
            case DRAFT:
                // Stay in DRAFT - no change needed
                break;
                
            case PENDING_APPROVAL:
                // Stay in PENDING_APPROVAL - already waiting for approval
                break;
                
            case APPROVED:
                // APPROVED + ACTIVE → PENDING_APPROVAL + INACTIVE
                // This requires re-approval after editing
                configuration.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
                // The editor sent it for re-approval: they are its maker (maker-checker).
                configuration.setSubmittedByUserId(
                        com.AccountReceivableManagement.security.ActorContext.currentUserId());
                configuration.setBillingStatus(BillingConfigurationStatus.INACTIVE);
                configuration.setManuallyDeactivated(false);
                configuration.setRejectionReason(null);
                configuration.setUpdatedAt(LocalDateTime.now());
                needsSave = true;
                log.info("Edited APPROVED+ACTIVE configuration {} sent back to PENDING_APPROVAL+INACTIVE",
                        configuration.getBillingConfigurationId());
                break;
                
            case REJECTED:
                // REJECTED → DRAFT (allow correction and resubmission)
                configuration.setApprovalStatus(ApprovalStatus.DRAFT);
                configuration.setBillingStatus(BillingConfigurationStatus.INACTIVE);
                configuration.setRejectionReason(null);
                configuration.setUpdatedAt(LocalDateTime.now());
                needsSave = true;
                log.info("Edited REJECTED configuration {} moved to DRAFT",
                        configuration.getBillingConfigurationId());
                break;
        }
        
        return needsSave;
    }

    // =========================================================
    // DEACTIVATE
    // =========================================================

    @Override
    @Transactional
    public void deactivateBillingConfiguration(
            UUID billingConfigurationId) {

        BillingConfiguration configuration =
                billingConfigurationRepository
                        .findById(billingConfigurationId)
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Billing Configuration not found."));

        // Block if another user holds the BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                billingConfigurationId
        );

        /*
         * Only APPROVED configurations can be manually deactivated.
         */
        if (configuration.getApprovalStatus()
                != ApprovalStatus.APPROVED) {

            throw new ValidationException(
                    "Only approved billing configurations can be deactivated.");
        }

        /*
         * Only currently ACTIVE configurations can be deactivated.
         */
        if (configuration.getBillingStatus()
                != BillingConfigurationStatus.ACTIVE) {

            throw new ValidationException(
                    "Only active billing configurations can be deactivated.");
        }

        /*
         * A configuration that has already billed the client is closed to
         * manual deactivation.
         *
         * Once an invoice has been sent, the client holds a document that
         * names this configuration's project, period and amount, and the
         * receivable, reminders and follow-ups downstream all hang off it.
         * Deactivating would switch off the occurrences that invoice is
         * reconciled against and hide the configuration from the queues
         * finance works, while the client's obligation stands - so the answer
         * has to be no, not a warning.
         */
        if (hasInvoiceSentToClient(billingConfigurationId)) {

            throw new ValidationException(
                    "This billing configuration cannot be deactivated: an invoice "
                            + "raised from it has already been sent to the client.");
        }

        /*
         * Manual deactivation.
         *
         * This flag is important because the scheduler must NOT
         * automatically reactivate this configuration later.
         */
        configuration.setBillingStatus(
                BillingConfigurationStatus.INACTIVE);

        configuration.setManuallyDeactivated(true);

        configuration.setUpdatedAt(
                LocalDateTime.now());

        billingConfigurationRepository.save(
                configuration);

        /*
         * Deactivate future/unprocessed billing occurrences.
         * SCHEDULED and TAX_PENDING occurrences are set to inactive
         * so they no longer appear in Tax Calculation queues.
         * TAX_CALCULATED and INVOICED occurrences are preserved for audit/history.
         * 
         * This handles both:
         * - Occurrences directly linked to BillingConfiguration (Fixed Price, Milestone, T&M)
         * - Occurrences linked through RecurringConfiguration (Recurring/Subscription)
         */
        List<BillingSchedule> occurrencesToDeactivate = billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration)
                .stream()
                .filter(s -> s.getPeriodStatus() == BillingPeriodStatus.SCHEDULED 
                        || s.getPeriodStatus() == BillingPeriodStatus.TAX_PENDING)
                .toList();

        for (BillingSchedule schedule : occurrencesToDeactivate) {
            schedule.setIsActive(false);
            billingScheduleRepository.save(schedule);
        }

        log.info("Deactivated {} billing occurrences for configuration {}", 
                occurrencesToDeactivate.size(), billingConfigurationId);
    }

    /**
     * Invoice states that mean the client has the document in hand.
     *
     * <p>Only {@code SENT}. An invoice that is merely GENERATED, awaiting
     * approval, approved or READY_TO_SEND has never left the building: it can
     * still be corrected or rejected, so it must not freeze the configuration
     * it came from. {@code SENT} is set in the same transaction that records
     * the delivery, so it is the one state that cannot be walked back.</p>
     */
    private static final java.util.Set<com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus>
            CLIENT_DELIVERED_INVOICE_STATUSES = java.util.EnumSet.of(
                    com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus.SENT);

    /**
     * Whether any invoice raised from this configuration has reached the client.
     *
     * @see #findConfigurationIdsWithInvoiceSentToClient(java.util.Collection)
     */
    private boolean hasInvoiceSentToClient(UUID billingConfigurationId) {
        return !findConfigurationIdsWithInvoiceSentToClient(
                java.util.List.of(billingConfigurationId)).isEmpty();
    }

    /**
     * Which of {@code billingConfigurationIds} have an invoice the client has
     * been sent.
     *
     * <p>Two queries whatever the number of ids - one for invoices raised from
     * billing occurrences, one for those raised from Time &amp; Material
     * snapshots - so a page of the overview costs the same as a single
     * deactivation check.</p>
     */
    private java.util.Set<UUID> findConfigurationIdsWithInvoiceSentToClient(
            java.util.Collection<UUID> billingConfigurationIds) {

        if (billingConfigurationIds == null || billingConfigurationIds.isEmpty()) {
            return java.util.Set.of();
        }

        java.util.Set<UUID> blocked = new java.util.HashSet<>(
                invoiceRepository.findConfigurationIdsWithInvoiceFromOccurrences(
                        billingConfigurationIds, CLIENT_DELIVERED_INVOICE_STATUSES));

        blocked.addAll(invoiceRepository.findConfigurationIdsWithInvoiceFromSnapshots(
                billingConfigurationIds, CLIENT_DELIVERED_INVOICE_STATUSES));

        return blocked;
    }

    @Transactional
    public void deleteBillingConfiguration(UUID billingConfigurationId) {

        // Row lock first: rate-card and discount writers take configuration -> cards -> discounts, and this
        // method deletes discounts and cards before the configuration row, so locking the configuration up front
        // keeps one order and stops a concurrent card insert from slipping in between the checks and the delete.
        BillingConfiguration configuration =
                billingTMRateCardRepository.lockConfiguration(billingConfigurationId)
                        .or(() -> billingConfigurationRepository.findById(billingConfigurationId))
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Billing configuration not found."));

        // Block if another user holds the BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                billingConfigurationId
        );

        // Only allow deletion of drafts
        if (configuration.getApprovalStatus() != ApprovalStatus.DRAFT) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only draft billing configurations can be deleted.");
        }

        // A configuration that has been used by a Billing Snapshot must
        // remain available for historical integrity, even though it is
        // currently back in DRAFT status.
        if (billingSnapshotRepository.existsByBillingConfigurationId(billingConfigurationId)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "This billing configuration cannot be deleted because it is referenced by historical Billing Snapshot data.");
        }

        // Acquisition records and configuration change-tracking rows reference the configuration (non-null foreign
        // keys) and are billing/audit history. They are never deleted here, so a configuration that has them is
        // refused with a clear message instead of failing on the foreign key.
        if (billingAcquisitionRepository.existsByBillingConfiguration_BillingConfigurationId(billingConfigurationId)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "This billing configuration cannot be deleted because billing acquisition records reference it.");
        }
        if (snapshotRepository.existsByBillingConfiguration_BillingConfigurationId(billingConfigurationId)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "This billing configuration cannot be deleted because it has configuration change history.");
        }

        // Delete child configurations first
        
        // Handle Milestone Plans and their Payment Entries. ALL of them, not just the active one: a plan is deleted by
        // deactivating it, so a configuration can hold deactivated plans as well, and each one keeps a non-null foreign
        // key to the configuration - leaving them behind makes the delete below fail on that foreign key.
        for (var milestonePlan : billingMilestonePlanRepository.findByBillingConfiguration(configuration)) {
            // Delete Payment Entries first (child of Milestone Plan)
            billingPaymentEntryRepository.deleteByMilestonePlan(milestonePlan);
            // Then delete Milestone Plan (child of BillingConfiguration)
            billingMilestonePlanRepository.delete(milestonePlan);
        }

        billingFixedPriceRepository
                .deleteByBillingConfiguration(configuration);

        billingRecurringConfigurationRepository
                .deleteByBillingConfiguration(configuration);

        billingScheduleRepository
                .deleteByBillingConfiguration(configuration);

        // Discount periods reference their rate card (foreign key), so they go first. Reaching this point means
        // the configuration is a DRAFT that no snapshot references; snapshots/invoices keep their own frozen
        // copy of every discount, so no billing history is removed.
        billingTMRateCardRepository
                .deleteDiscountsByConfiguration(configuration);

        billingTMRateCardRepository
                .deleteByBillingConfiguration(configuration);

        // Finally delete parent
        billingConfigurationRepository.delete(configuration);
    }

    @Override
    @Transactional
    public BillingConfigurationDraftResponseDto createDraft(
            BillingConfigurationDraftRequestDto request) {

        // =========================================================
        // VALIDATE CLIENT
        // =========================================================
        Client client =
                clientRepository.findById(request.getClientId())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Client not found."));

        // =========================================================
        // VALIDATE PROJECT
        // =========================================================
        ProjectMasterReference project =
                projectRepository.findById(request.getProjectId())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Project not found."));

        // =========================================================
        // VALIDATE BILLING TYPE
        // =========================================================
        BillingTypeMaster billingType =
                billingTypeRepository.findById(request.getBillingTypeId())
                        .orElseThrow(() ->
                                new ValidationException(
                                        "Selected Billing Type is inactive or does not exist."));

        if (!billingType.getIsActive()) {
            throw new ValidationException(
                    "Selected Billing Type is inactive or does not exist.");
        }

        // =========================================================
        // VALIDATE PROJECT BELONGS TO CLIENT
        // =========================================================
        if (!project.getClientId().equals(client.getClientId())) {
            throw new ValidationException(
                    "Selected project does not belong to the selected client.");
        }

        // =========================================================
        // CREATE DRAFT
        // =========================================================
        BillingConfiguration configuration =
                new BillingConfiguration();

        configuration.setClient(client);
        configuration.setProject(project);

        // IMPORTANT:
        // Billing Type MUST be set during draft creation.
        configuration.setBillingType(billingType);

        // =========================================================
        // DRAFT STATUS
        // =========================================================
        configuration.setApprovalStatus(
                ApprovalStatus.DRAFT);

        configuration.setBillingStatus(
                BillingConfigurationStatus.INACTIVE);

        configuration.setManuallyDeactivated(false);

        // =========================================================
        // OPTIONAL FIELDS
        // =========================================================

        configuration.setPricingModel(
                request.getPricingModel());

        configuration.setInvoiceGenerationType(
                request.getInvoiceGenerationType());

        configuration.setExpenseBillingEligible(
                request.getExpenseBillingEligible());

        configuration.setEffectiveFrom(
                request.getEffectiveFrom());

        configuration.setEffectiveTo(
                request.getEffectiveTo());

        configuration.setHourlyRate(
                request.getHourlyRate());

        // The tax region the request carries was ignored here, so a draft never had one. A draft may be incomplete:
        // without a request value or a configured default it stays empty, and submission requires one.
        configuration.setTaxRegion(request.getTaxRegionId() != null
                ? resolveTaxRegion(request.getTaxRegionId(), null)
                : defaultTaxRegion().orElse(null));

        // Currency comes from the project/PMS. T&M rate cards and discount periods are saved
        // right after draft creation, and the discount service requires the configuration's currency.
        if (project.getProjectBudgetCurrency() != null
                && !project.getProjectBudgetCurrency().isBlank()) {
            currencyRepository
                    .findByCurrencyCodeIgnoreCase(project.getProjectBudgetCurrency())
                    .ifPresent(configuration::setCurrency);
        }

        // =========================================================
        // SAVE
        // =========================================================
        configuration.setCreatedAt(
                LocalDateTime.now());

        configuration.setUpdatedAt(
                LocalDateTime.now());

        BillingConfiguration saved =
                billingConfigurationRepository.save(
                        configuration);

        return mapToDraftResponse(saved);
    }

    @Override
    @Transactional
    public BillingConfigurationDraftResponseDto saveDraft(
            UUID billingConfigurationId,
            BillingConfigurationDraftRequestDto request) {

        // =========================================================
        // FIND EXISTING CONFIGURATION
        // =========================================================
        BillingConfiguration configuration =
                billingConfigurationRepository.findById(
                                billingConfigurationId)
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Billing Configuration not found."));

        // =========================================================
        // VALIDATE EDIT LOCK
        // Draft saves are section-level saves (wizard steps, rate
        // card, etc.) inside the editing session, so only block
        // when another user holds the BILLING_CONFIGURATION lock.
        // @Version still guards concurrent writes without a lock.
        // =========================================================

        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                billingConfigurationId
        );

        // =========================================================
        // VALIDATE EDITABLE STATUS
        // =========================================================
        boolean isDraft = configuration.getApprovalStatus() == ApprovalStatus.DRAFT;
        boolean isApprovedAndActive = configuration.getApprovalStatus() == ApprovalStatus.APPROVED
                && configuration.getBillingStatus() == BillingConfigurationStatus.ACTIVE;

        if (!isDraft && !isApprovedAndActive) {
            throw new ValidationException(
                    "Only draft or approved active billing configurations can be edited.");
        }

        // =========================================================
        // HANDLE APPROVED+ACTIVE EDIT
        // =========================================================
        BillingConfigurationSnapshot snapshot = null;
        BillingConfiguration previousConfiguration = null;

        if (isApprovedAndActive) {
            log.info("Editing APPROVED+ACTIVE configuration: {}", billingConfigurationId);

            // Clone the current configuration for comparison
            previousConfiguration = cloneConfigurationForComparison(configuration);

            // Create snapshot of the approved state
            snapshot = changeTrackingService.createSnapshot(configuration);
            log.info("Created snapshot {} for configuration {}", snapshot.getSnapshotId(), billingConfigurationId);
        }

        // =========================================================
        // FIND CLIENT
        // =========================================================
        Client client =
                clientRepository.findById(request.getClientId())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Client not found."));

        // =========================================================
        // FIND PROJECT
        // =========================================================
        ProjectMasterReference project =
                projectRepository.findById(request.getProjectId())
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Project not found."));

        // =========================================================
        // FIND BILLING TYPE
        // =========================================================
        UUID requestedBillingTypeId = request.getBillingTypeId();
        log.debug("saveDraft: Requested billingTypeId = {}", requestedBillingTypeId);

        BillingTypeMaster billingType =
                billingTypeRepository.findById(requestedBillingTypeId)
                        .orElseThrow(() -> {
                            log.error("saveDraft: Billing type NOT found with ID = {}", requestedBillingTypeId);
                            return new ValidationException(
                                    "Selected Billing Type is inactive or does not exist.");
                        });

        log.debug("saveDraft: Billing type found - ID: {}, Name: {}, IsActive: {}",
                billingType.getBillingTypeId(),
                billingType.getBillingTypeName(),
                billingType.getIsActive());

        if (!billingType.getIsActive()) {
            log.error("saveDraft: Billing type is inactive - ID: {}, Name: {}, IsActive: {}",
                    billingType.getBillingTypeId(),
                    billingType.getBillingTypeName(),
                    billingType.getIsActive());
            throw new ValidationException(
                    "Selected Billing Type is inactive or does not exist.");
        }

        // =========================================================
        // UPDATE CLIENT / PROJECT / BILLING TYPE
        // =========================================================
        configuration.setClient(client);
        configuration.setProject(project);
        configuration.setBillingType(billingType);

        // =========================================================
        // UPDATE OPTIONAL COMMERCIAL FIELDS
        // =========================================================

        if (request.getBillingFrequencyId() != null) {

            BillingFrequencyMaster billingFrequency =
                    billingFrequencyRepository
                            .findById(request.getBillingFrequencyId())
                            .orElseThrow(() ->
                                    new ResourceNotFoundException(
                                            "Billing Frequency not found."));

            configuration.setBillingFrequency(
                    billingFrequency);
        }

        if (request.getPaymentTermId() != null) {

            PaymentTermsMaster paymentTerm =
                    paymentTermsRepository
                            .findById(request.getPaymentTermId())
                            .orElseThrow(() ->
                                    new ResourceNotFoundException(
                                            "Payment Term not found."));

            configuration.setPaymentTerm(
                    paymentTerm);
        }

        if (request.getTaxRegionId() != null) {

            TaxRegionMaster taxRegion =
                    taxRegionRepository
                            .findById(request.getTaxRegionId())
                            .orElseThrow(() ->
                                    new ResourceNotFoundException(
                                            "Tax Region not found."));

            configuration.setTaxRegion(
                    taxRegion);
        } else if (configuration.getTaxRegion() == null) {
            defaultTaxRegion().ifPresent(configuration::setTaxRegion);
        }

        if (request.getSacCode() != null) {
            configuration.setSacCode(requireApprovedSac(request.getSacCode()));
        }

        // =========================================================
        // CURRENCY
        // =========================================================
        // The wizard's currencyId comes from the Expense Management currency service, so it need not
        // exist in currency_master; fall back to the currency code before giving up.
        boolean hasCurrencyCode = request.getCurrency() != null
                && !request.getCurrency().isBlank();
        CurrencyMaster currencyById = request.getCurrencyId() == null
                ? null
                : currencyRepository.findById(request.getCurrencyId()).orElse(null);

        if (currencyById != null) {

            configuration.setCurrency(currencyById);

        } else if (hasCurrencyCode) {

            CurrencyMaster currency =
                    currencyRepository
                            .findByCurrencyCodeIgnoreCase(
                                    request.getCurrency())
                            .orElseThrow(() ->
                                    new ResourceNotFoundException(
                                            "Currency not found: "
                                                    + request.getCurrency()));

            configuration.setCurrency(currency);

        } else if (request.getCurrencyId() != null) {

            throw new ResourceNotFoundException("Currency not found.");
        }

        // =========================================================
        // COMMON FIELDS
        // =========================================================
        configuration.setPricingModel(
                request.getPricingModel());

        configuration.setInvoiceGenerationType(
                request.getInvoiceGenerationType());

        configuration.setExpenseBillingEligible(
                request.getExpenseBillingEligible());

        /* The window as it was, for the snapshot reconciliation below. */
        LocalDate previousEffectiveFrom = configuration.getEffectiveFrom();
        LocalDate previousEffectiveTo = configuration.getEffectiveTo();

        configuration.setEffectiveFrom(
                request.getEffectiveFrom());

        // For Milestone Plan billing type, effectiveTo is not used for billing - the schedule
        // is driven by payment entry billingDate fields. Only update effectiveTo if NOT Milestone Plan.
        if (billingType == null || !"Milestone Plan".equalsIgnoreCase(billingType.getBillingTypeName())) {
            configuration.setEffectiveTo(
                    request.getEffectiveTo());
        }

        configuration.setHourlyRate(
                request.getHourlyRate());

        // =========================================================
        // STATUS TRANSITION
        // =========================================================
        if (isDraft) {
            // DRAFT → DRAFT (normal draft editing)
            configuration.setApprovalStatus(ApprovalStatus.DRAFT);
            configuration.setBillingStatus(BillingConfigurationStatus.INACTIVE);
            configuration.setManuallyDeactivated(false);
            configuration.setRejectionReason(null);
        } else if (isApprovedAndActive) {
            // APPROVED+ACTIVE → PENDING_APPROVAL + INACTIVE
            configuration.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
            // The editor sent it for re-approval: they are its maker (maker-checker).
            configuration.setSubmittedByUserId(
                    com.AccountReceivableManagement.security.ActorContext.currentUserId());
            configuration.setBillingStatus(BillingConfigurationStatus.INACTIVE);
            configuration.setManuallyDeactivated(false);
            configuration.setRejectionReason(null);

            log.info("Configuration {} transitioned to PENDING_APPROVAL + INACTIVE", billingConfigurationId);
        }

        configuration.setUpdatedAt(
                LocalDateTime.now());

        // =========================================================
        // RECONCILE BILLING SNAPSHOTS WITH THE NEW EFFECTIVE WINDOW
        // Cancels the snapshots the new Effective From / Effective To
        // leaves stale and marks the configuration so that approving
        // this edit acquires the periods of the new window.
        // =========================================================
        snapshotResyncService.cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, previousEffectiveFrom, previousEffectiveTo);

        // =========================================================
        // SAVE
        // =========================================================
        BillingConfiguration saved =
                billingConfigurationRepository.save(
                        configuration);

        // =========================================================
        // TRACK CHANGES FOR APPROVED+ACTIVE EDIT
        // =========================================================
        if (isApprovedAndActive && snapshot != null && previousConfiguration != null) {
            changeTrackingService.trackGeneralConfigurationChanges(
                    snapshot, previousConfiguration, saved);

            // Track billing-type-specific changes
            trackBillingTypeSpecificChanges(snapshot, saved);
        }

        return mapToDraftResponse(saved);
    }

    /**
     * Clones a BillingConfiguration for comparison purposes.
     * Creates a shallow copy to capture previous state before editing.
     */
    private BillingConfiguration cloneConfigurationForComparison(BillingConfiguration original) {
        if (original == null) {
            return null;
        }

        BillingConfiguration clone = new BillingConfiguration();
        clone.setBillingConfigurationId(original.getBillingConfigurationId());
        clone.setClient(original.getClient());
        clone.setProject(original.getProject());
        clone.setBillingType(original.getBillingType());
        clone.setCurrency(original.getCurrency());
        clone.setPaymentTerm(original.getPaymentTerm());
        clone.setBillingFrequency(original.getBillingFrequency());
        clone.setTaxRegion(original.getTaxRegion());
        clone.setSacCode(original.getSacCode());
        clone.setContractValue(original.getContractValue());
        clone.setExpenseBillingEligible(original.getExpenseBillingEligible());
        clone.setEffectiveFrom(original.getEffectiveFrom());
        clone.setEffectiveTo(original.getEffectiveTo());
        clone.setHourlyRate(original.getHourlyRate());
        clone.setPricingModel(original.getPricingModel());
        clone.setInvoiceGenerationType(original.getInvoiceGenerationType());
        clone.setBillingContext(original.getBillingContext());
        clone.setProductName(original.getProductName());
        clone.setProductDescription(original.getProductDescription());

        return clone;
    }

    /**
     * Tracks billing-type-specific configuration changes.
     * Delegates to the appropriate service based on billing type.
     */
    private void trackBillingTypeSpecificChanges(BillingConfigurationSnapshot snapshot,
                                                   BillingConfiguration configuration) {
        if (configuration.getBillingType() == null) {
            return;
        }

        String billingTypeName = configuration.getBillingType().getBillingTypeName();

        if ("Milestone Plan".equalsIgnoreCase(billingTypeName)) {
            trackMilestonePlanChanges(snapshot, configuration);
        }
        // Additional billing types can be added here as needed
    }

    /**
     * Tracks milestone plan payment entry changes.
     */
    private void trackMilestonePlanChanges(BillingConfigurationSnapshot snapshot,
                                            BillingConfiguration configuration) {
        try {
            BillingMilestonePlan milestonePlan = billingMilestonePlanRepository
                    .findByBillingConfigurationAndIsActiveTrue(configuration)
                    .orElse(null);

            if (milestonePlan != null) {
                List<BillingPaymentEntry> entries = billingPaymentEntryRepository
                        .findByMilestonePlanAndIsActiveTrueOrderBySequenceAsc(milestonePlan);

                // Store the current entries for comparison
                // Note: For a complete implementation, we would need to compare with previous entries
                // This is a placeholder for the milestone-specific change tracking
                log.debug("Tracking milestone plan changes for configuration: {}", 
                        configuration.getBillingConfigurationId());
            }
        } catch (Exception e) {
            log.error("Error tracking milestone plan changes: {}", e.getMessage(), e);
        }
    }

    private BillingConfigurationDraftResponseDto mapToDraftResponse(
            BillingConfiguration configuration) {

        return BillingConfigurationDraftResponseDto.builder()

                .billingConfigurationId(
                        configuration.getBillingConfigurationId())

                .clientId(
                        configuration.getClient() != null
                                ? configuration.getClient().getClientId()
                                : null)

                .projectId(
                        configuration.getProject() != null
                                ? configuration.getProject().getPmsProjectId()
                                : null)
                .pmsProjectId(
                        configuration.getProject() != null
                                ? configuration.getProject().getPmsProjectId()
                                : null)

                .billingTypeId(
                        configuration.getBillingType() != null
                                ? configuration.getBillingType()
                                .getBillingTypeId()
                                : null)

                .billingFrequencyId(
                        configuration.getBillingFrequency() != null
                                ? configuration.getBillingFrequency()
                                .getBillingFrequencyId()
                                : null)

                .currencyId(
                        configuration.getCurrency() != null
                                ? configuration.getCurrency()
                                .getCurrencyId()
                                : null)

                .currency(
                        configuration.getCurrency() != null
                                ? configuration.getCurrency()
                                .getCurrencyCode()
                                : null)

                .paymentTermId(
                        configuration.getPaymentTerm() != null
                                ? configuration.getPaymentTerm()
                                .getPaymentTermId()
                                : null)

                .taxRegionId(
                        configuration.getTaxRegion() != null
                                ? configuration.getTaxRegion()
                                .getTaxRegionId()
                                : null)

                .pricingModel(
                        configuration.getPricingModel())

                .invoiceGenerationType(
                        configuration.getInvoiceGenerationType())

                .expenseBillingEligible(
                        configuration.getExpenseBillingEligible())

                .effectiveFrom(
                        configuration.getEffectiveFrom())

                .effectiveTo(
                        configuration.getEffectiveTo())

                .hourlyRate(
                        configuration.getHourlyRate())

                /*
                 * New status model:
                 *
                 * Draft = INACTIVE until submitted/approved.
                 */
                .status(
                        configuration.getBillingStatus())

                /*
                 * Draft should not be active.
                 */
                .isActive(
                        configuration.getBillingStatus()
                                == BillingConfigurationStatus.ACTIVE)

                .build();
    }

    @Override
    @Transactional
    public BillingConfigurationResponseDto submitForApproval(
            UUID id) {

        BillingConfiguration configuration =
                billingConfigurationRepository.findById(id)
                        .orElseThrow(() ->
                                new ResourceNotFoundException(
                                        "Billing Configuration not found."));

        // Block if another user holds the BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                id
        );

        if (configuration.getApprovalStatus()
                != ApprovalStatus.DRAFT) {

            throw new ValidationException(
                    "Only draft configurations can be submitted for approval.");
        }

        validateEffectiveDates(configuration);

        requireBillingTermsConfigured(configuration, "submitted for approval");

        // Tax calculation needs a tax region; a draft saved without one gets the default here, or is refused.
        if (configuration.getTaxRegion() == null) {
            configuration.setTaxRegion(resolveTaxRegion(null, null));
        }

        configuration.setApprovalStatus(
                ApprovalStatus.PENDING_APPROVAL);

        // The maker, so that approve() can refuse the same user (maker-checker).
        configuration.setSubmittedByUserId(
                com.AccountReceivableManagement.security.ActorContext.currentUserId());

        /*
         * Pending approval configurations are never billable.
         */
        configuration.setBillingStatus(
                BillingConfigurationStatus.INACTIVE);

        configuration.setManuallyDeactivated(false);

        configuration.setUpdatedAt(
                LocalDateTime.now());

        BillingConfiguration saved =
                billingConfigurationRepository.save(
                        configuration);

        return mapToResponse(saved);
    }

    private void validateEffectiveDates(
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        if (effectiveFrom == null) {

            throw new ValidationException(
                    "Effective From date is required.");
        }

        if (effectiveTo != null
                && effectiveTo.isBefore(effectiveFrom)) {

            throw new ValidationException(
                    "Effective To date cannot be before Effective From date.");
        }
    }

    /** The checker of the last approval decision, from the authenticated identity. */
    private static void recordApprovalDecision(BillingConfiguration configuration,
            com.AccountReceivableManagement.security.Actor approver) {
        configuration.setApprovalDecidedByUserId(approver.userId());
        configuration.setApprovalDecidedBy(approver.label());
        configuration.setApprovalDecidedAt(LocalDateTime.now());
    }

    private void validateEffectiveDates(
            BillingConfiguration configuration) {

        if (configuration == null) {

            throw new ValidationException(
                    "Billing Configuration is required.");
        }

        validateEffectiveDates(
                configuration.getEffectiveFrom(),
                configuration.getEffectiveTo());
    }

    @Transactional
    public BillingConfigurationResponseDto expire(UUID id) {

        BillingConfiguration config =
                billingConfigurationRepository.findById(id)
                        .orElseThrow(() ->
                                new RuntimeException(
                                        "Billing configuration not found"));

        if (config.getBillingStatus()
                != BillingConfigurationStatus.ACTIVE) {

            throw new RuntimeException(
                    "Only active configurations can expire"
            );
        }

        config.setBillingStatus(
                BillingConfigurationStatus.EXPIRED
        );

        config.setUpdatedAt(LocalDateTime.now());

        return mapToResponse(
                billingConfigurationRepository.save(config)
        );
    }

    /**
     * The status this configuration should hold today. The rule itself lives in
     * {@link BillingConfigurationStatusRule}, shared with {@link BillingConfigurationStatusScheduler} so that the
     * value written at approval and the value the scheduler writes a minute later cannot disagree.
     */
    private BillingConfigurationStatus calculateBillingStatus(
            BillingConfiguration configuration,
            LocalDate today) {

        return BillingConfigurationStatusRule.statusOn(configuration, today);
    }

    @Override
    @Transactional(readOnly = true)
    public List<BillingConfigurationResponseDto> getPendingApprovals() {

        return billingConfigurationRepository
                .findByApprovalStatus(ApprovalStatus.PENDING_APPROVAL)
                .stream()
                .map(this::mapToResponse)
                .toList();
    }


    // =========================================================
    // GET AVAILABLE PROJECTS FOR NEW CONFIGURATION
    // =========================================================

    @Override
    @Transactional(readOnly = true)
    public List<ProjectResponseDto> getAvailableProjectsForNewConfiguration(UUID clientId) {

        LocalDate today = LocalDate.now();

        log.info("DEBUG: Fetching available projects for clientId: {}", clientId);

        // Fetch client information once to avoid N+1 queries
        Client client = clientRepository.findById(clientId)
                .orElseThrow(() -> new ResourceNotFoundException("Client not found."));

        // Get all projects for the client
        List<ProjectMasterReference> allProjects =
                projectRepository.findByClientIdOrderByProjectNameAsc(clientId);

        log.info("DEBUG: allProjects.size() = {}", allProjects.size());
        for (ProjectMasterReference p : allProjects) {
            log.info("DEBUG: Project - pmsProjectId: {}, projectName: {}, clientId: {}, startDate: {}, endDate: {}",
                    p.getPmsProjectId(), p.getProjectName(), p.getClientId(), p.getStartDate(), p.getEndDate());
        }

        // Get projects that already have an existing configuration
        List<Long> ineligibleProjectIds =
                projectEligibilityRepository.findIneligibleProjectIdsByClientId(clientId);

        log.info("DEBUG: ineligibleProjectIds = {}", ineligibleProjectIds);
        log.info("DEBUG: today = {}", today);

        List<ProjectMasterReference> afterEndDateFilter = allProjects
                .stream()
                // Do not show projects whose current duration has ended
                .filter(project ->
                        project.getEndDate() == null
                                || !today.isAfter(project.getEndDate())
                )
                .toList();

        log.info("DEBUG: Projects after end-date filter = {}", afterEndDateFilter.size());

        List<ProjectMasterReference> afterEligibilityFilter = afterEndDateFilter
                .stream()
                // Apply existing billing configuration eligibility rules
                .filter(project ->
                        !ineligibleProjectIds.contains(project.getPmsProjectId())
                )
                .toList();

        log.info("DEBUG: Projects after eligibility filter = {}", afterEligibilityFilter.size());

        return afterEligibilityFilter
                .stream()
                .map(project ->
                        ProjectResponseDto.builder()
                                .projectId(project.getPmsProjectId())
                                .pmsProjectId(project.getPmsProjectId())
                                .projectName(project.getProjectName())
                                .projectCode(project.getProjectCode())
                                .projectDuration(
                                        calculateProjectDuration(
                                                project.getStartDate(),
                                                project.getEndDate()
                                        )
                                )
                                .projectBudget(project.getProjectBudget())
                                .projectBudgetCurrency(
                                        project.getProjectBudgetCurrency()
                                )
                                .primaryLocation(
                                        project.getPrimaryLocation()
                                )
                                .countryCode(client.getCountryCode())
                                .email(client.getEmail())
                                .phoneNumber(client.getPhoneNumber())
                                .build()
                )
                .toList();
    }

    // =========================================================
    // BILLING SCHEDULE PREVIEW (read-only, no persistence)
    // =========================================================

    @Override
    @Transactional(readOnly = true)
    public List<BillingPeriodDto> previewSchedule(BillingSchedulePreviewRequest request) {

        BillingConfiguration configuration = null;
        if (request.getBillingConfigurationId() != null) {
            configuration = billingConfigurationRepository
                    .findById(request.getBillingConfigurationId())
                    .orElseThrow(() ->
                            new ResourceNotFoundException(
                                    "Billing Configuration not found."));
        }

        String billingType = request.getBillingType() != null
                ? request.getBillingType()
                : (configuration != null && configuration.getBillingType() != null
                        ? configuration.getBillingType().getBillingTypeName()
                        : null);

        if (billingType == null || billingType.isBlank()) {
            throw new ValidationException(
                    "Billing Type is required for schedule preview.");
        }

        String normalizedBillingType =
                billingType.trim().toUpperCase().replace(" ", "_").replace("-", "_");

        if (!normalizedBillingType.equals("FIXED_PRICE")
                && !normalizedBillingType.equals("RECURRING")) {
            throw new ValidationException(
                    "Billing Schedule Preview is supported only for Fixed Price and Recurring billing types.");
        }

        UUID billingFrequencyId = request.getBillingFrequencyId() != null
                ? request.getBillingFrequencyId()
                : (configuration != null && configuration.getBillingFrequency() != null
                        ? configuration.getBillingFrequency().getBillingFrequencyId()
                        : null);

        if (billingFrequencyId == null) {
            throw new ValidationException(
                    "Billing Frequency is required for schedule preview.");
        }

        BillingFrequencyMaster billingFrequency = billingFrequencyRepository
                .findById(billingFrequencyId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Billing Frequency not found."));

        if (!Boolean.TRUE.equals(billingFrequency.getIsActive())) {
            throw new ValidationException(
                    "Selected Billing Frequency is inactive.");
        }

        LocalDate effectiveFrom = request.getEffectiveFrom() != null
                ? request.getEffectiveFrom()
                : (configuration != null ? configuration.getEffectiveFrom() : null);

        LocalDate effectiveTo = request.getEffectiveTo() != null
                ? request.getEffectiveTo()
                : (configuration != null ? configuration.getEffectiveTo() : null);

        if (effectiveFrom == null) {
            throw new ValidationException(
                    "Effective From date is required for schedule preview.");
        }

        if (effectiveTo == null) {
            throw new ValidationException(
                    "Effective To date is required for schedule preview.");
        }

        if (effectiveFrom.isAfter(effectiveTo)) {
            throw new ValidationException(
                    "Effective From date cannot be after Effective To date.");
        }

        BigDecimal contractValue = request.getContractValue() != null
                ? request.getContractValue()
                : (configuration != null ? configuration.getContractValue() : null);

        if (contractValue == null) {
            throw new ValidationException(
                    "Contract value is required for schedule preview.");
        }

        if (contractValue.compareTo(BigDecimal.ZERO) < 0) {
            throw new ValidationException(
                    "Contract value cannot be negative.");
        }

        /*
         * One-Time is a single period spanning the full effective range,
         * mirroring BillingOccurrenceServiceImpl#generateOneTimeFixedPriceOccurrence
         * rather than the frequency's own durationValue/durationUnit.
         */
        if ("One-Time".equalsIgnoreCase(billingFrequency.getBillingFrequencyName())) {
            return List.of(BillingPeriodDto.builder()
                    .periodNumber(1)
                    .periodStartDate(effectiveFrom)
                    .periodEndDate(effectiveTo)
                    .billingAmount(contractValue.setScale(2, RoundingMode.HALF_EVEN))
                    .isPartialPeriod(false)
                    .build());
        }

        return billingPeriodCalculatorService.calculatePeriodsWithAmount(
                effectiveFrom,
                effectiveTo,
                billingFrequency.getDurationValue(),
                billingFrequency.getDurationUnit().toString(),
                contractValue);
    }


    // =========================================================
    // PROJECT-LEVEL SAC (GST / TDS compliance)
    // =========================================================

    /** Optional: validates a selected SAC against the approved SAC master. Setter-injected (absent in older tests). */
    private com.AccountReceivableManagement.service_Imple.tax_compliance.TaxComplianceConfigurationService
            taxComplianceConfigurationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTaxComplianceConfigurationService(
            com.AccountReceivableManagement.service_Imple.tax_compliance.TaxComplianceConfigurationService service) {
        this.taxComplianceConfigurationService = service;
    }

    /** Null/blank = no project SAC; otherwise it must be an approved, active SAC of the tax master. */
    private String requireApprovedSac(String sacCode) {
        if (sacCode == null || sacCode.isBlank()) {
            return null;
        }
        String code = sacCode.trim();
        if (taxComplianceConfigurationService != null) {
            taxComplianceConfigurationService.requireApprovedSac(code);
        }
        return code;
    }
}
