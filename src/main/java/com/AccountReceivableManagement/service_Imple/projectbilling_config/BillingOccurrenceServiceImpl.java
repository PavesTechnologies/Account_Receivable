package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingFixedPriceConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingFrequencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingPaymentEntry;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingRecurringConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingType;
import com.AccountReceivableManagement.integration.billing_data_acquisition.BillingConfigurationIntegrationImpl;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingPeriodDto;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingScheduleType;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.MilestoneTaxReadiness;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PaymentStructure;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.RenewalDurationUnit;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import org.springframework.dao.DataIntegrityViolationException;
import com.AccountReceivableManagement.entity.project_entity.ProjectMilestoneReference;
import com.AccountReceivableManagement.repo.project.ProjectMilestoneReferenceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingFixedPriceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingFrequencyMasterRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingPaymentEntryRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingMilestonePlanRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingRecurringConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingOccurrenceTransactionService;
import com.AccountReceivableManagement.util.TmRateCardRules;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class BillingOccurrenceServiceImpl {

    private final BillingScheduleRepository billingScheduleRepository;
    private final BillingFixedPriceRepository billingFixedPriceRepository;
    private final BillingRecurringConfigurationRepository billingRecurringConfigurationRepository;
    private final BillingMilestonePlanRepository billingMilestonePlanRepository;
    private final BillingPaymentEntryRepository billingPaymentEntryRepository;
    private final BillingPeriodCalculatorServiceImpl billingPeriodCalculatorService;
    private final com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository billingConfigurationRepository;
    private final BillingFrequencyMasterRepository billingFrequencyRepository;
    private final TaxCalculationRepository taxCalculationRepository;
    private final com.AccountReceivableManagement.repo.automatic_billing.AutomaticBillingRunRepository automaticBillingRunRepository;
    private final BillingOccurrenceTransactionService billingOccurrenceTransactionService;
    private final ProjectMilestoneReferenceRepository projectMilestoneReferenceRepository;

    /**
     * Logged immediately before every BillingSchedule insert so a duplicate
     * (configuration, start, end) key can be traced to the call that produced it.
     */
    private void logScheduleInsert(String source, BillingSchedule schedule) {
        log.info("[BillingScheduleInsert] source=BillingOccurrenceServiceImpl.{} configurationId={} recurringId={} "
                        + "periodStart={} periodEnd={} scheduleType={} periodNumber={}",
                source,
                schedule.getBillingConfiguration() != null
                        ? schedule.getBillingConfiguration().getBillingConfigurationId() : null,
                schedule.getRecurringConfiguration() != null
                        ? schedule.getRecurringConfiguration().getRecurringConfigurationId() : null,
                schedule.getPeriodStartDate(), schedule.getPeriodEndDate(),
                schedule.getScheduleType(), schedule.getPeriodNumber());
    }

    private void validateConfigurationApproved(BillingConfiguration configuration) {
        if (configuration.getApprovalStatus() != ApprovalStatus.APPROVED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Configuration must be APPROVED to generate Billing Occurrences. Current status: " +
                    configuration.getApprovalStatus());
        }
    }

    public void generateOccurrencesForFixedPrice(UUID billingConfigurationId) {
        BillingConfiguration configuration = billingConfigurationRepository
                .findById(billingConfigurationId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing Configuration not found"));

        validateConfigurationApproved(configuration);

        BillingFixedPriceConfiguration fixedPrice = billingFixedPriceRepository
                .findByBillingConfigurationAndIsActiveTrue(configuration)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Fixed Price Configuration not found"));

        LocalDate effectiveFrom = fixedPrice.getEffectiveFrom() != null
                ? fixedPrice.getEffectiveFrom()
                : configuration.getEffectiveFrom();

        LocalDate effectiveTo = fixedPrice.getEffectiveTo() != null
                ? fixedPrice.getEffectiveTo()
                : configuration.getEffectiveTo();

        if (effectiveFrom == null || effectiveTo == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From and Effective To dates are required for Fixed Price billing");
        }

        if (effectiveFrom.isAfter(effectiveTo)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From cannot be after Effective To");
        }

        BillingFrequencyMaster frequency = configuration.getBillingFrequency();
        if (frequency == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency is required for Fixed Price billing");
        }

        String frequencyName = frequency.getBillingFrequencyName().trim();

        if (frequencyName.equalsIgnoreCase("One-Time")) {
            generateOneTimeFixedPriceOccurrence(configuration, fixedPrice, effectiveFrom, effectiveTo);
        } else {
            generateRecurringFixedPriceOccurrences(configuration, fixedPrice, frequency, effectiveFrom, effectiveTo);
        }
    }

    public void generateOccurrencesForRecurring(UUID billingConfigurationId) {
        BillingConfiguration configuration = billingConfigurationRepository
                .findById(billingConfigurationId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing Configuration not found"));

        validateConfigurationApproved(configuration);

        List<BillingRecurringConfiguration> terms = activeRecurringTerms(configuration);
        if (terms.isEmpty()) {
            throw new GlobalExceptionHandler.ResourceNotFoundException("Recurring Configuration not found");
        }
        for (BillingRecurringConfiguration recurring : terms) {
            generateRecurringTerm(configuration, recurring);
        }
    }

    /**
     * The active recurring terms of a configuration, earliest first: the
     * original term and its approved renewals. Each term has its own dates,
     * contract value and occurrences; renewal terms never overlap
     * (RecurringBillingServiceImpl.renew).
     */
    private List<BillingRecurringConfiguration> activeRecurringTerms(BillingConfiguration configuration) {
        return billingRecurringConfigurationRepository.findAllByBillingConfigurationAndIsActiveTrue(configuration)
                .stream()
                .sorted(java.util.Comparator.comparing(
                        (BillingRecurringConfiguration term) -> term.getRecurringStartDate() != null
                                ? term.getRecurringStartDate() : configuration.getEffectiveFrom(),
                        java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())))
                .toList();
    }

    /**
     * Approval of the configuration approves its pending renewals: each
     * becomes an active term (and so gets its occurrences); the terms it
     * renews are left as they are and keep billing their own periods.
     */
    private void activateApprovedRenewals(BillingConfiguration configuration) {
        List<BillingRecurringConfiguration> pending = billingRecurringConfigurationRepository
                .findByBillingConfigurationAndRenewalApprovalStatus(configuration, ApprovalStatus.PENDING_APPROVAL);
        for (BillingRecurringConfiguration renewal : pending) {
            renewal.setRenewalApprovalStatus(ApprovalStatus.APPROVED);
            renewal.setIsActive(true);
            renewal.setUpdatedAt(java.time.LocalDateTime.now());
            billingRecurringConfigurationRepository.save(renewal);
            log.info("Renewal term {} ({} to {}) approved and activated for Billing Configuration {}",
                    renewal.getRecurringConfigurationId(), renewal.getRecurringStartDate(),
                    renewal.getRecurringEndDate(), configuration.getBillingConfigurationId());
        }
    }

    private void generateRecurringTerm(BillingConfiguration configuration, BillingRecurringConfiguration recurring) {
        LocalDate effectiveFrom = recurring.getRecurringStartDate() != null
                ? recurring.getRecurringStartDate()
                : configuration.getEffectiveFrom();

        LocalDate effectiveTo = recurring.getRecurringEndDate() != null
                ? recurring.getRecurringEndDate()
                : configuration.getEffectiveTo();

        if (effectiveFrom == null || effectiveTo == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Recurring Start Date and Recurring End Date are required");
        }

        if (effectiveFrom.isAfter(effectiveTo)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Recurring Start Date cannot be after Recurring End Date");
        }

        BillingFrequencyMaster frequency = recurring.getBillingFrequency() != null
                ? recurring.getBillingFrequency()
                : configuration.getBillingFrequency();

        if (frequency == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency is required for Recurring billing");
        }

        generateRecurringOccurrences(configuration, recurring, frequency, effectiveFrom, effectiveTo);
    }

    public void reconcileOccurrencesOnConfigurationUpdate(UUID billingConfigurationId) {
        BillingConfiguration configuration = billingConfigurationRepository
                .findById(billingConfigurationId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing Configuration not found"));

        validateConfigurationApproved(configuration);

        BillingTypeMaster billingType = configuration.getBillingType();
        if (billingType == null) {
            return;
        }

        Map<UUID, String> occurrencesBefore = occurrenceStates(configuration);

        // Same billing-type resolution as requireOccurrenceBillable and acquisition, so a renamed billing type
        // (e.g. "Fixed-Price") cannot silently skip reconciliation.
        BillingType resolvedType = BillingConfigurationIntegrationImpl.toBillingTypeEnum(
                billingType.getBillingTypeName());

        if (resolvedType == BillingType.FIXED_PRICE) {
            reconcileFixedPriceOccurrences(configuration);
        } else if (resolvedType == BillingType.RETAINER) {
            reconcileRecurringOccurrences(configuration);
        } else if (resolvedType == BillingType.MILESTONE) {
            reconcileMilestonePlanOccurrences(configuration);
        }

        requeueFailedRunsOfUnbilledOccurrences(configuration, occurrencesBefore);
    }

    /** What reconciliation may change about each occurrence, to see which ones it re-planned. */
    private Map<UUID, String> occurrenceStates(BillingConfiguration configuration) {
        Map<UUID, String> states = new HashMap<>();
        for (BillingSchedule s : billingScheduleRepository.findByBillingConfiguration(configuration)) {
            states.put(s.getBillingScheduleId(), s.getIsActive() + "|" + s.getPeriodStartDate() + "|"
                    + s.getPeriodEndDate() + "|" + s.getBillingDate() + "|"
                    + (s.getBillingAmount() == null ? null : s.getBillingAmount().stripTrailingZeros()));
        }
        return states;
    }

    /**
     * After a re-approval, an automatic billing run that failed is made due
     * again when the re-approval can have addressed its failure: its
     * occurrence was re-planned (amount, dates or reactivation), or it failed
     * on configuration eligibility before any billing step. It is retried
     * against the approved plan instead of keeping the occurrence from ever
     * being billed; no new run is created for an occurrence that has one.
     * Only FAILED runs of active, unbilled occurrences are touched.
     */
    private void requeueFailedRunsOfUnbilledOccurrences(BillingConfiguration configuration,
            Map<UUID, String> occurrencesBefore) {
        Map<UUID, String> occurrencesAfter = occurrenceStates(configuration);
        List<UUID> unbilled = billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration).stream()
                .filter(s -> !isBilled(s) && BillingSchedule.UNBILLED_STATUSES.contains(s.getPeriodStatus()))
                .map(BillingSchedule::getBillingScheduleId)
                .toList();
        if (unbilled.isEmpty()) {
            return;
        }
        List<UUID> replanned = unbilled.stream()
                .filter(id -> !java.util.Objects.equals(occurrencesBefore.get(id), occurrencesAfter.get(id)))
                .toList();
        int requeued = automaticBillingRunRepository.requeueFailedRunsOfOccurrences(unbilled,
                // An empty IN list is not portable SQL; no id matches the placeholder.
                replanned.isEmpty() ? List.of(new UUID(0L, 0L)) : replanned,
                java.time.LocalDateTime.now());
        if (requeued > 0) {
            log.info("Re-queued {} failed automatic billing run(s) of Billing Configuration {} after re-approval.",
                    requeued, configuration.getBillingConfigurationId());
        }
    }

    private void generateOneTimeFixedPriceOccurrence(
            BillingConfiguration configuration,
            BillingFixedPriceConfiguration fixedPrice,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        // A One-Time contract is one obligation. Any of its occurrences for other
        // dates is either already in billing - then the dates cannot move, or a
        // second full-value occurrence would exist - or still SCHEDULED, and is
        // retired so exactly one active occurrence remains.
        List<BillingSchedule> forOtherDates = billingScheduleRepository.findByBillingConfiguration(configuration)
                .stream()
                .filter(s -> !(effectiveFrom.equals(s.getPeriodStartDate()) && effectiveTo.equals(s.getPeriodEndDate())))
                .toList();
        forOtherDates.stream()
                .filter(s -> Boolean.TRUE.equals(s.getIsInvoiced())
                        || (Boolean.TRUE.equals(s.getIsActive())
                        && s.getPeriodStatus() != BillingPeriodStatus.SCHEDULED
                        && s.getPeriodStatus() != BillingPeriodStatus.CANCELLED))
                .findFirst()
                .ifPresent(inBilling -> {
                    throw new GlobalExceptionHandler.ValidationException(
                            "The One-Time Fixed Price occurrence " + inBilling.getPeriodStartDate() + " to "
                                    + inBilling.getPeriodEndDate() + " is already "
                                    + (Boolean.TRUE.equals(inBilling.getIsInvoiced()) ? "INVOICED"
                                    : inBilling.getPeriodStatus())
                                    + "; it cannot be re-dated to " + effectiveFrom + " to " + effectiveTo
                                    + " without creating a second full-value obligation. Use the Finance "
                                    + "correction process.");
                });
        List<BillingSchedule> staleScheduled = forOtherDates.stream()
                .filter(s -> Boolean.TRUE.equals(s.getIsActive()) && s.getPeriodStatus() == BillingPeriodStatus.SCHEDULED)
                .toList();
        if (!staleScheduled.isEmpty()) {
            retireReplaceableOccurrences(staleScheduled);
        }

        BillingSchedule schedule = BillingSchedule.builder()
                .billingConfiguration(configuration)
                .periodNumber(1)
                .periodStartDate(effectiveFrom)
                .periodEndDate(effectiveTo)
                .billingDate(effectiveTo)
                .billingAmount(fixedPrice.getContractValue())
                .scheduleType(BillingScheduleType.PRIMARY)
                .isPartialPeriod(false)
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .taxStatus(BillingPeriodStatus.PENDING)
                .isInvoiced(false)
                .isActive(true)
                .build();

        try {
            persistOccurrencesIdempotently("generateOneTimeFixedPriceOccurrence", List.of(schedule));

            log.info(
                    "Generated one-time occurrence for Fixed Price configuration {} with period {} to {}",
                    configuration.getBillingConfigurationId(),
                    effectiveFrom,
                    effectiveTo
            );

        } catch (DataIntegrityViolationException e) {
            log.error(
                    "Data integrity violation while saving ONE-TIME billing occurrence for configuration {}. " +
                    "Period: {} to {}. Root cause: {}. This may indicate a duplicate occurrence.",
                    configuration.getBillingConfigurationId(),
                    effectiveFrom,
                    effectiveTo,
                    e.getMostSpecificCause().getMessage(),
                    e
            );
            throw e;
        } catch (Exception e) {

            log.error(
                    "Failed to save ONE-TIME billing occurrence for configuration {}. " +
                    "Period: {} to {}. Root cause: {}",
                    configuration.getBillingConfigurationId(),
                    effectiveFrom,
                    effectiveTo,
                    e.getMessage(),
                    e
            );

            throw e;
        }
    }

    private void generateRecurringFixedPriceOccurrences(
            BillingConfiguration configuration,
            BillingFixedPriceConfiguration fixedPrice,
            BillingFrequencyMaster frequency,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        String frequencyName = frequency.getBillingFrequencyName() != null 
                ? frequency.getBillingFrequencyName().trim().toLowerCase() 
                : "";

        if (effectiveFrom.isAfter(effectiveTo)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From cannot be after Effective To.");
        }

        List<BillingSchedule> existingSchedules = billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration);

        List<BillingSchedule> processedSchedules = existingSchedules.stream()
                .filter(s -> s.getPeriodStatus() == BillingPeriodStatus.TAX_CALCULATED ||
                        s.getPeriodStatus() == BillingPeriodStatus.INVOICED)
                .toList();

        LocalDate generationStartDate = effectiveFrom;
        if (!processedSchedules.isEmpty()) {
            LocalDate lastProcessedDate = processedSchedules.stream()
                    .map(BillingSchedule::getPeriodEndDate)
                    .max(LocalDate::compareTo)
                    .orElse(effectiveFrom);
            generationStartDate = lastProcessedDate.plusDays(1);
        }

        if (generationStartDate.isAfter(effectiveTo)) {
            log.info("No new occurrences to generate for Fixed Price configuration {}", configuration.getBillingConfigurationId());
            return;
        }

        BigDecimal remainingValue = unbilledRemainder(fixedPrice.getContractValue(), processedSchedules,
                "Fixed Price", configuration);
        if (remainingValue.signum() == 0) {
            log.info("Fixed Price configuration {} is fully billed; no further occurrences are generated.",
                    configuration.getBillingConfigurationId());
            return;
        }

        List<BillingSchedule> newSchedules = calculateAndCreateSchedules(
                configuration,
                null,
                frequency,
                effectiveFrom,
                generationStartDate,
                effectiveTo,
                // Only what the retained billed periods have not already billed.
                remainingValue,
                BillingScheduleType.PRIMARY,
                // Numbered from the retained processed periods, so a period that
                // is regenerated while its occurrence is still kept keeps its number.
                processedSchedules.size() + 1
        );

// Add this check here
        if (newSchedules.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException(
                    "No billing schedule was generated for Fixed Price configuration "
                            + configuration.getBillingConfigurationId()
                            + ". Please verify Effective From, Effective To and Billing Frequency."
            );
        }

        try {
            persistOccurrencesIdempotently("generateRecurringFixedPriceOccurrences", newSchedules);

            log.info(
                    "Generated {} occurrences for Fixed Price configuration {} from {} to {}",
                    newSchedules.size(),
                    configuration.getBillingConfigurationId(),
                    generationStartDate,
                    effectiveTo
            );
            log.info("Generated {} occurrences for Fixed Price configuration {} from {} to {}",
                    newSchedules.size(), configuration.getBillingConfigurationId(), generationStartDate, effectiveTo);
        } catch (DataIntegrityViolationException e) {
            log.error(
                    "Data integrity violation while saving billing schedules for Fixed Price configuration {}. " +
                    "Generation range: {} to {}. Occurrences to save: {}. Root cause: {}. This may indicate duplicate occurrences.",
                    configuration.getBillingConfigurationId(),
                    generationStartDate,
                    effectiveTo,
                    newSchedules.size(),
                    e.getMostSpecificCause().getMessage(),
                    e
            );
            throw e;
        } catch (Exception e) {
            log.error(
                    "Failed to save billing schedules for Fixed Price configuration {}. " +
                    "Generation range: {} to {}. Occurrences to save: {}. Root cause: {}",
                    configuration.getBillingConfigurationId(),
                    generationStartDate,
                    effectiveTo,
                    newSchedules.size(),
                    e.getMessage(),
                    e
            );
            throw e;
        }
    }

    private void generateRecurringOccurrences(
            BillingConfiguration configuration,
            BillingRecurringConfiguration recurring,
            BillingFrequencyMaster frequency,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        // For Recurring billing, require a positive period (at least one day)
        if (effectiveFrom.isAfter(effectiveTo) || effectiveFrom.isEqual(effectiveTo)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Recurring billing requires a positive period. Recurring Start Date must be before Recurring End Date.");
        }

        List<BillingSchedule> existingSchedules = billingScheduleRepository
                .findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(recurring);

        List<BillingSchedule> processedSchedules = existingSchedules.stream()
                .filter(s -> s.getPeriodStatus() == BillingPeriodStatus.TAX_CALCULATED ||
                        s.getPeriodStatus() == BillingPeriodStatus.INVOICED)
                .toList();

        LocalDate generationStartDate = effectiveFrom;
        if (!processedSchedules.isEmpty()) {
            LocalDate lastProcessedDate = processedSchedules.stream()
                    .map(BillingSchedule::getPeriodEndDate)
                    .max(LocalDate::compareTo)
                    .orElse(effectiveFrom);
            generationStartDate = lastProcessedDate.plusDays(1);
        }

        if (generationStartDate.isAfter(effectiveTo)) {
            log.info("No new occurrences to generate for Recurring configuration {}", recurring.getRecurringConfigurationId());
            return;
        }

        BigDecimal remainingValue = unbilledRemainder(recurring.getContractValue(), processedSchedules,
                "Recurring", configuration);
        if (remainingValue.signum() == 0) {
            log.info("Recurring configuration {} is fully billed; no further occurrences are generated.",
                    recurring.getRecurringConfigurationId());
            return;
        }

        List<BillingSchedule> newSchedules = calculateAndCreateSchedules(
                configuration,
                recurring,
                frequency,
                effectiveFrom,
                generationStartDate,
                effectiveTo,
                // Only what the retained billed periods have not already billed.
                remainingValue,
                BillingScheduleType.PRIMARY,
                // See generateRecurringFixedPriceOccurrences.
                processedSchedules.size() + 1
        );

        try {
            persistOccurrencesIdempotently("generateRecurringOccurrences", newSchedules);

            log.info(
                    "Generated {} occurrences for Recurring configuration {} from {} to {}",
                    newSchedules.size(),
                    recurring.getRecurringConfigurationId(),
                    generationStartDate,
                    effectiveTo
            );

        } catch (DataIntegrityViolationException e) {

            log.error(
                    "Data integrity violation while saving billing schedules for Recurring configuration {}. " +
                    "Generation range: {} to {}. Occurrences to save: {}. Root cause: {}. This may indicate duplicate occurrences.",
                    recurring.getRecurringConfigurationId(),
                    generationStartDate,
                    effectiveTo,
                    newSchedules.size(),
                    e.getMostSpecificCause().getMessage(),
                    e
            );

            throw e;
        } catch (Exception e) {
            log.error(
                    "Failed to save billing schedules for Recurring configuration {}. " +
                    "Generation range: {} to {}. Occurrences to save: {}. Root cause: {}",
                    recurring.getRecurringConfigurationId(),
                    generationStartDate,
                    effectiveTo,
                    newSchedules.size(),
                    e.getMessage(),
                    e
            );
            throw e;
        }
    }

    /**
     * The part of {@code contractValue} that regeneration may still allocate:
     * the contract value less what the retained billed (tax-calculated or
     * invoiced) occurrences already bill. Regenerating from the full value
     * after some periods were billed would bill the contract more than once.
     *
     * @throws GlobalExceptionHandler.ValidationException when the billed
     *         occurrences already exceed the contract value
     */
    private static BigDecimal unbilledRemainder(BigDecimal contractValue, List<BillingSchedule> billedSchedules,
            String contractType, BillingConfiguration configuration) {
        if (contractValue == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The " + contractType + " contract value of Billing Configuration "
                            + configuration.getBillingConfigurationId() + " is missing.");
        }
        BigDecimal remaining = contractValue.subtract(allocatedAmount(billedSchedules));
        if (remaining.signum() < 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The billed occurrences of Billing Configuration " + configuration.getBillingConfigurationId()
                            + " already total more than the " + contractType + " contract value " + contractValue
                            + "; the schedule cannot be regenerated. Use the Finance correction process.");
        }
        return remaining;
    }

    /**
     * Writes generated occurrences so that generating the same period twice
     * never creates a second occurrence. {@code uk_billing_schedule_period}
     * identifies one occurrence per (configuration, period start, period end)
     * and also covers inactive rows, so each generated period is first looked
     * up by that key:
     * <ul>
     *   <li>none - inserted;</li>
     *   <li>active - kept exactly as it is (it may already be due, taxed or
     *       invoiced), the generated copy is dropped;</li>
     *   <li>inactive and not invoiced (deactivated configuration, replaced
     *       schedule) - reactivated with the generated values instead of
     *       inserting a row the unique key would reject, the same way
     *       {@link #generateOccurrencesForMilestonePlan} already does;</li>
     *   <li>inactive and invoiced - left untouched.</li>
     * </ul>
     * Flushed so a key conflict with a concurrent writer is raised here and
     * attributed to occurrence generation, not to the caller's commit.
     *
     * @return the number of occurrences inserted or reactivated
     */
    private int persistOccurrencesIdempotently(String source, List<BillingSchedule> generated) {
        List<BillingSchedule> toSave = new ArrayList<>();

        for (BillingSchedule schedule : generated) {
            BillingSchedule existing = billingScheduleRepository
                    .findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                            schedule.getBillingConfiguration(),
                            schedule.getPeriodStartDate(),
                            schedule.getPeriodEndDate())
                    .orElse(null);

            if (existing == null) {
                logScheduleInsert(source, schedule);
                toSave.add(schedule);
            } else if (Boolean.TRUE.equals(existing.getIsActive())) {
                log.info("[BillingScheduleExists] source=BillingOccurrenceServiceImpl.{} occurrence {} already covers "
                                + "period {} to {} (status {}); not generated again.",
                        source, existing.getBillingScheduleId(), existing.getPeriodStartDate(),
                        existing.getPeriodEndDate(), existing.getPeriodStatus());
            } else if (Boolean.TRUE.equals(existing.getIsInvoiced())) {
                log.warn("[BillingScheduleInvoicedInactive] source=BillingOccurrenceServiceImpl.{} inactive invoiced "
                                + "occurrence {} covers period {} to {}; left untouched.",
                        source, existing.getBillingScheduleId(), existing.getPeriodStartDate(),
                        existing.getPeriodEndDate());
            } else {
                existing.setIsActive(true);
                existing.setRecurringConfiguration(schedule.getRecurringConfiguration());
                existing.setPeriodNumber(schedule.getPeriodNumber());
                existing.setBillingDate(schedule.getBillingDate());
                existing.setBillingAmount(schedule.getBillingAmount());
                existing.setScheduleType(schedule.getScheduleType());
                existing.setIsPartialPeriod(schedule.getIsPartialPeriod());
                existing.setPeriodStatus(BillingPeriodStatus.SCHEDULED);
                existing.setTaxStatus(BillingPeriodStatus.PENDING);
                existing.setIsInvoiced(false);
                existing.setInvoiceDate(null);
                log.info("[BillingScheduleReactivated] source=BillingOccurrenceServiceImpl.{} occurrence {} for period "
                                + "{} to {} reactivated.",
                        source, existing.getBillingScheduleId(), existing.getPeriodStartDate(),
                        existing.getPeriodEndDate());
                toSave.add(existing);
            }
        }

        if (!toSave.isEmpty()) {
            billingScheduleRepository.saveAll(toSave);
            billingScheduleRepository.flush();
        }
        return toSave.size();
    }

    /**
     * The billing periods of a Time &amp; Material configuration, derived from
     * its own Billing Frequency and billing range by the same period math
     * that generates every other billing type's occurrences
     * ({@link #calculatePeriodEndDate}) - so a T&amp;M period is never assumed
     * to be a calendar month. Weekly, monthly from any start day, quarterly
     * etc. all follow from the configured frequency and Effective From.
     * <p>
     * Read-only: T&amp;M has no persisted occurrences (its amount is only known
     * once timesheets are acquired), so these periods are what an acquisition
     * for the configuration is made against. Each period's billing date is its
     * end date, as for every generated occurrence; a period is due on its
     * billing date or on any later processing date.
     * <p>
     * The billing range ends at the earlier of Effective To and the project end
     * date - the dates the configuration expires on - so the final, possibly
     * partial, period is still returned after the configuration has expired.
     * An open-ended configuration yields periods up to the one containing
     * {@code asOf}.
     */
    public List<BillingPeriodDto> resolveTimeAndMaterialBillingPeriods(UUID billingConfigurationId, LocalDate asOf) {
        BillingConfiguration configuration = billingConfigurationRepository
                .findById(billingConfigurationId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing Configuration not found"));

        validateConfigurationApproved(configuration);

        if (!isTimeAndMaterial(configuration.getBillingType())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing periods can only be resolved this way for Time & Material billing. "
                            + "Other billing types use their generated Billing Occurrences.");
        }

        LocalDate rangeStart = configuration.getEffectiveFrom();
        if (rangeStart == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From is required to determine Time & Material billing periods.");
        }

        LocalDate rangeEnd = resolveBillingRangeEnd(configuration);

        BillingFrequencyMaster frequency = configuration.getBillingFrequency();
        if (frequency == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency is required to determine Time & Material billing periods.");
        }

        List<BillingPeriodDto> periods = new ArrayList<>();

        if (isOneTimeFrequency(frequency)) {
            if (rangeEnd == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "A One-Time Time & Material configuration needs an Effective To or project end date.");
            }
            periods.add(billingPeriod(1, rangeStart, rangeEnd, false));
            return periods;
        }

        if (frequency.getDurationUnit() == null || frequency.getDurationValue() == null
                || frequency.getDurationValue() <= 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency " + frequency.getBillingFrequencyName()
                            + " has no valid duration to determine billing periods.");
        }

        LocalDate lastStart = rangeEnd != null ? rangeEnd : asOf;
        LocalDate currentStart = rangeStart;
        int periodNumber = 1;

        while (!currentStart.isAfter(lastStart)) {
            LocalDate fullPeriodEnd = calculatePeriodEndDate(rangeStart, currentStart, frequency);
            LocalDate currentEnd = rangeEnd != null && fullPeriodEnd.isAfter(rangeEnd) ? rangeEnd : fullPeriodEnd;

            periods.add(billingPeriod(periodNumber, currentStart, currentEnd, !currentEnd.isEqual(fullPeriodEnd)));

            currentStart = currentEnd.plusDays(1);
            periodNumber++;
        }

        return periods;
    }

    private BillingPeriodDto billingPeriod(int periodNumber, LocalDate start, LocalDate end, boolean partial) {
        return BillingPeriodDto.builder()
                .periodNumber(periodNumber)
                .periodStartDate(start)
                .periodEndDate(end)
                .billingDate(end)
                .isPartialPeriod(partial)
                .build();
    }

    /**
     * Earlier of Effective To and the project end date - the same two dates
     * BillingConfigurationStatusScheduler expires the configuration on.
     * {@code null} when neither is set (open-ended).
     */
    private LocalDate resolveBillingRangeEnd(BillingConfiguration configuration) {
        LocalDate effectiveTo = configuration.getEffectiveTo();
        LocalDate projectEnd = configuration.getProject() != null ? configuration.getProject().getEndDate() : null;

        if (effectiveTo == null) {
            return projectEnd;
        }
        if (projectEnd == null) {
            return effectiveTo;
        }
        return effectiveTo.isBefore(projectEnd) ? effectiveTo : projectEnd;
    }

    /**
     * Time &amp; Material billing type names in use: "Timesheet Based" (the
     * master name the rate card validation requires) and the
     * "Time &amp; Material" spellings InvoiceServiceImpl recognises.
     */
    private boolean isTimeAndMaterial(BillingTypeMaster billingType) {
        return TmRateCardRules.isTimeAndMaterial(billingType);
    }

    /**
     * Lower-case Time &amp; Material billing type names in use, kept here only as the name the
     * repository queries and their tests already pass; {@link TmRateCardRules} owns the list.
     */
    public static final Set<String> TIME_AND_MATERIAL_BILLING_TYPE_NAMES =
            TmRateCardRules.TIME_AND_MATERIAL_BILLING_TYPE_NAMES;

    private boolean isOneTimeFrequency(BillingFrequencyMaster frequency) {
        return frequency.getBillingFrequencyName() != null
                && frequency.getBillingFrequencyName().trim().equalsIgnoreCase("One-Time");
    }

    private List<BillingSchedule> calculateAndCreateSchedules(
            BillingConfiguration configuration,
            BillingRecurringConfiguration recurring,
            BillingFrequencyMaster frequency,
            LocalDate anchor,
            LocalDate startDate,
            LocalDate endDate,
            BigDecimal totalContractValue,
            BillingScheduleType scheduleType,
            int startPeriodNumber) {

        List<BillingSchedule> schedules = new ArrayList<>();
        LocalDate currentStart = startDate;
        int periodNumber = startPeriodNumber;

        // Determine if this is Fixed Price (no recurring config) or Recurring billing
        boolean isFixedPrice = (recurring == null);

        while (!currentStart.isAfter(endDate)) {
            LocalDate fullPeriodEnd = calculatePeriodEndDate(anchor, currentStart, frequency);
            LocalDate currentEnd = fullPeriodEnd.isAfter(endDate) ? endDate : fullPeriodEnd;

            boolean isPartial = !fullPeriodEnd.isEqual(currentEnd);
            boolean isLastPeriod = currentEnd.isEqual(endDate);

            BigDecimal periodAmount;
            if (isFixedPrice) {
                // For Fixed Price: equal distribution across all occurrences
                // We'll calculate the total number of periods first, then distribute equally
                // This is handled by counting periods before the loop
                periodAmount = calculateFixedPricePeriodAmount(
                        totalContractValue, 
                        anchor,
                        startDate, 
                        endDate, 
                        frequency, 
                        currentStart, 
                        isLastPeriod);
            } else {
                // For Recurring: day-based proration (total budget distribution)
                long totalDays = ChronoUnit.DAYS.between(startDate, endDate) + 1;
                long periodDays = ChronoUnit.DAYS.between(currentStart, currentEnd) + 1;

                if (isLastPeriod) {
                    BigDecimal allocatedAmount = schedules.stream()
                            .map(BillingSchedule::getBillingAmount)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
                    periodAmount = totalContractValue.subtract(allocatedAmount).setScale(2, RoundingMode.HALF_EVEN);
                } else {
                    periodAmount = totalContractValue
                            .multiply(BigDecimal.valueOf(periodDays))
                            .divide(BigDecimal.valueOf(totalDays), 2, RoundingMode.HALF_EVEN);
                }
            }

            BillingSchedule schedule = BillingSchedule.builder()
                    .billingConfiguration(configuration)
                    .recurringConfiguration(recurring)
                    .periodNumber(periodNumber)
                    .periodStartDate(currentStart)
                    .periodEndDate(currentEnd)
                    .billingDate(currentEnd)
                    .billingAmount(periodAmount)
                    .scheduleType(scheduleType)
                    .isPartialPeriod(isPartial)
                    .periodStatus(BillingPeriodStatus.SCHEDULED)
                    .taxStatus(BillingPeriodStatus.PENDING)
                    .isInvoiced(false)
                    .isActive(true)
                    .build();

            schedules.add(schedule);

            currentStart = currentEnd.plusDays(1);
            periodNumber++;
        }

        return schedules;
    }

    /**
     * Calculates the period amount for Fixed Price billing using equal distribution.
     * The final period absorbs any rounding remainder to ensure total equals contract value.
     * 
     * @param totalContractValue Total contract value
     * @param startDate Overall start date
     * @param endDate Overall end date
     * @param frequency Billing frequency
     * @param currentPeriodStart Start date of current period
     * @param isLastPeriod Whether this is the last period
     * @return Amount for this period
     */
    private BigDecimal calculateFixedPricePeriodAmount(
            BigDecimal totalContractValue,
            LocalDate anchor,
            LocalDate startDate,
            LocalDate endDate,
            BillingFrequencyMaster frequency,
            LocalDate currentPeriodStart,
            boolean isLastPeriod) {
        
        // Count total number of periods
        int totalPeriods = countPeriods(anchor, startDate, endDate, frequency);
        
        if (totalPeriods <= 0) {
            return totalContractValue;
        }

        // Calculate equal distribution
        BigDecimal baseAmount = totalContractValue
                .divide(BigDecimal.valueOf(totalPeriods), 2, RoundingMode.HALF_EVEN);
        
        if (isLastPeriod) {
            // Last period gets the remainder to ensure total matches exactly
            BigDecimal allocatedAmount = baseAmount.multiply(BigDecimal.valueOf(totalPeriods - 1));
            return totalContractValue.subtract(allocatedAmount).setScale(2, RoundingMode.HALF_EVEN);
        }
        
        return baseAmount;
    }

    /**
     * Counts the number of billing periods for a given date range and frequency.
     * 
     * @param startDate Start date
     * @param endDate End date
     * @param frequency Billing frequency
     * @return Number of periods
     */
    private int countPeriods(LocalDate anchor, LocalDate startDate, LocalDate endDate,
            BillingFrequencyMaster frequency) {
        int count = 0;
        LocalDate currentStart = startDate;
        
        while (!currentStart.isAfter(endDate)) {
            LocalDate currentEnd = calculatePeriodEndDate(anchor, currentStart, frequency);
            if (currentEnd.isAfter(endDate)) {
                currentEnd = endDate;
            }
            count++;
            currentStart = currentEnd.plusDays(1);
        }
        
        return count;
    }

    /**
     * Infers the frequency ID from the period duration in months.
     * This is used to detect frequency changes by comparing existing schedule periods.
     * 
     * @param monthsBetween Number of months between period start and end
     * @param configuration Billing configuration (for accessing frequency repository)
     * @return The frequency ID that matches the duration, or null if not found
     */
    private UUID inferFrequencyIdFromDuration(long monthsBetween, BillingConfiguration configuration) {
        // Get all active frequencies
        List<BillingFrequencyMaster> frequencies = billingFrequencyRepository.findByIsActiveTrueOrderByBillingFrequencyNameAsc();
        
        for (BillingFrequencyMaster frequency : frequencies) {
            if (frequency.getDurationUnit() == RenewalDurationUnit.MONTHS) {
                // Check if the duration matches
                if (frequency.getDurationValue() != null && frequency.getDurationValue() == monthsBetween) {
                    return frequency.getBillingFrequencyId();
                }
            }
        }
        
        return null;
    }

    /**
     * Last day of the period that starts on {@code startDate}. A period keeps
     * its configured cycle (15 Oct - 14 Nov), except that a period starting on
     * the last day of a month ends on the last day of the month the cycle
     * reaches (31 Jan - 28/29 Feb, 31 Mar - 30 Apr). Without that rule
     * {@code plusMonths} clamps 31 Jan to 28 Feb, the period ends 27 Feb, and
     * every later period drifts to the 27th/28th.
     */
    LocalDate calculatePeriodEndDate(LocalDate startDate, BillingFrequencyMaster frequency) {
        RenewalDurationUnit unit = frequency.getDurationUnit();
        Integer durationValue = frequency.getDurationValue();
        boolean startsOnMonthEnd = startDate.getDayOfMonth() == startDate.lengthOfMonth();

        return switch (unit) {
            case DAYS -> startDate.plusDays(durationValue - 1);
            case MONTHS -> startsOnMonthEnd
                    ? lastDayOfMonth(startDate.plusMonths(durationValue))
                    : startDate.plusMonths(durationValue).minusDays(1);
            case YEARS -> startsOnMonthEnd
                    ? lastDayOfMonth(startDate.plusYears(durationValue))
                    : startDate.plusYears(durationValue).minusDays(1);
        };
    }

    /**
     * Last day of the period starting on {@code periodStart} in a schedule
     * whose first period started on {@code anchor} (its Effective From).
     * Periods are inclusive and contiguous: each ends the day before the next
     * starts, and the billing date is the period end.
     * <ul>
     *   <li>End-of-month anchor (the last day of its month): periods end on
     *       month ends - 31 Jan - 28/29 Feb, then calendar months
     *       ({@link #calculatePeriodEndDate(LocalDate, BillingFrequencyMaster)}).</li>
     *   <li>Fixed day-of-month anchor: every period starts on the anchor day,
     *       clamped to the last day of a shorter month and restored afterwards
     *       (30 Jan, 28/29 Feb, 30 Mar). The next start is always derived from
     *       the original anchor, never from a clamped date, so the day cannot
     *       drift.</li>
     *   <li>Day-based frequencies are fixed-length.</li>
     * </ul>
     * A {@code periodStart} that is not on the anchor's cycle (a regenerated
     * schedule) runs to the next anchor date.
     */
    LocalDate calculatePeriodEndDate(LocalDate anchor, LocalDate periodStart, BillingFrequencyMaster frequency) {
        RenewalDurationUnit unit = frequency.getDurationUnit();
        Integer durationValue = frequency.getDurationValue();
        if (anchor == null || unit == RenewalDurationUnit.DAYS || durationValue == null || durationValue <= 0
                || anchor.getDayOfMonth() == anchor.lengthOfMonth()) {
            return calculatePeriodEndDate(periodStart, frequency);
        }
        LocalDate nextStart = anchor;
        for (long cycle = 1; !nextStart.isAfter(periodStart); cycle++) {
            nextStart = unit == RenewalDurationUnit.MONTHS
                    ? anchor.plusMonths(cycle * durationValue)
                    : anchor.plusYears(cycle * durationValue);
        }
        return nextStart.minusDays(1);
    }

    private static LocalDate lastDayOfMonth(LocalDate date) {
        return date.withDayOfMonth(date.lengthOfMonth());
    }

    /**
     * True when re-anchoring a schedule from {@code currentAnchor} to {@code newAnchor} leaves every existing
     * period boundary where it is - that is, when {@code currentAnchor} is still the start of a period in the
     * schedule the new anchor produces.
     *
     * <p>Effective From is the anchor of the whole T&amp;M billing calendar
     * ({@link #resolveTimeAndMaterialBillingPeriods}), so moving it normally shifts every period: a weekly
     * configuration anchored on 3 Dec bills 3-9 Dec, and the same one anchored on 1 Dec bills 1-7 Dec. Once a
     * period has been acquired, that shift produces overlapping periods and a second invoice for days already
     * billed. Moving the anchor back by a whole number of periods (3 Dec to 26 Nov, weekly) does not: it only
     * adds earlier periods ahead of the ones that exist.</p>
     *
     * <p>Decided by walking the schedule rather than by date arithmetic, so the month-end and fixed-day rules
     * of {@link #calculatePeriodEndDate(LocalDate, LocalDate, BillingFrequencyMaster)} apply here unchanged
     * instead of being restated - and cannot drift from them.</p>
     *
     * @return false for a null anchor or frequency, or an anchor moved later: neither can be shown to be safe
     */
    public boolean preservesPeriodBoundaries(LocalDate currentAnchor,
                                             LocalDate newAnchor,
                                             BillingFrequencyMaster frequency) {

        if (currentAnchor == null || newAnchor == null) {
            return false;
        }
        if (currentAnchor.isEqual(newAnchor)) {
            return true;
        }
        if (newAnchor.isAfter(currentAnchor)) {
            // The schedule would start later than a period that already exists: never safe.
            return false;
        }
        if (frequency == null || isOneTimeFrequency(frequency)
                || frequency.getDurationUnit() == null
                || frequency.getDurationValue() == null || frequency.getDurationValue() <= 0) {
            return false;
        }

        LocalDate periodStart = newAnchor;
        while (periodStart.isBefore(currentAnchor)) {
            LocalDate periodEnd = calculatePeriodEndDate(newAnchor, periodStart, frequency);
            if (!periodEnd.isAfter(periodStart.minusDays(1))) {
                // A frequency that does not advance would loop forever; treat it as not provably safe.
                return false;
            }
            periodStart = periodEnd.plusDays(1);
        }
        return periodStart.isEqual(currentAnchor);
    }

    /**
     * Checks if a billing frequency is eligible for the given date range.
     * A frequency is eligible if at least one complete billing cycle fits within the range.
     * 
     * @param frequency The billing frequency to check
     * @param effectiveFrom The start date of the billing period
     * @param effectiveTo The end date of the billing period
     * @return true if the frequency is eligible, false otherwise
     */
    private boolean isFrequencyEligible(BillingFrequencyMaster frequency, LocalDate effectiveFrom, LocalDate effectiveTo) {
        if (frequency == null || effectiveFrom == null || effectiveTo == null) {
            return false;
        }

        String frequencyName = frequency.getBillingFrequencyName() != null 
                ? frequency.getBillingFrequencyName().trim().toLowerCase() 
                : "";

        // One-Time is always eligible as long as dates are valid
        if (frequencyName.equals("one-time")) {
            return true;
        }

        RenewalDurationUnit unit = frequency.getDurationUnit();
        Integer durationValue = frequency.getDurationValue();

        if (unit == null || durationValue == null || durationValue <= 0) {
            return false;
        }

        // The end of the first complete cycle - the same period math as generation.
        LocalDate cycleEnd = calculatePeriodEndDate(effectiveFrom, frequency);

        // At least one complete cycle exists if cycleEnd <= effectiveTo
        return !cycleEnd.isAfter(effectiveTo);
    }

    private void reconcileFixedPriceOccurrences(BillingConfiguration configuration) {
        BillingFixedPriceConfiguration fixedPrice = billingFixedPriceRepository
                .findByBillingConfigurationAndIsActiveTrue(configuration)
                .orElse(null);

        if (fixedPrice == null) {
            return;
        }

        List<BillingSchedule> existingSchedules = billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration);

        if (!existingSchedules.isEmpty() && matchesPlannedSchedule(existingSchedules,
                plannedFixedPriceSchedule(configuration, fixedPrice, fixedPrice.getContractValue()))) {
            log.info("Fixed Price configuration {} unchanged; its occurrences are left as they are.",
                    configuration.getBillingConfigurationId());
            return;
        }

        ConfigurationChangeDetector changeDetector = detectFixedPriceChanges(configuration, fixedPrice, existingSchedules);

        // As for a Recurring term: one path for a window edit, whichever end
        // moved and in whichever direction.
        if (changeDetector.hasEffectiveFromChanged() || changeDetector.hasEffectiveToChanged()) {
            handleWindowChangeForFixedPrice(configuration, fixedPrice, existingSchedules, changeDetector);
        } else if (changeDetector.hasFrequencyChanged()) {
            replanFixedPriceOccurrences(configuration, existingSchedules, "frequency change");
        } else if (changeDetector.hasAmountChanged()) {
            handleAmountChangeForFixedPrice(configuration, fixedPrice, existingSchedules, changeDetector);
        } else {
            replanFixedPriceOccurrences(configuration, existingSchedules, "configuration update");
        }
    }

    private void reconcileRecurringOccurrences(BillingConfiguration configuration) {
        activateApprovedRenewals(configuration);
        for (BillingRecurringConfiguration recurring : activeRecurringTerms(configuration)) {
            reconcileRecurringTerm(configuration, recurring);
        }
    }

    private void reconcileRecurringTerm(BillingConfiguration configuration, BillingRecurringConfiguration recurring) {

        List<BillingSchedule> existingSchedules = billingScheduleRepository
                .findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(recurring);

        if (!existingSchedules.isEmpty() && matchesPlannedSchedule(existingSchedules,
                plannedRecurringSchedule(configuration, recurring, recurring.getContractValue()))) {
            log.info("Recurring configuration {} unchanged; its occurrences are left as they are.",
                    recurring.getRecurringConfigurationId());
            return;
        }

        ConfigurationChangeDetector changeDetector = detectRecurringChanges(configuration, recurring, existingSchedules);

        // A term window edit is handled by one path whichever end moved and in
        // whichever direction: a billing executive who pulls the start back to
        // the real contract start, or pushes the end out, must get the periods
        // of the whole new window, not only the part that happens to follow the
        // occurrences already on file.
        if (changeDetector.hasEffectiveFromChanged() || changeDetector.hasEffectiveToChanged()) {
            handleTermWindowChangeForRecurring(configuration, recurring, existingSchedules, changeDetector);
        } else if (changeDetector.hasFrequencyChanged()) {
            replanRecurringTerm(configuration, recurring, existingSchedules, "frequency change");
        } else if (changeDetector.hasAmountChanged()) {
            handleAmountChangeForRecurring(configuration, recurring, existingSchedules, changeDetector);
        } else {
            replanRecurringTerm(configuration, recurring, existingSchedules, "configuration update");
        }
    }

    /**
     * Moves this configuration's already-due occurrences (SCHEDULED, billing
     * date today or earlier) to TAX_PENDING - the same transition the daily
     * job applies - inside the caller's transaction, so approval and its
     * occurrences commit or roll back together. Future occurrences stay
     * SCHEDULED for the job to pick up.
     *
     * <p>A Milestone Plan occurrence is additionally held back when the milestone it bills is not COMPLETED in PMS, or
     * is completed but its planned due date is still in the future (the same rule the scheduled transition applies, via
     * the shared {@code BillingOccurrenceTransactionServiceImpl.taxReadinessHoldReason}). Approving a plan therefore
     * never hands unfinished or not-yet-due work to tax calculation; the held occurrence is picked up by the scheduler
     * once PMS completes the milestone or its planned due date arrives.</p>
     */
    public void promoteDueOccurrencesToTaxPending(UUID billingConfigurationId) {
        BillingConfiguration configuration = billingConfigurationRepository
                .findById(billingConfigurationId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing Configuration not found"));

        LocalDate today = LocalDate.now();

        // Same rule as the scheduler's transition (one shared helper): a Milestone Plan configuration that is EXPIRED, INACTIVE
        // (e.g. approved before its effective-from date) or not yet effective promotes nothing; its due occurrences stay
        // SCHEDULED and progress, overdue ones included, once the configuration starts.
        String notBillable = BillingOccurrenceTransactionServiceImpl.milestoneNotYetBillableReason(configuration, today);
        if (notBillable != null) {
            log.warn("Configuration {}: due milestone occurrences are not moved to TAX_PENDING because {}",
                    configuration.getBillingConfigurationId(), notBillable);
            return;
        }

        for (BillingSchedule schedule : billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration)) {
            if (schedule.getPeriodStatus() == BillingPeriodStatus.SCHEDULED
                    && schedule.getTaxStatus() == BillingPeriodStatus.PENDING
                    && schedule.getBillingDate() != null
                    && !schedule.getBillingDate().isAfter(today)) {
                String notReadyForTax = milestoneTaxReadinessHoldReason(configuration, schedule, today);
                if (notReadyForTax != null) {
                    log.info("Configuration {}: occurrence {} stays SCHEDULED because {}",
                            configuration.getBillingConfigurationId(), schedule.getBillingScheduleId(), notReadyForTax);
                    continue;
                }
                schedule.setPeriodStatus(BillingPeriodStatus.TAX_PENDING);
                schedule.setTaxStatus(BillingPeriodStatus.TAX_PENDING);
                billingScheduleRepository.save(schedule);
            }
        }
    }

    /**
     * Where the milestone(s) this occurrence bills stand for tax hand-off, or null when the occurrence is not a
     * Milestone Plan one (nothing else is gated on a milestone, so nothing else has this status).
     *
     * <p>Derived on read, never stored, so it moves with the calendar on its own: a milestone completed ahead of time
     * reads UPCOMING until its planned due date and READY_FOR_TAX from that date on, with no job having to rewrite it.
     * That is the same value the scheduled transition gates on, so what a screen shows and what the server does can
     * never disagree. The worst status of the occurrence's milestones wins - NOT_COMPLETED over UPCOMING over
     * READY_FOR_TAX - because one unfinished milestone holds the whole occurrence.</p>
     */
    @Transactional(readOnly = true)
    public MilestoneTaxReadiness milestoneTaxReadiness(BillingSchedule schedule) {
        BillingConfiguration configuration = schedule.getBillingConfiguration();
        if (!BillingOccurrenceTransactionServiceImpl.isMilestonePlan(configuration)
                || schedule.getPeriodStartDate() == null
                || !schedule.getPeriodStartDate().equals(schedule.getPeriodEndDate())) {
            return null;
        }
        LocalDate today = LocalDate.now();
        MilestoneTaxReadiness worst = null;
        for (BillingPaymentEntry entry : billingPaymentEntryRepository
                .findActiveMilestoneEntries(configuration, schedule.getPeriodStartDate())) {
            ProjectMilestoneReference milestone = projectMilestoneReferenceRepository
                    .findById(entry.getPmsMilestoneId()).orElse(null);
            if (milestone == null) {
                continue;
            }
            MilestoneTaxReadiness readiness =
                    BillingOccurrenceTransactionServiceImpl.taxReadiness(milestone, today);
            if (worst == null || readiness.ordinal() > worst.ordinal()) {
                worst = readiness;
            }
        }
        return worst;
    }

    /**
     * Why the milestone(s) this occurrence bills may not go to tax calculation yet, or null. Null for every billing type
     * other than a Milestone Plan, and for an occurrence that spans more than one day (a milestone occurrence is a single
     * day: the entry's billing date), so no other billing behaviour changes. The verdict itself comes from the shared
     * helper the scheduled transition uses, so approval and the scheduler can never disagree. A milestone that is not
     * synchronised or has been deleted in PMS is left to the existing checks on the scheduled path; it is not promoted
     * here either, because an unsynchronised milestone cannot be shown to be ready.
     */
    private String milestoneTaxReadinessHoldReason(
            BillingConfiguration configuration, BillingSchedule schedule, LocalDate today) {
        if (!BillingOccurrenceTransactionServiceImpl.isMilestonePlan(configuration)
                || schedule.getPeriodStartDate() == null
                || !schedule.getPeriodStartDate().equals(schedule.getPeriodEndDate())) {
            return null;
        }
        for (BillingPaymentEntry entry : billingPaymentEntryRepository
                .findActiveMilestoneEntries(configuration, schedule.getPeriodStartDate())) {
            ProjectMilestoneReference milestone = projectMilestoneReferenceRepository
                    .findById(entry.getPmsMilestoneId()).orElse(null);
            if (milestone == null) {
                return "PMS milestone " + entry.getPmsMilestoneId() + " is not synchronised";
            }
            if (Boolean.TRUE.equals(milestone.getSourceDeleted())) {
                return "PMS milestone " + entry.getPmsMilestoneId() + " has been deleted in PMS";
            }
            String reason = BillingOccurrenceTransactionServiceImpl.taxReadinessHoldReason(milestone, today);
            if (reason != null) {
                return "PMS milestone " + entry.getPmsMilestoneId() + " " + reason;
            }
        }
        return null;
    }

    /**
     * Checks that a Fixed Price occurrence can be billed as generated: its
     * configuration still has an active Fixed Price configuration and a
     * currency, its own amount is positive, and the configuration's active
     * occurrences together do not exceed the contract value - so a schedule
     * left over-allocated (e.g. regenerated from the full contract value after
     * some periods were already billed) is reported, never invoiced. Reads
     * only; the amount billed stays the occurrence's own {@code billingAmount}.
     *
     * @throws GlobalExceptionHandler.ValidationException naming what is wrong
     */
    @Transactional(readOnly = true)
    public void requireFixedPriceOccurrenceBillable(UUID billingScheduleId) {
        BillingSchedule occurrence = loadOccurrenceForBilling(billingScheduleId);
        BillingConfiguration configuration = occurrence.getBillingConfiguration();

        BillingFixedPriceConfiguration fixedPrice = billingFixedPriceRepository
                .findByBillingConfigurationAndIsActiveTrue(configuration)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException(
                        "No active Fixed Price configuration exists for Billing Configuration "
                                + configuration.getBillingConfigurationId() + "."));

        BigDecimal contractValue = fixedPrice.getContractValue();
        if (contractValue == null || contractValue.signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The Fixed Price contract value of Billing Configuration "
                            + configuration.getBillingConfigurationId() + " is missing or not positive.");
        }
        requirePositiveAmountAndCurrency(occurrence, configuration);
        requireWithinContractValue(configuration, activeBillableOccurrences(configuration), contractValue,
                "Fixed Price contract value");
    }

    /**
     * Checks that a Milestone Plan occurrence - one milestone payment
     * (FULL_PAYMENT) or one installment (INSTALLMENTS) - can be billed as
     * generated. The occurrence must still be the one its payment entry
     * produced: an active entry with the same sequence, billing date and
     * amount, represented by no other active occurrence (reconciliation only
     * regenerates SCHEDULED occurrences, so one already further along can be
     * left stale, or duplicated by a re-dated entry). Also requires a
     * positive amount, a currency, and the plan's active occurrences not to
     * exceed its total contract value. Reads only; the amount billed stays the
     * occurrence's own {@code billingAmount}.
     *
     * @throws GlobalExceptionHandler.ValidationException naming what is wrong
     */
    @Transactional(readOnly = true)
    public void requireMilestonePlanOccurrenceBillable(UUID billingScheduleId) {
        BillingSchedule occurrence = loadOccurrenceForBilling(billingScheduleId);
        BillingConfiguration configuration = occurrence.getBillingConfiguration();

        BillingMilestonePlan plan = billingMilestonePlanRepository
                .findByBillingConfigurationAndIsActiveTrue(configuration)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException(
                        "No active Milestone Plan exists for Billing Configuration "
                                + configuration.getBillingConfigurationId() + "."));

        BigDecimal totalContractValue = plan.getTotalContractValue();
        if (totalContractValue == null || totalContractValue.signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The Milestone Plan total contract value of Billing Configuration "
                            + configuration.getBillingConfigurationId() + " is missing or not positive.");
        }
        requirePositiveAmountAndCurrency(occurrence, configuration);

        Integer sequence = occurrence.getPeriodNumber();
        String payment = "Payment " + sequence;
        BillingPaymentEntry entry = billingPaymentEntryRepository
                .findByMilestonePlanAndIsActiveTrueOrderBySequenceAsc(plan).stream()
                .filter(candidate -> sequence != null && sequence.equals(candidate.getSequence()))
                .findFirst()
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException(
                        payment + " no longer exists in the active Milestone Plan; its Billing Occurrence "
                                + "cannot be billed."));
        if (entry.getBillingDate() == null || !entry.getBillingDate().equals(occurrence.getBillingDate())) {
            throw new GlobalExceptionHandler.ValidationException(
                    payment + " is now dated " + entry.getBillingDate() + " but its Billing Occurrence is dated "
                            + occurrence.getBillingDate() + "; the occurrence must be reconciled before it is billed.");
        }
        if (entry.getAmount() == null || entry.getAmount().compareTo(occurrence.getBillingAmount()) != 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    payment + " is now " + entry.getAmount() + " but its Billing Occurrence is "
                            + occurrence.getBillingAmount() + "; the occurrence must be reconciled before it is billed.");
        }

        List<BillingSchedule> active = activeBillableOccurrences(configuration);
        long representations = active.stream()
                .filter(schedule -> sequence.equals(schedule.getPeriodNumber()))
                .count();
        if (representations > 1) {
            throw new GlobalExceptionHandler.ValidationException(
                    payment + " is represented by " + representations + " active Billing Occurrences; it cannot "
                            + "be billed until the duplicate is resolved.");
        }
        requireWithinContractValue(configuration, active, totalContractValue,
                "Milestone Plan total contract value");
    }

    /**
     * Checks that a Recurring / Subscription occurrence can be billed as
     * generated. Its amount is the period's prorated share of the recurring
     * configuration's contract value, stored on the occurrence; this only
     * confirms that the occurrence still belongs to an active recurring
     * configuration of its billing configuration, lies within that
     * configuration's term, overlaps no other active occurrence of the
     * billing configuration (so a period - e.g. at a renewal boundary - is
     * never billed twice), has a positive amount and a currency, and that the
     * recurring configuration's active occurrences do not exceed its contract
     * value (an update regenerates from the full value after the last
     * invoiced period). Each renewal is its own recurring configuration with
     * its own contract value and is checked on its own. Reads only.
     *
     * @throws GlobalExceptionHandler.ValidationException naming what is wrong
     */
    @Transactional(readOnly = true)
    public void requireRecurringOccurrenceBillable(UUID billingScheduleId) {
        BillingSchedule occurrence = loadOccurrenceForBilling(billingScheduleId);
        BillingConfiguration configuration = occurrence.getBillingConfiguration();
        String period = "Billing period " + occurrence.getPeriodStartDate() + " to " + occurrence.getPeriodEndDate();

        BillingRecurringConfiguration recurring = occurrence.getRecurringConfiguration();
        if (recurring == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    period + " has no Recurring configuration.");
        }
        if (recurring.getBillingConfiguration() == null
                || !configuration.getBillingConfigurationId().equals(
                        recurring.getBillingConfiguration().getBillingConfigurationId())) {
            throw new GlobalExceptionHandler.ValidationException(
                    period + " belongs to a Recurring configuration of another Billing Configuration.");
        }
        if (!Boolean.TRUE.equals(recurring.getIsActive())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The Recurring configuration of " + period.toLowerCase(java.util.Locale.ROOT)
                            + " is no longer active.");
        }

        BigDecimal contractValue = recurring.getContractValue();
        if (contractValue == null || contractValue.signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The Recurring contract value of Billing Configuration "
                            + configuration.getBillingConfigurationId() + " is missing or not positive.");
        }
        requirePositiveAmountAndCurrency(occurrence, configuration);

        LocalDate start = occurrence.getPeriodStartDate();
        LocalDate end = occurrence.getPeriodEndDate();
        if (start == null || end == null || start.isAfter(end)) {
            throw new GlobalExceptionHandler.ValidationException(period + " is not a valid billing period.");
        }
        LocalDate termStart = recurring.getRecurringStartDate() != null
                ? recurring.getRecurringStartDate() : configuration.getEffectiveFrom();
        LocalDate termEnd = recurring.getRecurringEndDate() != null
                ? recurring.getRecurringEndDate() : configuration.getEffectiveTo();
        if ((termStart != null && start.isBefore(termStart)) || (termEnd != null && end.isAfter(termEnd))) {
            throw new GlobalExceptionHandler.ValidationException(
                    period + " lies outside the recurring term " + termStart + " to " + termEnd + ".");
        }

        for (BillingSchedule other : activeBillableOccurrences(configuration)) {
            if (!other.getBillingScheduleId().equals(occurrence.getBillingScheduleId())
                    && other.getPeriodStartDate() != null && other.getPeriodEndDate() != null
                    && !other.getPeriodStartDate().isAfter(end) && !other.getPeriodEndDate().isBefore(start)) {
                throw new GlobalExceptionHandler.ValidationException(
                        period + " overlaps billing period " + other.getPeriodStartDate() + " to "
                                + other.getPeriodEndDate() + " (" + other.getPeriodStatus() + "); it cannot be "
                                + "billed until the overlap is resolved.");
            }
        }

        List<BillingSchedule> ofThisRecurring = billingScheduleRepository
                .findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(recurring).stream()
                .filter(schedule -> schedule.getPeriodStatus() != BillingPeriodStatus.CANCELLED)
                .toList();
        requireWithinContractValue(configuration, ofThisRecurring, contractValue, "Recurring contract value");
    }

    /**
     * The financial checks every path that bills an occurrence applies - the
     * manual tax and invoice endpoints as well as automatic billing: the
     * occurrence is active and its configuration APPROVED (an edited
     * configuration awaiting re-approval is not billed at its old values),
     * and the billing type's rule holds - Fixed Price contract cap, Milestone
     * / Installment payment entry, Recurring term, overlap and cap. The type
     * is classified exactly as automatic billing classifies it. Reads only.
     * Manual billing of an AUTOMATIC configuration stays allowed; the unique
     * keys on tax calculation and invoice prevent billing it twice.
     *
     * @throws GlobalExceptionHandler.ValidationException naming what is wrong
     */
    /**
     * G-32: Fixed Price terms that billing does not apply yet. Retention and
     * advance received are captured and validated on the configuration, but
     * no Finance rule says how they change an invoice (deduct, withhold,
     * release, offset), so occurrences bill the full amount. Automatic
     * billing must not issue such invoices on its own: it stops for a person
     * (BUSINESS_DECISIONS.md BD-01/BD-02). Manual billing is unchanged.
     *
     * @return the undecided terms in force (empty when none)
     */
    @Transactional(readOnly = true)
    public List<String> undecidedFixedPriceTerms(UUID billingConfigurationId) {
        BillingConfiguration configuration = billingConfigurationRepository.findById(billingConfigurationId)
                .orElse(null);
        if (configuration == null) {
            return List.of();
        }
        List<String> terms = new ArrayList<>();
        billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(configuration).ifPresent(fixedPrice -> {
            if (fixedPrice.getRetentionPercentage() != null && fixedPrice.getRetentionPercentage().signum() > 0) {
                terms.add("retention " + fixedPrice.getRetentionPercentage() + "%");
            }
            if (fixedPrice.getAdvanceReceived() != null && fixedPrice.getAdvanceReceived().signum() > 0) {
                terms.add("advance received");
            }
        });
        return terms;
    }

    @Transactional(readOnly = true)
    public void requireOccurrenceBillable(UUID billingScheduleId) {
        BillingSchedule occurrence = loadOccurrenceForBilling(billingScheduleId);
        BillingConfiguration configuration = occurrence.getBillingConfiguration();

        if (configuration.getApprovalStatus() != ApprovalStatus.APPROVED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Configuration " + configuration.getBillingConfigurationId()
                            + " must be APPROVED before its occurrences are billed. Current status: "
                            + configuration.getApprovalStatus() + ".");
        }
        if (!Boolean.TRUE.equals(occurrence.getIsActive())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Occurrence " + billingScheduleId + " is inactive and cannot be billed.");
        }
        /*
         * Hard stop after manual deactivation, for every billing type.
         *
         * Deactivation (BillingConfigurationServiceImpl.deactivateBillingConfiguration) switches off only the
         * SCHEDULED and TAX_PENDING occurrences; one already in TAX_CALCULATED keeps isActive = true, and the
         * configuration stays APPROVED, so without this check that occurrence could still be invoiced and sent to
         * the client after somebody stopped the billing setup. Milestone Plan already refused it
         * (milestoneNotYetBillableReason); the rule now applies to Fixed Price, T&M and Retainer as well.
         *
         * The manuallyDeactivated flag is tested rather than billingStatus == INACTIVE because INACTIVE also means
         * "approved but not started yet", and the stored status is only recalculated by a scheduler once a minute,
         * so it can lag the calendar. The flag is set only by deactivation and never goes stale.
         */
        if (Boolean.TRUE.equals(configuration.getManuallyDeactivated())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Configuration " + configuration.getBillingConfigurationId()
                            + " has been deactivated, so Billing Occurrence " + billingScheduleId
                            + " can no longer be billed.");
        }

        BillingType billingType = configuration.getBillingType() == null ? null
                : BillingConfigurationIntegrationImpl.toBillingTypeEnum(
                        configuration.getBillingType().getBillingTypeName());
        if (billingType == BillingType.FIXED_PRICE) {
            requireFixedPriceOccurrenceBillable(billingScheduleId);
        } else if (billingType == BillingType.MILESTONE) {
            requireMilestonePlanOccurrenceBillable(billingScheduleId);
        } else if (billingType == BillingType.RETAINER) {
            requireRecurringOccurrenceBillable(billingScheduleId);
        } else {
            requirePositiveAmountAndCurrency(occurrence, configuration);
        }
    }

    private BillingSchedule loadOccurrenceForBilling(UUID billingScheduleId) {
        BillingSchedule occurrence = billingScheduleRepository.findById(billingScheduleId)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException(
                        "Billing Occurrence " + billingScheduleId + " no longer exists."));
        if (occurrence.getBillingConfiguration() == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Occurrence " + billingScheduleId + " has no Billing Configuration.");
        }
        return occurrence;
    }

    private static void requirePositiveAmountAndCurrency(BillingSchedule occurrence,
            BillingConfiguration configuration) {
        if (occurrence.getBillingAmount() == null || occurrence.getBillingAmount().signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Occurrence " + occurrence.getPeriodNumber() + " has no positive billing amount.");
        }
        if (configuration.getCurrency() == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "No currency is configured for Billing Configuration "
                            + configuration.getBillingConfigurationId() + ".");
        }
    }

    private List<BillingSchedule> activeBillableOccurrences(BillingConfiguration configuration) {
        return billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration).stream()
                .filter(schedule -> schedule.getPeriodStatus() != BillingPeriodStatus.CANCELLED)
                .toList();
    }

    private static void requireWithinContractValue(BillingConfiguration configuration,
            List<BillingSchedule> activeOccurrences, BigDecimal contractValue, String contractValueName) {
        BigDecimal allocated = activeOccurrences.stream()
                .map(BillingSchedule::getBillingAmount)
                .filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (allocated.compareTo(contractValue) > 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The active Billing Occurrences of Billing Configuration "
                            + configuration.getBillingConfigurationId() + " total " + allocated
                            + ", more than the " + contractValueName + " " + contractValue
                            + "; the schedule must be corrected before it is billed.");
        }
    }

    public void transitionScheduledToTaxPending() {
        LocalDate today = LocalDate.now();

        // Only SCHEDULED occurrences can move to TAX_PENDING; selecting on the
        // period status as well keeps rows that can never transition from being
        // re-selected on every run.
        List<BillingSchedule> scheduledOccurrences = billingScheduleRepository
                .findByBillingDateLessThanEqualAndPeriodStatusAndTaxStatusAndIsActiveTrue(
                        today, BillingPeriodStatus.SCHEDULED, BillingPeriodStatus.PENDING);

        int successCount = 0;
        int failureCount = 0;

        for (BillingSchedule schedule : scheduledOccurrences) {
            try {
                billingOccurrenceTransactionService.transitionSingleOccurrenceToTaxPending(schedule);
                successCount++;
            } catch (Exception e) {
                failureCount++;
                UUID configId = schedule.getBillingConfiguration() != null 
                        ? schedule.getBillingConfiguration().getBillingConfigurationId() 
                        : (schedule.getRecurringConfiguration() != null 
                                ? schedule.getRecurringConfiguration().getRecurringConfigurationId() 
                                : null);
                log.error("Failed to transition occurrence {} (config: {}) to TAX_PENDING: {}", 
                        schedule.getBillingScheduleId(), configId, e.getMessage(), e);
                // Continue processing other occurrences - one failure should not prevent others
            }
        }

        if (scheduledOccurrences.isEmpty()) {
            // Not a failure: occurrences due on approval are already promoted then, and
            // tax itself is calculated by automatic billing (or manually), never here.
            log.debug("No SCHEDULED occurrence is due on or before {}; nothing to transition to TAX_PENDING", today);
        } else {
            log.info("Completed transition of SCHEDULED occurrences to TAX_PENDING (due on or before {}): "
                    + "{} found, {} succeeded, {} failed", today, scheduledOccurrences.size(), successCount, failureCount);
        }
    }

    private static class ConfigurationChangeDetector {
        private boolean effectiveFromChanged;
        private boolean effectiveToChanged;
        private boolean frequencyChanged;
        private boolean amountChanged;
        private LocalDate oldEffectiveFrom;
        private LocalDate newEffectiveFrom;
        private LocalDate oldEffectiveTo;
        private LocalDate newEffectiveTo;
        private UUID oldFrequencyId;
        private UUID newFrequencyId;
        private BigDecimal oldAmount;
        private BigDecimal newAmount;

        public boolean hasEffectiveFromChanged() { return effectiveFromChanged; }
        public boolean hasEffectiveToChanged() { return effectiveToChanged; }
        public boolean hasFrequencyChanged() { return frequencyChanged; }
        public boolean hasAmountChanged() { return amountChanged; }
        public LocalDate getOldEffectiveFrom() { return oldEffectiveFrom; }
        public LocalDate getNewEffectiveFrom() { return newEffectiveFrom; }
        public LocalDate getOldEffectiveTo() { return oldEffectiveTo; }
        public LocalDate getNewEffectiveTo() { return newEffectiveTo; }
        public UUID getOldFrequencyId() { return oldFrequencyId; }
        public UUID getNewFrequencyId() { return newFrequencyId; }
        public BigDecimal getOldAmount() { return oldAmount; }
        public BigDecimal getNewAmount() { return newAmount; }

        public void setEffectiveFromChanged(boolean changed) { this.effectiveFromChanged = changed; }
        public void setEffectiveToChanged(boolean changed) { this.effectiveToChanged = changed; }
        public void setFrequencyChanged(boolean changed) { this.frequencyChanged = changed; }
        public void setAmountChanged(boolean changed) { this.amountChanged = changed; }
        public void setOldEffectiveFrom(LocalDate date) { this.oldEffectiveFrom = date; }
        public void setNewEffectiveFrom(LocalDate date) { this.newEffectiveFrom = date; }
        public void setOldEffectiveTo(LocalDate date) { this.oldEffectiveTo = date; }
        public void setNewEffectiveTo(LocalDate date) { this.newEffectiveTo = date; }
        public void setOldFrequencyId(UUID id) { this.oldFrequencyId = id; }
        public void setNewFrequencyId(UUID id) { this.newFrequencyId = id; }
        public void setOldAmount(BigDecimal amount) { this.oldAmount = amount; }
        public void setNewAmount(BigDecimal amount) { this.newAmount = amount; }
    }

    private ConfigurationChangeDetector detectFixedPriceChanges(
            BillingConfiguration configuration,
            BillingFixedPriceConfiguration fixedPrice,
            List<BillingSchedule> existingSchedules) {
        
        ConfigurationChangeDetector detector = new ConfigurationChangeDetector();
        
        LocalDate currentEffectiveFrom = fixedPrice.getEffectiveFrom() != null
                ? fixedPrice.getEffectiveFrom()
                : configuration.getEffectiveFrom();
        
        LocalDate currentEffectiveTo = fixedPrice.getEffectiveTo() != null
                ? fixedPrice.getEffectiveTo()
                : configuration.getEffectiveTo();
        
        BillingFrequencyMaster currentFrequency = configuration.getBillingFrequency();
        BigDecimal currentAmount = fixedPrice.getContractValue();
        
        if (!existingSchedules.isEmpty()) {
            LocalDate oldEffectiveFrom = existingSchedules.stream()
                    .map(BillingSchedule::getPeriodStartDate)
                    .min(LocalDate::compareTo)
                    .orElse(null);
            
            LocalDate oldEffectiveTo = existingSchedules.stream()
                    .map(BillingSchedule::getPeriodEndDate)
                    .max(LocalDate::compareTo)
                    .orElse(null);
            
            detector.setOldEffectiveFrom(oldEffectiveFrom);
            detector.setNewEffectiveFrom(currentEffectiveFrom);
            detector.setEffectiveFromChanged(oldEffectiveFrom != null && !oldEffectiveFrom.equals(currentEffectiveFrom));
            
            detector.setOldEffectiveTo(oldEffectiveTo);
            detector.setNewEffectiveTo(currentEffectiveTo);
            detector.setEffectiveToChanged(oldEffectiveTo != null && !oldEffectiveTo.equals(currentEffectiveTo));
            
            // Detect frequency change by inferring old frequency from existing schedule periods
            // Compare the period duration of existing schedules with the current frequency
            if (currentFrequency != null && !existingSchedules.isEmpty()) {
                UUID newFrequencyId = currentFrequency.getBillingFrequencyId();
                detector.setNewFrequencyId(newFrequencyId);
                
                // Infer old frequency only from full (non-partial) periods
                // Filter out partial periods to avoid incorrect inference from final partial occurrences
                List<BillingSchedule> fullPeriodSchedules = existingSchedules.stream()
                        .filter(s -> s.getIsPartialPeriod() == null || !s.getIsPartialPeriod())
                        .toList();
                
                UUID oldFrequencyId = null;
                
                if (!fullPeriodSchedules.isEmpty()) {
                    // Prefer SCHEDULED full occurrences for most reliable inference
                    List<BillingSchedule> scheduledFullPeriods = fullPeriodSchedules.stream()
                            .filter(s -> s.getPeriodStatus() == BillingPeriodStatus.SCHEDULED)
                            .toList();
                    
                    BillingSchedule scheduleToUse = !scheduledFullPeriods.isEmpty() 
                            ? scheduledFullPeriods.get(0) 
                            : fullPeriodSchedules.get(0);
                    
                    LocalDate periodStart = scheduleToUse.getPeriodStartDate();
                    LocalDate periodEnd = scheduleToUse.getPeriodEndDate();
                    
                    // Calculate the duration in months using calendar-aware semantics. The
                    // period end is inclusive (1 Oct - 31 Oct is one month), hence + 1 day.
                    long monthsBetween = ChronoUnit.MONTHS.between(periodStart, periodEnd.plusDays(1));
                    
                    // Map duration to expected frequency using BillingFrequencyMaster properties
                    oldFrequencyId = inferFrequencyIdFromDuration(monthsBetween, configuration);
                    
                    // If multiple full periods exist, verify consistency
                    if (fullPeriodSchedules.size() > 1) {
                        UUID frequencyIdForComparison = oldFrequencyId;
                        boolean consistent = fullPeriodSchedules.stream()
                                .allMatch(s -> {
                                    long months = ChronoUnit.MONTHS.between(
                                            s.getPeriodStartDate(),
                                            s.getPeriodEndDate().plusDays(1)
                                    );
                                    UUID freqId = inferFrequencyIdFromDuration(months, configuration);
                                    // Either side may be null (duration matches no frequency master).
                                    return java.util.Objects.equals(frequencyIdForComparison, freqId);
                                });
                        
                        if (!consistent) {
                            // Inconsistent durations - cannot reliably infer frequency
                            oldFrequencyId = null;
                        }
                    }
                }
                // If only partial/non-inferable occurrences exist, oldFrequencyId remains null
                // This is handled safely by the reconciliation architecture
                
                detector.setOldFrequencyId(oldFrequencyId);
                detector.setFrequencyChanged(oldFrequencyId != null && !oldFrequencyId.equals(newFrequencyId));
            }
            
            // The contract value is the total the schedule allocates, so it is
            // compared with the sum of the active occurrences - never with one
            // (prorated or split) period's amount.
            BigDecimal allocatedAmount = allocatedAmount(existingSchedules);
            boolean amountsKnown = existingSchedules.stream()
                    .filter(s -> s.getPeriodStatus() != BillingPeriodStatus.CANCELLED)
                    .allMatch(s -> s.getBillingAmount() != null);
            if (currentAmount != null && amountsKnown) {
                detector.setOldAmount(allocatedAmount);
                detector.setNewAmount(currentAmount);
                detector.setAmountChanged(allocatedAmount.compareTo(currentAmount) != 0);
            }
        } else {
            detector.setNewAmount(currentAmount);
        }
        
        if (currentFrequency != null) {
            detector.setNewFrequencyId(currentFrequency.getBillingFrequencyId());
        }
        
        return detector;
    }

    private ConfigurationChangeDetector detectRecurringChanges(
            BillingConfiguration configuration,
            BillingRecurringConfiguration recurring,
            List<BillingSchedule> existingSchedules) {
        
        ConfigurationChangeDetector detector = new ConfigurationChangeDetector();
        
        LocalDate currentEffectiveFrom = recurring.getRecurringStartDate() != null
                ? recurring.getRecurringStartDate()
                : configuration.getEffectiveFrom();
        
        LocalDate currentEffectiveTo = recurring.getRecurringEndDate() != null
                ? recurring.getRecurringEndDate()
                : configuration.getEffectiveTo();
        
        BillingFrequencyMaster currentFrequency = recurring.getBillingFrequency() != null
                ? recurring.getBillingFrequency()
                : configuration.getBillingFrequency();
        
        BigDecimal currentAmount = recurring.getContractValue();
        
        if (!existingSchedules.isEmpty()) {
            LocalDate oldEffectiveFrom = existingSchedules.stream()
                    .map(BillingSchedule::getPeriodStartDate)
                    .min(LocalDate::compareTo)
                    .orElse(null);
            
            LocalDate oldEffectiveTo = existingSchedules.stream()
                    .map(BillingSchedule::getPeriodEndDate)
                    .max(LocalDate::compareTo)
                    .orElse(null);
            
            detector.setOldEffectiveFrom(oldEffectiveFrom);
            detector.setNewEffectiveFrom(currentEffectiveFrom);
            detector.setEffectiveFromChanged(oldEffectiveFrom != null && !oldEffectiveFrom.equals(currentEffectiveFrom));
            
            detector.setOldEffectiveTo(oldEffectiveTo);
            detector.setNewEffectiveTo(currentEffectiveTo);
            detector.setEffectiveToChanged(oldEffectiveTo != null && !oldEffectiveTo.equals(currentEffectiveTo));
            
            // Detect frequency change by comparing frequency IDs directly
            // This correctly distinguishes calendar-based frequencies (Monthly, Quarterly, etc.)
            // without using approximate day conversions
            if (currentFrequency != null && !existingSchedules.isEmpty()) {
                UUID oldFrequencyId = recurring.getBillingFrequency() != null 
                        ? recurring.getBillingFrequency().getBillingFrequencyId() 
                        : null;
                UUID newFrequencyId = currentFrequency.getBillingFrequencyId();
                detector.setOldFrequencyId(oldFrequencyId);
                detector.setNewFrequencyId(newFrequencyId);
                detector.setFrequencyChanged(oldFrequencyId != null && !oldFrequencyId.equals(newFrequencyId));
            }
            
            // The contract value is the total the schedule allocates, so it is
            // compared with the sum of the active occurrences - never with one
            // (prorated or split) period's amount.
            BigDecimal allocatedAmount = allocatedAmount(existingSchedules);
            boolean amountsKnown = existingSchedules.stream()
                    .filter(s -> s.getPeriodStatus() != BillingPeriodStatus.CANCELLED)
                    .allMatch(s -> s.getBillingAmount() != null);
            if (currentAmount != null && amountsKnown) {
                detector.setOldAmount(allocatedAmount);
                detector.setNewAmount(currentAmount);
                detector.setAmountChanged(allocatedAmount.compareTo(currentAmount) != 0);
            }
        } else {
            detector.setNewAmount(currentAmount);
        }
        
        if (currentFrequency != null) {
            detector.setNewFrequencyId(currentFrequency.getBillingFrequencyId());
        }
        
        return detector;
    }

    /**
     * The Fixed Price counterpart of
     * {@link #handleTermWindowChangeForRecurring}: either end of the billing
     * window moved, in either direction, so the occurrences reconciliation may
     * replace are retired and the schedule is generated again across the whole
     * new window. The two guards carry the same meaning here, and are likewise
     * evaluated before anything is retired.
     */
    private void handleWindowChangeForFixedPrice(
            BillingConfiguration configuration,
            BillingFixedPriceConfiguration fixedPrice,
            List<BillingSchedule> existingSchedules,
            ConfigurationChangeDetector detector) {

        LocalDate newEffectiveFrom = detector.getNewEffectiveFrom();
        LocalDate newEffectiveTo = detector.getNewEffectiveTo();

        if (newEffectiveFrom == null || newEffectiveTo == null) {
            log.warn("Cannot determine the new billing window for configuration {}",
                    configuration.getBillingConfigurationId());
            return;
        }

        List<BillingSchedule> active = existingSchedules.stream()
                .filter(s -> Boolean.TRUE.equals(s.getIsActive()))
                .filter(s -> s.getPeriodStatus() != BillingPeriodStatus.CANCELLED)
                .toList();

        List<BillingSchedule> outsideNewWindow = active.stream()
                .filter(s -> !isReplaceable(s))
                .filter(s -> !Boolean.TRUE.equals(s.getIsInvoiced())
                        && s.getPeriodStatus() != BillingPeriodStatus.INVOICED)
                .filter(s -> s.getPeriodEndDate().isBefore(newEffectiveFrom)
                        || s.getPeriodStartDate().isAfter(newEffectiveTo))
                .toList();

        if (!outsideNewWindow.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Cannot change Effective From to " + newEffectiveFrom
                    + " and Effective To to " + newEffectiveTo
                    + " because it conflicts with " + outsideNewWindow.size()
                    + " processed billing occurrences that fall outside the new period. "
                    + "Please resolve these occurrences first.");
        }

        // A One-Time contract is one obligation, and
        // generateOneTimeFixedPriceOccurrence states its own, stricter rule for
        // re-dating it; leave that error to say so.
        BillingFrequencyMaster frequency = configuration.getBillingFrequency();
        boolean oneTime = frequency != null && isOneTimeFrequency(frequency);

        if (!oneTime) {
            LocalDate earliestProcessedStart = active.stream()
                    .filter(s -> s.getPeriodStatus() == BillingPeriodStatus.TAX_CALCULATED
                            || s.getPeriodStatus() == BillingPeriodStatus.INVOICED)
                    .map(BillingSchedule::getPeriodStartDate)
                    .min(LocalDate::compareTo)
                    .orElse(null);

            if (earliestProcessedStart != null && newEffectiveFrom.isBefore(earliestProcessedStart)) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Cannot move Effective From back to " + newEffectiveFrom
                        + " because billing has already been processed from " + earliestProcessedStart
                        + ". The periods before it cannot be generated. "
                        + "Please resolve those occurrences first.");
            }
        }

        replanFixedPriceOccurrences(configuration, existingSchedules,
                "window change to " + newEffectiveFrom + " - " + newEffectiveTo);
    }

    /**
     * Retires the configuration's replaceable occurrences and generates its
     * Fixed Price schedule again. Shared by every reconciliation branch that
     * re-plans rather than re-allocates in place.
     */
    private void replanFixedPriceOccurrences(
            BillingConfiguration configuration,
            List<BillingSchedule> existingSchedules,
            String reason) {

        List<BillingSchedule> replaceable = existingSchedules.stream()
                .filter(this::isReplaceable)
                .toList();

        if (!replaceable.isEmpty()) {
            retireReplaceableOccurrences(replaceable);
            log.info("Retired {} unbilled occurrences of Fixed Price configuration {} for {}",
                    replaceable.size(), configuration.getBillingConfigurationId(), reason);
        }

        generateOccurrencesForFixedPrice(configuration.getBillingConfigurationId());
    }

    /**
     * Re-plans a Recurring term whose window moved - either end, in either
     * direction. The occurrences reconciliation may replace are retired and
     * the term is generated again across the whole new window, so pulling the
     * start back adds the earlier periods instead of leaving the term starting
     * where the superseded plan happened to start.
     *
     * <p>Both guards are evaluated before anything is retired, and both read
     * the term's immovable occurrences - the billed ones, and a due occurrence
     * whose tax is already calculated. The superseded guard counted every
     * TAX_PENDING occurrence, including the ones {@link #isReplaceable} had
     * just retired a few lines above, so moving a start date forward past a
     * due-but-untaxed period was refused although reconciliation was willing
     * to re-plan it.</p>
     */
    private void handleTermWindowChangeForRecurring(
            BillingConfiguration configuration,
            BillingRecurringConfiguration recurring,
            List<BillingSchedule> existingSchedules,
            ConfigurationChangeDetector detector) {

        LocalDate newEffectiveFrom = detector.getNewEffectiveFrom();
        LocalDate newEffectiveTo = detector.getNewEffectiveTo();

        if (newEffectiveFrom == null || newEffectiveTo == null) {
            log.warn("Cannot determine the new term window for configuration {}",
                    configuration.getBillingConfigurationId());
            return;
        }

        List<BillingSchedule> active = existingSchedules.stream()
                .filter(s -> Boolean.TRUE.equals(s.getIsActive()))
                .filter(s -> s.getPeriodStatus() != BillingPeriodStatus.CANCELLED)
                .toList();

        // Tax work that is under way and not yet invoiced: reconciliation
        // cannot re-plan it, and leaving it outside the term would orphan it.
        // An invoiced occurrence is settled history and is kept as it is, so
        // it never blocks the edit - the rule the superseded guard applied.
        List<BillingSchedule> taxInFlight = active.stream()
                .filter(s -> !isReplaceable(s))
                .filter(s -> !Boolean.TRUE.equals(s.getIsInvoiced())
                        && s.getPeriodStatus() != BillingPeriodStatus.INVOICED)
                .toList();

        List<BillingSchedule> outsideNewWindow = taxInFlight.stream()
                .filter(s -> s.getPeriodEndDate().isBefore(newEffectiveFrom)
                        || s.getPeriodStartDate().isAfter(newEffectiveTo))
                .toList();

        if (!outsideNewWindow.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Cannot change the Recurring term to " + newEffectiveFrom + " - " + newEffectiveTo
                    + " because it conflicts with " + outsideNewWindow.size()
                    + " processed billing occurrences that fall outside it. "
                    + "Please resolve these occurrences first.");
        }

        // Generation resumes after the last processed period (see
        // generateRecurringOccurrences), so periods before one can never be
        // created. Refuse that edit rather than accept the earlier start date
        // and silently bill none of the time it adds.
        LocalDate earliestProcessedStart = active.stream()
                .filter(s -> s.getPeriodStatus() == BillingPeriodStatus.TAX_CALCULATED
                        || s.getPeriodStatus() == BillingPeriodStatus.INVOICED)
                .map(BillingSchedule::getPeriodStartDate)
                .min(LocalDate::compareTo)
                .orElse(null);

        if (earliestProcessedStart != null && newEffectiveFrom.isBefore(earliestProcessedStart)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Cannot move the Recurring start date back to " + newEffectiveFrom
                    + " because billing has already been processed from " + earliestProcessedStart
                    + ". The periods before it cannot be generated. "
                    + "Please resolve those occurrences first.");
        }

        replanRecurringTerm(configuration, recurring, existingSchedules,
                "term window change to " + newEffectiveFrom + " - " + newEffectiveTo);
    }

    /**
     * Retires the Recurring term's replaceable occurrences and generates the
     * term again from its current configuration. Shared by every reconciliation
     * branch that re-plans rather than re-allocates in place.
     */
    private void replanRecurringTerm(
            BillingConfiguration configuration,
            BillingRecurringConfiguration recurring,
            List<BillingSchedule> existingSchedules,
            String reason) {

        List<BillingSchedule> replaceable = existingSchedules.stream()
                .filter(this::isReplaceable)
                .toList();

        if (!replaceable.isEmpty()) {
            retireReplaceableOccurrences(replaceable);
            log.info("Retired {} unbilled occurrences of Recurring configuration {} for {}",
                    replaceable.size(), recurring.getRecurringConfigurationId(), reason);
        }

        generateRecurringTerm(configuration, recurring);
    }

    private void handleAmountChangeForFixedPrice(
            BillingConfiguration configuration,
            BillingFixedPriceConfiguration fixedPrice,
            List<BillingSchedule> existingSchedules,
            ConfigurationChangeDetector detector) {

        reallocateUnbilledOccurrences(existingSchedules,
                plannedFixedPriceSchedule(configuration, fixedPrice, detector.getNewAmount()),
                "Fixed Price");
    }

    private void handleAmountChangeForRecurring(
            BillingConfiguration configuration,
            BillingRecurringConfiguration recurring,
            List<BillingSchedule> existingSchedules,
            ConfigurationChangeDetector detector) {

        reallocateUnbilledOccurrences(existingSchedules,
                plannedRecurringSchedule(configuration, recurring, detector.getNewAmount()),
                "Recurring");
    }

    /**
     * Applies a changed contract value to an unchanged schedule (same
     * periods): each occurrence takes the amount schedule generation would
     * give its period for the new value - the equal split (Fixed Price) or
     * the day-prorated share (Recurring) - in place, so occurrence
     * identities are kept. A TAX_PENDING occurrence's tax record is
     * invalidated, as before.
     * <p>
     * Once any occurrence has been billed (tax calculated or invoiced) the
     * change is refused: the existing rules never re-allocate a contract
     * across billed periods, and billed amounts change only through the
     * Finance correction process. Nothing is modified before that check.
     */
    private void reallocateUnbilledOccurrences(List<BillingSchedule> existingSchedules,
            List<BillingSchedule> plannedSchedule, String contractType) {

        long billed = existingSchedules.stream().filter(BillingOccurrenceServiceImpl::isBilled).count();
        if (billed > 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The " + contractType + " contract value cannot be changed because " + billed
                            + " billing occurrence(s) have already been billed (tax calculated or invoiced). "
                            + "Billed amounts are never re-allocated automatically; use the Finance "
                            + "correction process.");
        }

        Map<String, BigDecimal> plannedAmounts = new HashMap<>();
        plannedSchedule.forEach(s -> plannedAmounts.put(periodKey(s), s.getBillingAmount()));

        for (BillingSchedule schedule : existingSchedules) {
            if (schedule.getPeriodStatus() == BillingPeriodStatus.CANCELLED) {
                continue;
            }
            BigDecimal amount = plannedAmounts.get(periodKey(schedule));
            if (amount == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Billing occurrence " + schedule.getPeriodStartDate() + " to " + schedule.getPeriodEndDate()
                                + " is not part of the " + contractType + " schedule, so the contract value "
                                + "cannot be re-allocated to it.");
            }
            applyUnbilledAmount(schedule, amount);
        }
    }

    /**
     * Sets an unbilled (SCHEDULED or TAX_PENDING) occurrence's amount. A
     * TAX_PENDING occurrence's tax record, if any, no longer matches and is
     * removed so tax is calculated on the new amount.
     */
    private void applyUnbilledAmount(BillingSchedule schedule, BigDecimal amount) {
        if (schedule.getBillingAmount() != null && schedule.getBillingAmount().compareTo(amount) == 0) {
            return;
        }
        schedule.setBillingAmount(amount);
        billingScheduleRepository.save(schedule);
        if (schedule.getPeriodStatus() == BillingPeriodStatus.TAX_PENDING) {
            taxCalculationRepository.deleteByBillingScheduleId(schedule.getBillingScheduleId());
        }
        log.info("Billing amount of occurrence {} ({} to {}) changed", schedule.getBillingScheduleId(),
                schedule.getPeriodStartDate(), schedule.getPeriodEndDate());
    }

    /** Tax calculated or invoiced: its amount is final and never re-allocated by reconciliation. */
    private static boolean isBilled(BillingSchedule schedule) {
        return Boolean.TRUE.equals(schedule.getIsInvoiced())
                || schedule.getPeriodStatus() == BillingPeriodStatus.TAX_CALCULATED
                || schedule.getPeriodStatus() == BillingPeriodStatus.INVOICED;
    }

    /** Sum of the amounts the given occurrences allocate (cancelled ones excluded). */
    private static BigDecimal allocatedAmount(List<BillingSchedule> schedules) {
        return schedules.stream()
                .filter(s -> s.getPeriodStatus() != BillingPeriodStatus.CANCELLED)
                .map(BillingSchedule::getBillingAmount)
                .filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String periodKey(BillingSchedule schedule) {
        return schedule.getPeriodStartDate() + "|" + schedule.getPeriodEndDate();
    }

    /**
     * True when the existing active occurrences are exactly the planned
     * schedule - same periods, same amounts - so reconciliation has nothing
     * to do (an unchanged re-approval).
     */
    private static boolean matchesPlannedSchedule(List<BillingSchedule> existingSchedules,
            List<BillingSchedule> plannedSchedule) {
        List<BillingSchedule> existing = existingSchedules.stream()
                .filter(s -> s.getPeriodStatus() != BillingPeriodStatus.CANCELLED)
                .toList();
        if (plannedSchedule.isEmpty() || existing.size() != plannedSchedule.size()) {
            return false;
        }
        Map<String, BigDecimal> planned = new HashMap<>();
        plannedSchedule.forEach(s -> planned.put(periodKey(s), s.getBillingAmount()));
        return existing.stream().allMatch(s -> {
            BigDecimal amount = planned.get(periodKey(s));
            return amount != null && s.getBillingAmount() != null && amount.compareTo(s.getBillingAmount()) == 0;
        });
    }

    /**
     * The complete Fixed Price schedule the configuration describes for
     * {@code contractValue}, from Effective From - the same periods and
     * amounts generation produces. Not persisted. Empty when the dates or
     * frequency are incomplete.
     */
    private List<BillingSchedule> plannedFixedPriceSchedule(BillingConfiguration configuration,
            BillingFixedPriceConfiguration fixedPrice, BigDecimal contractValue) {
        LocalDate from = fixedPrice.getEffectiveFrom() != null ? fixedPrice.getEffectiveFrom()
                : configuration.getEffectiveFrom();
        LocalDate to = fixedPrice.getEffectiveTo() != null ? fixedPrice.getEffectiveTo()
                : configuration.getEffectiveTo();
        BillingFrequencyMaster frequency = configuration.getBillingFrequency();
        if (from == null || to == null || from.isAfter(to) || frequency == null || contractValue == null) {
            return List.of();
        }
        if (isOneTimeFrequency(frequency)) {
            return List.of(BillingSchedule.builder().periodStartDate(from).periodEndDate(to)
                    .billingAmount(contractValue).build());
        }
        if (frequency.getDurationUnit() == null || frequency.getDurationValue() == null) {
            return List.of();
        }
        return calculateAndCreateSchedules(configuration, null, frequency, from, from, to, contractValue,
                BillingScheduleType.PRIMARY, 1);
    }

    /** As {@link #plannedFixedPriceSchedule}, for a Recurring configuration's term. */
    private List<BillingSchedule> plannedRecurringSchedule(BillingConfiguration configuration,
            BillingRecurringConfiguration recurring, BigDecimal contractValue) {
        LocalDate from = recurring.getRecurringStartDate() != null ? recurring.getRecurringStartDate()
                : configuration.getEffectiveFrom();
        LocalDate to = recurring.getRecurringEndDate() != null ? recurring.getRecurringEndDate()
                : configuration.getEffectiveTo();
        BillingFrequencyMaster frequency = recurring.getBillingFrequency() != null
                ? recurring.getBillingFrequency() : configuration.getBillingFrequency();
        if (from == null || to == null || !from.isBefore(to) || frequency == null || contractValue == null
                || frequency.getDurationUnit() == null || frequency.getDurationValue() == null) {
            return List.of();
        }
        return calculateAndCreateSchedules(configuration, recurring, frequency, from, from, to, contractValue,
                BillingScheduleType.PRIMARY, 1);
    }

    /**
     * Whether reconciliation may replace an occurrence with the corrected
     * plan: active and not billed, and either SCHEDULED or TAX_PENDING (due,
     * tax not yet calculated - no completed tax calculation exists). A
     * tax-calculated or invoiced occurrence is final and only changes through
     * the Finance correction process.
     */
    private boolean isReplaceable(BillingSchedule schedule) {
        if (!Boolean.TRUE.equals(schedule.getIsActive()) || isBilled(schedule)) {
            return false;
        }
        if (schedule.getPeriodStatus() == BillingPeriodStatus.SCHEDULED) {
            return true;
        }
        return schedule.getPeriodStatus() == BillingPeriodStatus.TAX_PENDING
                && taxCalculationRepository.findByBillingScheduleId(schedule.getBillingScheduleId())
                        .map(tax -> tax.getStatus() != com.AccountReceivableManagement.entity_enums.tax_calculation
                                .TaxCalculationStatus.CALCULATED)
                        .orElse(true);
    }

    /**
     * Retires the unbilled occurrences reconciliation replaces. They are
     * deactivated, not deleted: a regenerated period with the same dates
     * reactivates the same row ({@link #persistOccurrencesIdempotently}) with
     * the corrected amount, so the occurrence keeps its identity and any
     * automatic billing run that refers to it stays linked - re-creating it
     * under a new id would make its run's period key
     * ({@code uk_automatic_billing_run_period}) collide. A period that is not
     * regenerated stays inactive and is never billed. A TAX_PENDING
     * occurrence's leftover (never completed) tax record is removed, so tax
     * is calculated on the corrected amount and no stale result is reused.
     */
    private void retireReplaceableOccurrences(List<BillingSchedule> occurrences) {
        for (BillingSchedule occurrence : occurrences) {
            if (occurrence.getPeriodStatus() == BillingPeriodStatus.TAX_PENDING) {
                taxCalculationRepository.deleteByBillingScheduleId(occurrence.getBillingScheduleId());
            }
            occurrence.setIsActive(false);
        }
        billingScheduleRepository.saveAll(occurrences);
        billingScheduleRepository.flush();
    }

    private void reconcileMilestonePlanOccurrences(BillingConfiguration configuration) {
        BillingMilestonePlan milestonePlan = billingMilestonePlanRepository
                .findByBillingConfigurationAndIsActiveTrue(configuration)
                .orElse(null);

        if (milestonePlan == null) {
            return;
        }

        List<BillingPaymentEntry> entries =
                billingPaymentEntryRepository.findByMilestonePlanAndIsActiveTrueOrderBySequenceAsc(milestonePlan);

        List<BillingSchedule> existingSchedules = billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration);

        // For milestone plans, all SCHEDULED occurrences are regenerated when the plan is
        // updated (plans can have varying numbers of entries). A due TAX_PENDING occurrence is
        // regenerated only when its payment entry changed (amount, date or removed), so it is
        // billed at the plan's current value; an unchanged one is left as it is.
        List<BillingSchedule> replaceable = existingSchedules.stream()
                .filter(this::isReplaceable)
                .filter(s -> s.getPeriodStatus() == BillingPeriodStatus.SCHEDULED || !matchesPaymentEntry(s, entries))
                .toList();

        if (!replaceable.isEmpty()) {
            retireReplaceableOccurrences(replaceable);
            log.info("Retired {} unbilled occurrences for Milestone Plan configuration update",
                    replaceable.size());
        }

        // Generate new occurrences from milestone plan entries
        generateOccurrencesForMilestonePlan(configuration, milestonePlan, entries);
    }

    /** Whether the occurrence is still exactly what its payment entry generates (sequence, date, amount). */
    private static boolean matchesPaymentEntry(BillingSchedule occurrence, List<BillingPaymentEntry> entries) {
        return entries.stream().anyMatch(entry -> java.util.Objects.equals(entry.getSequence(), occurrence.getPeriodNumber())
                && java.util.Objects.equals(entry.getBillingDate(), occurrence.getBillingDate())
                && entry.getAmount() != null && occurrence.getBillingAmount() != null
                && entry.getAmount().compareTo(occurrence.getBillingAmount()) == 0);
    }

    public void generateOccurrencesForMilestonePlan(
            BillingConfiguration configuration,
            BillingMilestonePlan milestonePlan,
            List<BillingPaymentEntry> entries) {

        validateConfigurationApproved(configuration);

        if (entries == null || entries.isEmpty()) {
            log.warn("No entries found for Milestone Plan {}", milestonePlan.getMilestonePlanId());
            return;
        }

        List<BillingSchedule> newSchedules = new ArrayList<>();
        java.util.Set<LocalDate> datesInBatch = new java.util.HashSet<>();

        for (BillingPaymentEntry entry : entries) {
            // For FULL_PAYMENT: generate single occurrence with billing date
            // For INSTALLMENTS: generate occurrence with billing date for each installment

            LocalDate billingDate;
            if (entry.getBillingDate() == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Billing date is required for all payment entries");
            }
            billingDate = entry.getBillingDate();

            // One occurrence per billing date: the unique key is (configuration,
            // start, end) and every milestone occurrence is a single day. Rows in
            // this batch are not persisted yet, so the lookup below cannot see
            // them - two entries on one date would both be inserted and collide.
            if (!datesInBatch.add(billingDate)) {
                throw new GlobalExceptionHandler.ValidationException(
                        "More than one payment entry of this Milestone Plan has the billing date "
                                + billingDate + ". Each billing date can have only one billing occurrence - "
                                + "change the billing date or combine the payment entries.");
            }

            // The unique key (configuration, start, end) also covers inactive
            // rows, so look at every row, not just active ones.
            BillingSchedule existing = billingScheduleRepository
                    .findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                            configuration, billingDate, billingDate)
                    .orElse(null);

            if (existing != null) {
                if (Boolean.TRUE.equals(existing.getIsActive())) {
                    log.info("Occurrence already exists for payment entry {} on {}", entry.getSequence(), billingDate);
                    continue;
                }

                if (Boolean.TRUE.equals(existing.getIsInvoiced())) {
                    throw new GlobalExceptionHandler.ValidationException(
                            "An invoiced billing occurrence already exists for the payment entry dated "
                                    + billingDate + " and cannot be regenerated.");
                }

                // Soft-deleted occurrence for the same date: reactivate it
                // instead of inserting a row that would violate the unique key.
                existing.setIsActive(true);
                existing.setPeriodNumber(entry.getSequence());
                existing.setBillingAmount(entry.getAmount());
                existing.setPeriodStatus(BillingPeriodStatus.SCHEDULED);
                existing.setTaxStatus(BillingPeriodStatus.PENDING);
                existing.setRemarks("Payment " + entry.getSequence());
                billingScheduleRepository.save(existing);
                log.info("Reactivated inactive occurrence for payment entry {} on {}", entry.getSequence(), billingDate);
                continue;
            }

            BillingSchedule schedule = BillingSchedule.builder()
                    .billingConfiguration(configuration)
                    .periodNumber(entry.getSequence())
                    .periodStartDate(billingDate)
                    .periodEndDate(billingDate)
                    .billingDate(billingDate)
                    .billingAmount(entry.getAmount())
                    .scheduleType(BillingScheduleType.PRIMARY)
                    .isPartialPeriod(false)
                    .periodStatus(BillingPeriodStatus.SCHEDULED)
                    .taxStatus(BillingPeriodStatus.PENDING)
                    .isInvoiced(false)
                    .isActive(true)
                    .remarks("Payment " + entry.getSequence())
                    .build();

            newSchedules.add(schedule);
        }

        if (!newSchedules.isEmpty()) {
            try {
                newSchedules.forEach(s -> logScheduleInsert("generateOccurrencesForMilestonePlan", s));
                billingScheduleRepository.saveAll(newSchedules);
                // Flush here so a constraint violation is raised - and attributed -
                // by this generation step rather than by whichever query next
                // triggers an auto-flush.
                billingScheduleRepository.flush();
                log.info("Generated {} occurrences for Milestone Plan configuration {}",
                        newSchedules.size(), configuration.getBillingConfigurationId());
            } catch (DataIntegrityViolationException e) {
                log.error("Data integrity violation while saving milestone plan occurrences: {}",
                        e.getMostSpecificCause().getMessage(), e);
                throw e;
            }
        }
    }
}
