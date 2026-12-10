package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.BillingTMRateCardRequestDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingTMRateCardResponseDto;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTMRateCard;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTMRateDiscount;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingRatePeriod;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PricingModel;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingTMRateDiscountRepository;
import com.AccountReceivableManagement.util.TmRateCalculator;
import com.AccountReceivableManagement.util.TmRateCardRules;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingTMRateCardRepository;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingTMRateCardService;
import com.AccountReceivableManagement.entity_enums.common.LockResourceType;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingAuditAction;
import com.AccountReceivableManagement.service_interface.concurrency_approval.RecordActionLockService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationAuditService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationAuditService.FieldChange;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class BillingTMRateCardServiceImpl implements BillingTMRateCardService {

    private static final int ROLE_NAME_MAX_LENGTH = 100;

    private final BillingTMRateCardRepository billingTMRateCardRepository;
    private final BillingTMRateDiscountRepository billingTMRateDiscountRepository;
    private final BillingConfigurationRepository billingConfigurationRepository;
    private final RecordActionLockService recordActionLockService;
    private final BillingConfigurationAuditService billingConfigurationAuditService;
    private final com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository
            billingSnapshotRepository;
    private final BillingOccurrenceServiceImpl billingOccurrenceService;

    @Override
    public BillingTMRateCardResponseDto addRateCard(
            UUID billingConfigurationId,
            BillingTMRateCardRequestDto request) {

        return createRateCard(billingConfigurationId, request);
    }

    @Override
    public BillingTMRateCardResponseDto saveRateCard(
            UUID billingConfigurationId,
            BillingTMRateCardRequestDto request) {

        // Same rules as addRateCard: both create endpoints share one validated path, so neither can bypass the
        // duplicate-role / overlapping-window / pricing-model checks.
        return createRateCard(billingConfigurationId, request);
    }

    private BillingTMRateCardResponseDto createRateCard(
            UUID billingConfigurationId,
            BillingTMRateCardRequestDto request) {

        // The configuration row lock is the first read of the transaction: concurrent creates/updates for this
        // configuration queue here, and the card list read below is a locking read that sees their commits.
        BillingConfiguration configuration = lockConfiguration(billingConfigurationId);

        // Block if another user holds the parent BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                billingConfigurationId
        );

        validateBillingConfiguration(configuration);

        validateRequest(request);

        // Validate effective dates against project duration
        validateEffectiveDatesAgainstProjectDuration(
                configuration,
                request.getEffectiveFrom(),
                request.getEffectiveTo());

        String role = TmRateCardRules.normalizeRole(request.getRoleName());
        validateRoleName(role);
        validatePricingModel(configuration, role, request.getRatePeriod());
        List<BillingTMRateCard> activeCards =
                billingTMRateCardRepository.findActiveByConfigurationForUpdate(billingConfigurationId);
        TmRateCardRules.assertNoRoleConflict(
                activeCards, null, role, request.getEffectiveFrom(), request.getEffectiveTo());

        // The billing setup is updated FIRST: the configuration's own validity window follows its rate cards,
        // so the two can never disagree (the mismatch that let a card start in 2027 while the configuration
        // still billed from 2026).
        syncConfigurationWindow(
                configuration,
                windowOf(activeCards, null, request.getEffectiveFrom(), request.getEffectiveTo()));

        BillingTMRateCard rateCard =
                BillingTMRateCard.builder()
                        .billingConfiguration(configuration)
                        .roleName(role)
                        .rate(request.getRate())
                        .ratePeriod(request.getRatePeriod())
                        .effectiveFrom(request.getEffectiveFrom())
                        .effectiveTo(request.getEffectiveTo())
                        .remarks(request.getRemarks())
                        .includeBaseRateInInvoice(
                                request.getIncludeBaseRateInInvoice() == null
                                        || request.getIncludeBaseRateInInvoice())
                        .isActive(true)
                        .createdAt(LocalDateTime.now())
                        .updatedAt(LocalDateTime.now())
                        .build();

        BillingTMRateCard saved =
                billingTMRateCardRepository.save(rateCard);

        touchConfiguration(configuration);

        billingConfigurationAuditService.recordAction(
                configuration.getBillingConfigurationId(),
                BillingConfigurationAuditService.ENTITY_TM_RATE_CARD,
                saved.getRateCardId(),
                BillingAuditAction.CREATED,
                "Rate card created" + describeCard(saved) + ".");

        return mapToResponse(saved);
    }

    /**
     * Close-and-replace, not an in-place edit: the configuration's own window is brought in line with the new
     * dates first, then the card being edited is deactivated and a new active card carries the new values.
     * The old row stays exactly as it was billed, so a reader of history sees what applied at the time, and the
     * audit trail links the two ids.
     */
    @Override
    public BillingTMRateCardResponseDto updateRateCard(
            UUID rateCardId,
            BillingTMRateCardRequestDto request) {

        BillingTMRateCard rateCard = findActiveRateCard(rateCardId);

        // Lock order everywhere is configuration -> cards -> discount periods, so writers cannot deadlock.
        BillingConfiguration configuration = lockOwningConfiguration(rateCard);

        // Block if another user holds the parent BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                configuration.getBillingConfigurationId()
        );

        validateBillingConfiguration(configuration);

        validateRequest(request);

        // Validate effective dates against project duration
        validateEffectiveDatesAgainstProjectDuration(
                configuration,
                request.getEffectiveFrom(),
                request.getEffectiveTo());

        String role = TmRateCardRules.normalizeRole(request.getRoleName());
        validateRoleName(role);
        validatePricingModel(configuration, role, request.getRatePeriod());
        List<BillingTMRateCard> activeCards =
                billingTMRateCardRepository.findActiveByConfigurationForUpdate(
                        configuration.getBillingConfigurationId());
        TmRateCardRules.assertNoRoleConflict(
                activeCards,
                rateCard.getRateCardId(), role, request.getEffectiveFrom(), request.getEffectiveTo());

        // Revalidate the active discount periods against the new base rate and validity window BEFORE anything
        // is mutated, so a rejected edit changes nothing (existing discounts are never altered or deleted here).
        List<BillingTMRateDiscount> discounts =
                billingTMRateDiscountRepository.findActiveByRateCardForUpdate(rateCard.getRateCardId());
        validateDiscountsAgainstNewBaseRate(discounts, request);
        validateDiscountsWithinWindow(discounts, request.getEffectiveFrom(), request.getEffectiveTo());

        // What the replacement will hold, captured before anything is mutated.
        Boolean includeBaseRate = request.getIncludeBaseRateInInvoice() != null
                ? request.getIncludeBaseRateInInvoice()
                : rateCard.getIncludeBaseRateInInvoice();

        // 1. The billing setup is updated FIRST, so the configuration's window follows the rate card.
        syncConfigurationWindow(
                configuration,
                windowOf(activeCards, rateCard.getRateCardId(),
                        request.getEffectiveFrom(), request.getEffectiveTo()));

        LocalDateTime now = LocalDateTime.now();

        // 2. Deactivate the card being edited. Its values are left untouched: that row is now history.
        rateCard.setIsActive(false);
        rateCard.setUpdatedAt(now);
        billingTMRateCardRepository.save(rateCard);

        // 3. Create the replacement, active, carrying the new values.
        BillingTMRateCard replacement =
                billingTMRateCardRepository.save(
                        BillingTMRateCard.builder()
                                .billingConfiguration(configuration)
                                .roleName(role)
                                .rate(request.getRate())
                                .ratePeriod(request.getRatePeriod())
                                .effectiveFrom(request.getEffectiveFrom())
                                .effectiveTo(request.getEffectiveTo())
                                .remarks(request.getRemarks())
                                .includeBaseRateInInvoice(includeBaseRate == null || includeBaseRate)
                                .isActive(true)
                                .createdAt(now)
                                .updatedAt(now)
                                .build());

        // 4. Carry the active discount periods over to the replacement. They were just validated against the
        // new base rate and window, and a period left under a deactivated card would silently stop applying.
        if (discounts != null && !discounts.isEmpty()) {
            discounts.forEach(discount -> {
                discount.setRateCard(replacement);
                discount.setUpdatedAt(now);
            });
            billingTMRateDiscountRepository.saveAll(discounts);
        }

        touchConfiguration(configuration);

        // 5. Record the change: what each field became, on the new row, plus the link between the two rows.
        recordCardReplacement(configuration, rateCard, replacement, discounts == null ? 0 : discounts.size());

        return mapToResponse(replacement);
    }

    private void recordCardReplacement(BillingConfiguration configuration,
                                       BillingTMRateCard superseded,
                                       BillingTMRateCard replacement,
                                       int carriedDiscounts) {

        UUID configurationId = configuration.getBillingConfigurationId();

        billingConfigurationAuditService.recordAction(
                configurationId,
                BillingConfigurationAuditService.ENTITY_TM_RATE_CARD,
                superseded.getRateCardId(),
                BillingAuditAction.SUPERSEDED,
                "Deactivated and replaced by rate card " + replacement.getRateCardId()
                        + (carriedDiscounts > 0 ? "; " + carriedDiscounts + " discount period(s) carried over" : "")
                        + ".");

        billingConfigurationAuditService.recordFieldChanges(
                configurationId,
                BillingConfigurationAuditService.ENTITY_TM_RATE_CARD,
                replacement.getRateCardId(),
                BillingAuditAction.REPLACED,
                "Replaces rate card " + superseded.getRateCardId() + ".",
                List.of(
                        new FieldChange("roleName", superseded.getRoleName(), replacement.getRoleName()),
                        new FieldChange("rate", superseded.getRate(), replacement.getRate()),
                        new FieldChange("ratePeriod", superseded.getRatePeriod(), replacement.getRatePeriod()),
                        new FieldChange("effectiveFrom", superseded.getEffectiveFrom(), replacement.getEffectiveFrom()),
                        new FieldChange("effectiveTo", superseded.getEffectiveTo(), replacement.getEffectiveTo()),
                        new FieldChange("remarks", superseded.getRemarks(), replacement.getRemarks()),
                        new FieldChange("includeBaseRateInInvoice",
                                TmRateCalculator.isIncluded(superseded.getIncludeBaseRateInInvoice()),
                                TmRateCalculator.isIncluded(replacement.getIncludeBaseRateInInvoice()))));
    }

    @Override
    @Transactional(readOnly = true)
    public BillingTMRateCardResponseDto getRateCard(
            UUID rateCardId) {

        BillingTMRateCard rateCard =
                billingTMRateCardRepository.findById(rateCardId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Rate Card not found."));

        return mapToResponse(rateCard);
    }

    @Override
    @Transactional(readOnly = true)
    public List<BillingTMRateCardResponseDto> getAllRateCards(
            UUID billingConfigurationId) {

        BillingConfiguration configuration =
                billingConfigurationRepository.findById(billingConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Billing Configuration not found."));

        return billingTMRateCardRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByRoleNameAsc(configuration)
                .stream()
                .map(this::mapToResponse)
                .toList();
    }

    @Override
    public void deleteRateCard(
            UUID rateCardId) {

        BillingTMRateCard rateCard = findActiveRateCard(rateCardId);

        BillingConfiguration configuration = lockOwningConfiguration(rateCard);

        // Block if another user holds the parent BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                configuration.getBillingConfigurationId()
        );

        validateBillingConfiguration(configuration);

        // Soft delete, with the card's discount periods: a period must never stay active (and visible through
        // the discount APIs) under a card that no longer applies. Snapshots and invoices keep their own frozen
        // copy of every rate and discount, so history is untouched.
        LocalDateTime now = LocalDateTime.now();
        List<BillingTMRateDiscount> discounts =
                billingTMRateDiscountRepository.findActiveByRateCardForUpdate(rateCard.getRateCardId());
        if (discounts != null && !discounts.isEmpty()) {
            discounts.forEach(discount -> {
                discount.setIsActive(false);
                discount.setUpdatedAt(now);
            });
            billingTMRateDiscountRepository.saveAll(discounts);
        }

        rateCard.setIsActive(false);
        rateCard.setUpdatedAt(now);

        billingTMRateCardRepository.save(rateCard);

        // The configuration's window follows the cards that remain. With no active card left there is nothing
        // to derive it from, so the configuration keeps the window it has.
        List<BillingTMRateCard> remaining =
                billingTMRateCardRepository.findActiveByConfigurationForUpdate(
                        configuration.getBillingConfigurationId());
        syncConfigurationWindow(configuration, windowOf(remaining, rateCard.getRateCardId(), null, null));

        touchConfiguration(configuration);

        billingConfigurationAuditService.recordAction(
                configuration.getBillingConfigurationId(),
                BillingConfigurationAuditService.ENTITY_TM_RATE_CARD,
                rateCard.getRateCardId(),
                BillingAuditAction.DEACTIVATED,
                "Rate card deleted" + describeCard(rateCard)
                        + (discounts == null || discounts.isEmpty()
                        ? "." : "; " + discounts.size() + " discount period(s) deactivated with it."));
    }

    // =========================================================
    // CONFIGURATION WINDOW: THE SETUP FOLLOWS ITS RATE CARDS
    // =========================================================

    /**
     * The validity window the configuration should hold once the pending edit is applied, derived from the
     * cards that will be active: the earliest start and the latest end. {@code excludeCardId} drops the card
     * being replaced or deleted; {@code pendingFrom}/{@code pendingTo} add the card being created or the new
     * values of the one being replaced (both null when nothing is being added).
     *
     * <p>A null bound on a card is open-ended and contributes nothing, so a configuration is never narrowed
     * by a card that has no dates at all; if no card contributes a bound, that bound is returned as null and
     * {@link #syncConfigurationWindow} leaves the configuration's own value alone.</p>
     */
    private LocalDate[] windowOf(List<BillingTMRateCard> activeCards,
                                 UUID excludeCardId,
                                 LocalDate pendingFrom,
                                 LocalDate pendingTo) {

        List<LocalDate> starts = new ArrayList<>();
        List<LocalDate> ends = new ArrayList<>();

        if (activeCards != null) {
            for (BillingTMRateCard card : activeCards) {
                if (excludeCardId != null && excludeCardId.equals(card.getRateCardId())) {
                    continue;
                }
                if (card.getEffectiveFrom() != null) {
                    starts.add(card.getEffectiveFrom());
                }
                if (card.getEffectiveTo() != null) {
                    ends.add(card.getEffectiveTo());
                }
            }
        }
        if (pendingFrom != null) {
            starts.add(pendingFrom);
        }
        if (pendingTo != null) {
            ends.add(pendingTo);
        }

        return new LocalDate[]{
                starts.stream().min(LocalDate::compareTo).orElse(null),
                ends.stream().max(LocalDate::compareTo).orElse(null)
        };
    }

    /**
     * Applies that window to the configuration and audits what changed. Called before the cards themselves are
     * written, so the billing setup is always updated first.
     */
    private void syncConfigurationWindow(BillingConfiguration configuration, LocalDate[] window) {
        LocalDate newFrom = window[0] != null ? window[0] : configuration.getEffectiveFrom();
        LocalDate newTo = window[1] != null ? window[1] : configuration.getEffectiveTo();

        if (newFrom != null && newTo != null && newFrom.isAfter(newTo)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "These rate card dates would make the billing configuration start (" + newFrom
                            + ") after it ends (" + newTo + "). Update the billing configuration's effective "
                            + "dates first, then save the rate card.");
        }

        LocalDate previousFrom = configuration.getEffectiveFrom();
        LocalDate previousTo = configuration.getEffectiveTo();

        boolean changed = !Objects.equals(previousFrom, newFrom)
                || !Objects.equals(previousTo, newTo);
        if (!changed) {
            return;
        }

        assertWidensWithoutShifting(configuration, previousFrom, previousTo, newFrom, newTo);

        configuration.setEffectiveFrom(newFrom);
        configuration.setEffectiveTo(newTo);
        billingConfigurationRepository.save(configuration);

        log.info("Billing configuration {} window follows its T&M rate cards: {}..{} -> {}..{}",
                configuration.getBillingConfigurationId(), previousFrom, previousTo, newFrom, newTo);

        billingConfigurationAuditService.recordFieldChanges(
                configuration.getBillingConfigurationId(),
                BillingConfigurationAuditService.ENTITY_BILLING_CONFIGURATION,
                configuration.getBillingConfigurationId(),
                BillingAuditAction.UPDATED,
                "Effective dates updated to follow the Time & Material rate cards.",
                List.of(
                        new FieldChange("effectiveFrom", previousFrom, newFrom),
                        new FieldChange("effectiveTo", previousTo, newTo)));
    }

    /**
     * Widen, never shift: once a configuration has been acquired against, its window may only grow, and its
     * Effective From may only move in a way that leaves the existing period boundaries where they are.
     *
     * <p>Effective From anchors the whole T&amp;M billing calendar, so moving it re-cuts every period. On a
     * configuration that has already been billed that produces periods overlapping the ones already acquired -
     * a weekly configuration moved from 3 Dec to 1 Dec bills 1-7 Dec beside the 3-9 Dec it already billed, and
     * the days in common are only kept apart by the already-billed guard in
     * {@code BillingAcquisitionValidator}, leaving two invoices for one week. Moving it back by a whole number
     * of periods (3 Dec to 26 Nov, weekly) only adds earlier periods and is allowed.</p>
     *
     * <p>Before the first acquisition nothing is anchored to anything, so the window follows the rate cards
     * freely. The check is on the configuration's own effective dates, not on the cards: a card may always be
     * edited as long as the configuration's window does not have to shift to follow it.</p>
     */
    private void assertWidensWithoutShifting(BillingConfiguration configuration,
                                             LocalDate previousFrom,
                                             LocalDate previousTo,
                                             LocalDate newFrom,
                                             LocalDate newTo) {

        UUID configurationId = configuration.getBillingConfigurationId();
        if (!billingSnapshotRepository.existsByBillingConfigurationId(configurationId)) {
            return;
        }

        if (!Objects.equals(previousFrom, newFrom)
                && !billingOccurrenceService.preservesPeriodBoundaries(
                        previousFrom, newFrom, configuration.getBillingFrequency())) {

            throw new GlobalExceptionHandler.ValidationException(
                    "This rate card would move the billing configuration's Effective From from "
                            + describeDate(previousFrom) + " to " + describeDate(newFrom)
                            + ", which re-cuts every billing period. This configuration has already been "
                            + "acquired for billing, so the periods already billed would overlap the new ones. "
                            + "Keep the rate card's start on " + describeDate(previousFrom)
                            + ", or move it back by whole billing periods, or cancel the existing billing "
                            + "snapshots first.");
        }

        if (!Objects.equals(previousTo, newTo) && narrows(previousTo, newTo)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "This rate card would move the billing configuration's Effective To from "
                            + describeDate(previousTo) + " to " + describeDate(newTo)
                            + ", shortening a configuration that has already been acquired for billing. "
                            + "Extend it instead, or cancel the existing billing snapshots first.");
        }
    }

    /** True when the new end date closes the window earlier than before; a null end date is open-ended. */
    private boolean narrows(LocalDate previousTo, LocalDate newTo) {
        if (newTo == null) {
            return false;
        }
        return previousTo == null || newTo.isBefore(previousTo);
    }

    private String describeDate(LocalDate date) {
        return date != null ? date.toString() : "no date";
    }

    private String describeCard(BillingTMRateCard card) {
        return " (" + (card.getRoleName() != null ? "role '" + card.getRoleName() + "', " : "")
                + card.getRate() + " " + card.getRatePeriod() + ", "
                + (card.getEffectiveFrom() != null ? card.getEffectiveFrom() : "no start date") + " to "
                + (card.getEffectiveTo() != null ? card.getEffectiveTo() : "no end date") + ")";
    }

    /** An already-deleted card is "not found", so a repeated delete or an edit of a deleted card changes nothing. */
    private BillingTMRateCard findActiveRateCard(UUID rateCardId) {
        return billingTMRateCardRepository.findById(rateCardId)
                .filter(card -> !Boolean.FALSE.equals(card.getIsActive()))
                .orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException(
                                "Rate Card not found."));
    }

    private BillingConfiguration lockConfiguration(UUID billingConfigurationId) {
        return billingTMRateCardRepository.lockConfiguration(billingConfigurationId)
                .or(() -> billingConfigurationRepository.findById(billingConfigurationId))
                .orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException(
                                "Billing Configuration not found."));
    }

    private BillingConfiguration lockOwningConfiguration(BillingTMRateCard rateCard) {
        BillingConfiguration owner = rateCard.getBillingConfiguration();
        return billingTMRateCardRepository.lockConfiguration(owner.getBillingConfigurationId()).orElse(owner);
    }

    /**
     * Any change to a rate card is a commercial change to the configuration: an approved configuration goes back
     * to PENDING_APPROVAL + INACTIVE and must be re-approved (the same rule discount periods already follow).
     */
    private void touchConfiguration(BillingConfiguration configuration) {
        handleApprovalStateTransition(configuration);
        configuration.setUpdatedAt(LocalDateTime.now());
        billingConfigurationRepository.save(configuration);
    }

    private void validateRoleName(String role) {
        if (role != null && role.length() > ROLE_NAME_MAX_LENGTH) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Role name must be at most " + ROLE_NAME_MAX_LENGTH + " characters.");
        }
    }

    /**
     * A card the billing engine would reject or silently ignore is refused up front.
     * ROLE_BASED billing resolves cards by role and needs an HOURLY rate for timesheet work; STANDARD billing
     * ignores role-specific cards entirely. A configuration with no pricing model set is not checked.
     */
    private void validatePricingModel(BillingConfiguration configuration, String role, BillingRatePeriod ratePeriod) {
        PricingModel model = configuration.getPricingModel();
        if (model == PricingModel.ROLE_BASED) {
            if (role == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Role name is required for Role-Based pricing.");
            }
            if (ratePeriod != BillingRatePeriod.HOURLY) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Role-Based rate cards must use an HOURLY rate period; timesheet billing has no "
                                + "billing-unit conversion for " + ratePeriod + ".");
            }
        } else if (model == PricingModel.STANDARD && role != null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Role-specific rate cards are only used with Role-Based pricing; this billing configuration "
                            + "uses Standard pricing. Remove the role name or change the pricing model.");
        }
    }

    private void validateDiscountsAgainstNewBaseRate(
            List<BillingTMRateDiscount> discounts,
            BillingTMRateCardRequestDto request) {

        if (discounts == null || discounts.isEmpty()) {
            return;
        }
        // Discounts exist only on HOURLY rate cards (no billing-unit conversion is defined).
        if (request.getRatePeriod() != BillingRatePeriod.HOURLY) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The rate period cannot be changed to " + request.getRatePeriod()
                            + " while the rate card has active discount periods; remove them first.");
        }
        for (BillingTMRateDiscount discount : discounts) {
            try {
                TmRateCalculator.apply(request.getRate(), discount.getDiscountType(), discount.getDiscountValue());
            } catch (GlobalExceptionHandler.ValidationException ex) {
                throw new GlobalExceptionHandler.ValidationException(
                        "The new rate would invalidate the discount period '" + discount.getPeriodName()
                                + "' (" + discount.getEffectiveFrom() + " to " + discount.getEffectiveTo()
                                + "): " + ex.getMessage());
            }
        }
    }

    /**
     * Existing discount periods must stay inside the card's validity window (inclusive; a null bound is
     * open-ended). Periods are never moved, truncated or deleted here: the edit is rejected instead.
     */
    private void validateDiscountsWithinWindow(
            List<BillingTMRateDiscount> discounts,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        if (discounts == null) {
            return;
        }
        for (BillingTMRateDiscount discount : discounts) {
            if (!TmRateCardRules.within(discount.getEffectiveFrom(), discount.getEffectiveTo(),
                    effectiveFrom, effectiveTo)) {
                throw new GlobalExceptionHandler.ValidationException(
                        "The new effective dates would leave the discount period '" + discount.getPeriodName()
                                + "' (" + discount.getEffectiveFrom() + " to " + discount.getEffectiveTo()
                                + ") outside the rate card's validity window ("
                                + (effectiveFrom != null ? effectiveFrom : "no start date") + " to "
                                + (effectiveTo != null ? effectiveTo : "no end date")
                                + "). Adjust or remove the discount period first.");
            }
        }
    }

    private void validateBillingConfiguration(
            BillingConfiguration configuration) {

        if (configuration.getBillingType() == null ||
                !configuration.getBillingType()
                        .getBillingTypeName()
                        .trim()
                        .equalsIgnoreCase("Timesheet Based")) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Time & Material Rate Cards can only be created for Time & Material billing.");
        }

        // Removed validation that blocked editing approved configurations.
        // Approved configurations can now be edited, which will trigger
        // the approval state transition to PENDING_APPROVAL + INACTIVE.
    }

    private void validateRequest(
            BillingTMRateCardRequestDto request) {

        if (request.getEffectiveFrom() != null &&
                request.getEffectiveTo() != null &&
                request.getEffectiveFrom()
                        .isAfter(request.getEffectiveTo())) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From cannot be after Effective To.");
        }
    }

    private void validateEffectiveDatesAgainstProjectDuration(
            BillingConfiguration configuration,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        var project = configuration.getProject();
        LocalDate projectStart = project.getStartDate();
        LocalDate projectEnd = project.getEndDate();

        // If project dates are not available, skip validation
        if (projectStart == null || projectEnd == null) {
            return;
        }

        // Validate effectiveFrom is not before project start
        if (effectiveFrom != null && effectiveFrom.isBefore(projectStart)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From date cannot be before Project Start Date ("
                    + projectStart + ").");
        }

        // Validate effectiveTo is not after project end
        if (effectiveTo != null && effectiveTo.isAfter(projectEnd)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective To date cannot be after Project End Date ("
                    + projectEnd + ").");
        }
    }

    private BillingTMRateCardResponseDto mapToResponse(
            BillingTMRateCard rateCard) {

        return BillingTMRateCardResponseDto.builder()
                .rateCardId(rateCard.getRateCardId())
                .roleName(rateCard.getRoleName())
                .rate(rateCard.getRate())
                .ratePeriod(rateCard.getRatePeriod())
                .effectiveFrom(rateCard.getEffectiveFrom())
                .effectiveTo(rateCard.getEffectiveTo())
                .remarks(rateCard.getRemarks())
                .includeBaseRateInInvoice(TmRateCalculator.isIncluded(rateCard.getIncludeBaseRateInInvoice()))
                .createdAt(rateCard.getCreatedAt())
                .updatedAt(rateCard.getUpdatedAt())
                .build();
    }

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
     */
    static void handleApprovalStateTransition(BillingConfiguration configuration) {
        ApprovalStatus currentStatus = configuration.getApprovalStatus();
        if (currentStatus == null) {
            return;
        }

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
                configuration.setBillingStatus(BillingConfigurationStatus.INACTIVE);
                configuration.setManuallyDeactivated(false);
                configuration.setRejectionReason(null);
                break;

            case REJECTED:
                // REJECTED → DRAFT (allow correction and resubmission)
                configuration.setApprovalStatus(ApprovalStatus.DRAFT);
                configuration.setBillingStatus(BillingConfigurationStatus.INACTIVE);
                configuration.setRejectionReason(null);
                break;
        }
    }
}
