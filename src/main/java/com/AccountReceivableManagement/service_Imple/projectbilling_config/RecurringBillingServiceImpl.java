package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.BillingPeriodDto;
import com.AccountReceivableManagement.dto.projectbilling_config.RenewalRequestDto;
import com.AccountReceivableManagement.dto.projectbilling_config.RecurringBillingRequestDto;
import com.AccountReceivableManagement.dto.projectbilling_config.RecurringBillingResponseDto;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingFrequencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingRecurringConfiguration;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.*;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingFrequencyMasterRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingRecurringConfigurationRepository;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingPeriodCalculatorService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.RecurringBillingService;
import com.AccountReceivableManagement.entity_enums.common.LockResourceType;
import com.AccountReceivableManagement.service_interface.concurrency_approval.RecordActionLockService;
import com.AccountReceivableManagement.security.ActorContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class RecurringBillingServiceImpl implements RecurringBillingService {

    private final BillingRecurringConfigurationRepository
            billingRecurringRepository;

    private final BillingConfigurationRepository
            billingConfigurationRepository;

    private final BillingFrequencyMasterRepository
            billingFrequencyRepository;

    private final BillingScheduleRepository
            billingScheduleRepository;

    private final BillingPeriodCalculatorService
            billingPeriodCalculatorService;

    private final BillingOccurrenceServiceImpl billingOccurrenceService;
    private final RecordActionLockService recordActionLockService;

    private void validateConfigurationApproved(BillingConfiguration configuration) {
        log.warn("validateConfigurationApproved() called. Billing Configuration ID: {}, Current status: {}", 
                configuration.getBillingConfigurationId(), configuration.getApprovalStatus());
        
        if (configuration.getApprovalStatus() != ApprovalStatus.APPROVED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Configuration must be APPROVED to generate Billing Schedules. Current status: " +
                    configuration.getApprovalStatus());
        }
    }


    @Override
    @Transactional
    public RecurringBillingResponseDto create(
            UUID billingConfigurationId,
            RecurringBillingRequestDto request) {

        log.info("Creating recurring billing configuration for billing configuration: {}", billingConfigurationId);

        /*
         * 1. Get Billing Configuration
         */
        BillingConfiguration configuration =
                billingConfigurationRepository.findById(billingConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Billing Configuration not found."));

        // Block if another user holds the parent BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                billingConfigurationId
        );

        /*
         * 2. Billing Configuration must be in DRAFT - unless it has no recurring term at all
         *
         * Recurring configuration is created while the parent Billing
         * Configuration is being configured. A configuration that was submitted
         * or approved without its term (possible before submission and approval
         * required one) has nothing to bill and no term to edit: its term may be
         * added now, and the configuration then goes (back) through approval
         * exactly as after an edit, so approval generates its occurrences.
         */
        log.info("Current approval status of billing configuration: {}", configuration.getApprovalStatus());

        boolean hasActiveTerm = billingRecurringRepository
                .existsByBillingConfigurationAndIsActiveTrue(configuration);

        boolean addingMissingTerm =
                configuration.getApprovalStatus() != ApprovalStatus.DRAFT && !hasActiveTerm;

        if (configuration.getApprovalStatus() != ApprovalStatus.DRAFT && hasActiveTerm) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Recurring billing configuration can only be created while the billing configuration is in Draft. Current status: " + configuration.getApprovalStatus());
        }

        /*
         * 3. Validate Billing Type
         */
        if (configuration.getBillingType() == null ||
                configuration.getBillingType().getBillingTypeName() == null ||
                configuration.getBillingType().getBillingTypeName().isBlank()) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Type is required for recurring billing.");
        }

        String billingTypeName =
                configuration.getBillingType()
                        .getBillingTypeName()
                        .trim();

        if (!billingTypeName.equalsIgnoreCase("Subscription") &&
                !billingTypeName.equalsIgnoreCase("Recurring")) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Selected Billing Configuration does not support recurring billing.");
        }

        /*
         * 4. Prevent duplicate active recurring configuration
         */
        if (hasActiveTerm) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Recurring configuration already exists.");
        }

        /*
         * 5. Validate recurring request
         */
        validateRecurringBillingRequest(request);

        /*
         * 6. Get Billing Frequency
         */
        BillingFrequencyMaster billingFrequency =
                getBillingFrequency(
                        request.getBillingFrequencyId());

        /*
         * 7. Validate recurring dates against project duration
         */
        validateEffectiveDatesAgainstProjectDuration(
                configuration,
                request.getRecurringStartDate(),
                request.getRecurringEndDate());

        /*
         * 8. Determine Contract Value
         *
         * PMS_BUDGET:
         *     Contract value comes from Project Budget.
         *
         * MANUAL:
         *     Contract value comes from user input.
         */
        BigDecimal contractValue =
                request.getContractValue();

        ContractValueSource contractValueSource =
                request.getContractValueSource();

        if (contractValueSource == null) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Contract value source is required.");
        }

        if (contractValueSource == ContractValueSource.PMS_BUDGET) {

            /*
             * Project is mandatory for PMS_BUDGET.
             */
            if (configuration.getProject() == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Project is required when using Project Budget as contract value source.");
            }

            BigDecimal projectBudget =
                    configuration.getProject()
                            .getProjectBudget();

            /*
             * Project budget must exist and be greater than 0.
             */
            if (projectBudget == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Project Budget is not available for the selected project.");
            }

            if (projectBudget.compareTo(BigDecimal.ZERO) <= 0) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Project Budget must be greater than zero.");
            }

            /*
             * Actual contract value becomes the project budget.
             * Do not use the manual contractValue from request.
             */
            contractValue = projectBudget;

        } else if (contractValueSource == ContractValueSource.MANUAL) {

            /*
             * Manual contract value must be supplied and greater than 0.
             */
            if (contractValue == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Manual Budget is required when using MANUAL as contract value source.");
            }

            if (contractValue.compareTo(BigDecimal.ZERO) <= 0) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Manual Budget must be greater than zero.");
            }

        } else {

            throw new GlobalExceptionHandler.ValidationException(
                    "Unsupported contract value source.");
        }

        /*
         * 9. Store the ACTUAL contract value in Billing Configuration.
         *
         * IMPORTANT:
         *
         * Project Budget is stored in:
         *     project_master_reference.project_budget
         *
         * Actual Billing Contract Value is stored in:
         *     billing_configuration.contract_value
         *
         * This allows the approval/review screen to display
         * the actual contracted amount rather than the project budget.
         */
        configuration.setContractValue(contractValue);

        if (addingMissingTerm) {
            // APPROVED -> PENDING_APPROVAL + INACTIVE, REJECTED -> DRAFT, PENDING_APPROVAL stays: as after an edit.
            handleApprovalStateTransition(configuration);
            log.info("Recurring term added to billing configuration {} that had none; it now awaits approval ({}), "
                    + "which generates its occurrences.", billingConfigurationId, configuration.getApprovalStatus());
        }

        configuration.setUpdatedAt(LocalDateTime.now());

        billingConfigurationRepository.save(configuration);

        /*
         * 10. Create Recurring Configuration
         */
        BillingRecurringConfiguration recurring =
                BillingRecurringConfiguration.builder()
                        .billingConfiguration(configuration)

                        .recurringName(
                                request.getRecurringName())

                        .contractValue(
                                contractValue)

                        .contractValueSource(
                                contractValueSource)

                        .billingFrequency(
                                billingFrequency)

                        .recurringStartDate(
                                request.getRecurringStartDate())

                        .recurringEndDate(
                                request.getRecurringEndDate())

                        .renewalType(
                                request.getRenewalType())

                        .renewalDurationType(
                                request.getRenewalDurationType())

                        .renewalDurationValue(
                                request.getRenewalDurationValue())

                        .renewalDurationUnit(
                                request.getRenewalDurationUnit())

                        .renewalPricingType(
                                request.getRenewalPricingType())

                        .renewalContractValue(
                                request.getRenewalContractValue())

                        .renewalBillingFrequency(
                                getRenewalFrequency(
                                        request.getRenewalBillingFrequencyId()))

                        .renewalEffectiveFrom(
                                request.getRenewalEffectiveFrom())

                        .remarks(
                                request.getRemarks())

                        .isActive(true)

                        .createdAt(
                                LocalDateTime.now())

                        .updatedAt(
                                LocalDateTime.now())

                        .build();

        /*
         * 11. Save Recurring Configuration
         */
        BillingRecurringConfiguration saved =
                billingRecurringRepository.save(recurring);

        log.info("Recurring billing configuration created successfully with ID: {}. Parent billing configuration status: {}. NO schedules generated - will be generated on approval.", 
                saved.getRecurringConfigurationId(), configuration.getApprovalStatus());

        /*
         * 12. Return response
         *
         * IMPORTANT: Billing Schedule and Occurrences are NOT generated here.
         * They will be generated when the parent Billing Configuration is APPROVED.
         * This allows saving the recurring configuration while the parent is in DRAFT status.
         */
        return mapToResponse(saved);
    }

    @Override
    @Transactional
    public RecurringBillingResponseDto update(
            UUID recurringConfigurationId,
            RecurringBillingRequestDto request) {

        log.info("Updating recurring billing configuration with ID: {}", recurringConfigurationId);

        BillingRecurringConfiguration recurring =
                billingRecurringRepository.findById(recurringConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Recurring configuration not found."));

        BillingConfiguration configuration =
                recurring.getBillingConfiguration();

        if (configuration == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Configuration is not associated with this recurring configuration.");
        }

        // Block if another user holds the parent BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                configuration.getBillingConfigurationId()
        );

        log.info("Parent billing configuration ID: {}, Current approval status: {}", 
                configuration.getBillingConfigurationId(), configuration.getApprovalStatus());

        /*
         * Do NOT require the Billing Configuration to be APPROVED/ACTIVE here.
         *
         * Recurring configuration can be edited while the overall
         * Billing Configuration is still in DRAFT/PENDING_APPROVAL.
         *
         * Approval/activation should be validated when the billing
         * configuration is submitted/approved/activated.
         */

        // Validate recurring request
        validateRecurringBillingRequest(request);

        BillingFrequencyMaster billingFrequency =
                getBillingFrequency(request.getBillingFrequencyId());

        if (billingFrequency == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency is required.");
        }

        // Validate effective dates
        validateEffectiveDatesAgainstProjectDuration(
                configuration,
                request.getRecurringStartDate(),
                request.getRecurringEndDate());

        // ---------------------------------------------------------
        // CONTRACT VALUE
        // ---------------------------------------------------------

        BigDecimal contractValue = request.getContractValue();

        ContractValueSource contractValueSource =
                request.getContractValueSource();

        if (contractValueSource == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Contract value source is required.");
        }

        if (contractValueSource == ContractValueSource.PMS_BUDGET) {

            /*
             * Project is mandatory for PMS_BUDGET.
             */
            if (configuration.getProject() == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Project is required when using Project Budget as contract value source.");
            }

            BigDecimal projectBudget =
                    configuration.getProject().getProjectBudget();

            /*
             * Project budget must exist and be greater than 0.
             */
            if (projectBudget == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Project Budget is not available for the selected project.");
            }

            if (projectBudget.compareTo(BigDecimal.ZERO) <= 0) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Project Budget must be greater than zero.");
            }

            /*
             * Actual contract value becomes the project budget.
             * Do not use the manual contractValue from request.
             */
            contractValue = projectBudget;

        } else if (contractValueSource == ContractValueSource.MANUAL) {

            /*
             * Manual contract value must be supplied and greater than 0.
             */
            if (contractValue == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Manual Budget is required when using MANUAL as contract value source.");
            }

            if (contractValue.compareTo(BigDecimal.ZERO) <= 0) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Manual Budget must be greater than zero.");
            }

        } else {

            throw new GlobalExceptionHandler.ValidationException(
                    "Unsupported contract value source.");
        }

        // Store the actual recurring contract value in the parent billing configuration.
        configuration.setContractValue(contractValue);

        // Handle approval state transition for the parent configuration
        handleApprovalStateTransition(configuration);
        
        configuration.setUpdatedAt(LocalDateTime.now());

        billingConfigurationRepository.save(configuration);

        // ---------------------------------------------------------
        // UPDATE RECURRING CONFIGURATION
        // ---------------------------------------------------------

        recurring.setRecurringName(request.getRecurringName());

        recurring.setContractValue(contractValue);

        recurring.setContractValueSource(contractValueSource);

        recurring.setBillingFrequency(billingFrequency);

        recurring.setRecurringStartDate(
                request.getRecurringStartDate());

        recurring.setRecurringEndDate(
                request.getRecurringEndDate());

        recurring.setRenewalType(
                request.getRenewalType());

        recurring.setRenewalDurationType(
                request.getRenewalDurationType());

        recurring.setRenewalDurationValue(
                request.getRenewalDurationValue());

        recurring.setRenewalDurationUnit(
                request.getRenewalDurationUnit());

        recurring.setRenewalPricingType(
                request.getRenewalPricingType());

        recurring.setRenewalContractValue(
                request.getRenewalContractValue());

        recurring.setRenewalBillingFrequency(
                getRenewalFrequency(
                        request.getRenewalBillingFrequencyId()));

        recurring.setRenewalEffectiveFrom(
                request.getRenewalEffectiveFrom());

        recurring.setRemarks(
                request.getRemarks());

        recurring.setUpdatedAt(LocalDateTime.now());

        BillingRecurringConfiguration saved =
                billingRecurringRepository.save(recurring);

        // ---------------------------------------------------------
        // GENERATE SCHEDULES AND OCCURRENCES (ONLY IF APPROVED)
        // ---------------------------------------------------------

        /*
         * Only generate/regenerate schedules and occurrences when the
         * parent Billing Configuration is APPROVED.
         *
         * DRAFT/PENDING_APPROVAL/REJECTED:
         *   - Save configuration changes only
         *   - DO NOT generate schedules/occurrences
         *
         * APPROVED:
         *   - Invalidate old schedules
         *   - Generate new schedules
         *   - Reconcile occurrences
         */
        log.info("Checking if schedule generation should occur. Parent approval status: {}", configuration.getApprovalStatus());
        
        if (configuration.getApprovalStatus() == ApprovalStatus.APPROVED) {

            log.info("Configuration is APPROVED. Generating/regenerating billing schedules for recurring configuration: {}", saved.getRecurringConfigurationId());

            // Invalidate old schedules
            List<BillingSchedule> existingSchedules =
                    billingScheduleRepository
                            .findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(
                                    saved);

            if (existingSchedules != null && !existingSchedules.isEmpty()) {

                LocalDateTime now = LocalDateTime.now();

                for (BillingSchedule schedule : existingSchedules) {

                    /*
                     * Don't modify an already invoiced schedule.
                     * It represents historical billing data.
                     */
                    if (Boolean.TRUE.equals(schedule.getIsInvoiced())) {
                        continue;
                    }

                    schedule.setIsActive(false);
                    schedule.setUpdatedAt(now);
                }

                billingScheduleRepository.saveAll(existingSchedules);
            }

            // Generate new schedule
            generateBillingSchedule(
                    configuration,
                    saved);

            // Reconcile billing occurrences on update
            billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(
                    configuration.getBillingConfigurationId());
        } else {
            log.info("Configuration is NOT APPROVED (status: {}). Skipping schedule generation. Configuration saved successfully.", configuration.getApprovalStatus());
        }

        return mapToResponse(saved);
    }

    private void validateRecurringBillingRequest(
            RecurringBillingRequestDto request) {

        // Validate basic date constraints
        if (request.getRecurringStartDate()
                .isAfter(request.getRecurringEndDate())) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Recurring Start Date cannot be after End Date.");
        }

        // Conditional validation for recurring name
        // Only required if it's a subscription-based recurring (has renewalType AUTO)
        if (request.getRenewalType() == RenewalType.AUTO && 
            (request.getRecurringName() == null || request.getRecurringName().trim().isEmpty())) {
            
            throw new GlobalExceptionHandler.ValidationException(
                    "Recurring Name is required for subscription-based recurring billing with AUTO renewal.");
        }

        // Conditional validation for renewal fields
        // Only validate renewal fields if renewalType is AUTO
        if (request.getRenewalType() == RenewalType.AUTO) {
            
            if (request.getRenewalDurationType() == null) {

                throw new GlobalExceptionHandler.ValidationException(
                        "Renewal Duration Type is required for AUTO renewal.");
            }

            if (request.getRenewalPricingType() == null) {

                throw new GlobalExceptionHandler.ValidationException(
                        "Renewal Pricing Type is required for AUTO renewal.");
            }

            if (request.getRenewalBillingFrequencyId() == null) {

                throw new GlobalExceptionHandler.ValidationException(
                        "Renewal Billing Frequency is required for AUTO renewal.");
            }

            if (request.getRenewalEffectiveFrom() == null) {

                throw new GlobalExceptionHandler.ValidationException(
                        "Renewal Effective From is required for AUTO renewal.");
            }

            LocalDate minimumRenewalDate =
                    request.getRecurringEndDate().plusDays(1);

            if (request.getRenewalEffectiveFrom()
                    .isBefore(minimumRenewalDate)) {

                throw new GlobalExceptionHandler.ValidationException(
                        "Renewal Start Date must be after Recurring End Date.");
            }

            if (request.getRenewalDurationType()
                    == RenewalDurationType.CUSTOM) {

                if (request.getRenewalDurationValue() == null
                        || request.getRenewalDurationValue() <= 0) {

                    throw new GlobalExceptionHandler.ValidationException(
                            "Renewal Duration Value is required for CUSTOM duration type.");
                }

                if (request.getRenewalDurationUnit() == null) {

                    throw new GlobalExceptionHandler.ValidationException(
                            "Renewal Duration Unit is required for CUSTOM duration type.");
                }
            }

            if (request.getRenewalPricingType()
                    == RenewalPricingType.REVISED_PRICE) {

                if (request.getRenewalContractValue() == null
                        || request.getRenewalContractValue()
                        .compareTo(BigDecimal.ZERO) <= 0) {

                    throw new GlobalExceptionHandler.ValidationException(
                            "Renewal Contract Value is required for REVISED_PRICE pricing type.");
                }
            }

            // Clean up null values for certain combinations
            if (request.getRenewalDurationType()
                    == RenewalDurationType.SAME_DURATION) {

                request.setRenewalDurationValue(null);
                request.setRenewalDurationUnit(null);
            }

            if (request.getRenewalPricingType()
                    == RenewalPricingType.SAME_PRICE) {

                request.setRenewalContractValue(null);
            }
        }
        // For MANUAL renewal or null renewalType, renewal fields are optional
        // and should not cause validation failures
    }

    private void validateEffectiveDatesAgainstProjectDuration(
            BillingConfiguration configuration,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        var project = configuration.getProject();


        if (effectiveFrom != null &&
                effectiveTo != null &&
                effectiveFrom.isAfter(effectiveTo)) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From date cannot be after Effective To date.");
        }

        // A configuration without a project (PRODUCT_SERVICE) has no project
        // window to check against.
        if (project == null) {
            return;
        }
        LocalDate projectStart = project.getStartDate();
        LocalDate projectEnd = project.getEndDate();

        if (projectStart == null || projectEnd == null) {
            return;
        }

        if (effectiveFrom != null &&
                effectiveFrom.isBefore(projectStart)) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From date cannot be before Project Start Date ("
                            + projectStart + ").");
        }

        if (effectiveTo != null &&
                effectiveTo.isAfter(projectEnd)) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Effective To date cannot be after Project End Date ("
                            + projectEnd + ").");
        }
    }

    private BillingFrequencyMaster getBillingFrequency(UUID id) {
        if (id == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency is required for recurring billing.");
        }

        BillingFrequencyMaster frequency =
                billingFrequencyRepository.findById(id)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Billing Frequency not found."));

        if (!Boolean.TRUE.equals(frequency.getIsActive())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Selected Billing Frequency is inactive.");
        }

        if (frequency.getDurationValue() == null || frequency.getDurationValue() <= 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency duration value must be positive.");
        }

        if (frequency.getDurationUnit() == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency duration unit is required.");
        }

        return frequency;
    }

    private BillingFrequencyMaster getRenewalFrequency(UUID id) {

        if (id == null) {
            return null;
        }

        BillingFrequencyMaster frequency =
                billingFrequencyRepository.findById(id)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Renewal Billing Frequency not found."));

        if (!Boolean.TRUE.equals(frequency.getIsActive())) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Selected Renewal Billing Frequency is inactive.");
        }

        return frequency;
    }

    @Override
    @Transactional(readOnly = true)
    public RecurringBillingResponseDto get(
            UUID recurringConfigurationId) {

        BillingRecurringConfiguration recurring =
                billingRecurringRepository.findById(recurringConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Recurring configuration not found."));

        return mapToResponse(recurring);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RecurringBillingResponseDto> getByBillingConfiguration(
            UUID billingConfigurationId) {

        BillingConfiguration configuration =
                billingConfigurationRepository.findById(billingConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Billing Configuration not found."));

        return billingRecurringRepository
                .findAllByBillingConfigurationAndIsActiveTrue(configuration)
                .stream()
                .map(this::mapToResponse)
                .toList();
    }

    @Override
    @Transactional
    public void delete(UUID recurringConfigurationId) {

        BillingRecurringConfiguration recurring =
                billingRecurringRepository.findById(recurringConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Recurring configuration not found."));

        BillingConfiguration configuration =
                recurring.getBillingConfiguration();

        // Block if another user holds the parent BILLING_CONFIGURATION edit lock
        if (configuration != null) {
            recordActionLockService.validateNotLockedByAnotherUser(
                    LockResourceType.BILLING_CONFIGURATION,
                    configuration.getBillingConfigurationId()
            );
        }

        if (configuration != null &&
                configuration.getApprovalStatus() == ApprovalStatus.APPROVED) {

            throw new GlobalExceptionHandler.ValidationException(
                    "Approved Billing Configuration cannot be modified.");
        }

        recurring.setIsActive(false);
        recurring.setUpdatedAt(LocalDateTime.now());

        billingRecurringRepository.save(recurring);
    }

    private RecurringBillingResponseDto mapToResponse(
            BillingRecurringConfiguration recurring) {

        return RecurringBillingResponseDto.builder()
                .recurringConfigurationId(
                        recurring.getRecurringConfigurationId())
                .recurringName(
                        recurring.getRecurringName())
                .contractValue(
                        recurring.getContractValue())
                .contractValueSource(
                        recurring.getContractValueSource())
                .billingFrequencyId(
                        recurring.getBillingFrequency() != null
                                ? recurring.getBillingFrequency().getBillingFrequencyId()
                                : null)
                .billingFrequencyName(
                        recurring.getBillingFrequency() != null
                                ? recurring.getBillingFrequency().getBillingFrequencyName()
                                : null)
                .recurringStartDate(
                        recurring.getRecurringStartDate())
                .recurringEndDate(
                        recurring.getRecurringEndDate())
                .renewalType(
                        recurring.getRenewalType())
                .renewalDurationType(
                        recurring.getRenewalDurationType())
                .renewalDurationValue(
                        recurring.getRenewalDurationValue())
                .renewalDurationUnit(
                        recurring.getRenewalDurationUnit())
                .renewalPricingType(
                        recurring.getRenewalPricingType())
                .renewalContractValue(
                        recurring.getRenewalContractValue())
                .renewalBillingFrequencyId(
                        recurring.getRenewalBillingFrequency() != null
                                ? recurring.getRenewalBillingFrequency().getBillingFrequencyId()
                                : null)
                .renewalBillingFrequencyName(
                        recurring.getRenewalBillingFrequency() != null
                                ? recurring.getRenewalBillingFrequency().getBillingFrequencyName()
                                : null)
                .renewalEffectiveFrom(
                        recurring.getRenewalEffectiveFrom())
                .remarks(
                        recurring.getRemarks())
                .createdAt(
                        recurring.getCreatedAt())
                .updatedAt(
                        recurring.getUpdatedAt())
                .renewedFromId(
                        recurring.getRenewedFrom() != null
                                ? recurring.getRenewedFrom().getRecurringConfigurationId()
                                : null)
                .renewalApprovalStatus(recurring.getRenewalApprovalStatus())
                .build();
    }

    public void generateBillingSchedule(
            BillingConfiguration configuration,
            BillingRecurringConfiguration recurring) {

        log.warn("generateBillingSchedule() called for recurring configuration: {}. Parent billing configuration ID: {}. Parent approval status: {}", 
                recurring.getRecurringConfigurationId(), configuration.getBillingConfigurationId(), configuration.getApprovalStatus());
        
        validateConfigurationApproved(configuration);

        LocalDate startDate = recurring.getRecurringStartDate();

        if (startDate == null) {
            startDate = configuration.getEffectiveFrom();
        }

        if (startDate == null) {
            startDate = configuration.getProject().getStartDate();
        }

        LocalDate endDate = recurring.getRecurringEndDate();

        if (endDate == null) {
            endDate = configuration.getEffectiveTo();
        }

        if (endDate == null) {
            endDate = configuration.getProject().getEndDate();
        }

        if (startDate == null || endDate == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing schedule cannot be generated because billing start or end date is missing.");
        }

        if (startDate.isAfter(endDate)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Recurring billing start date cannot be after the end date.");
        }

        BillingFrequencyMaster frequency =
                recurring.getBillingFrequency();

        if (frequency == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Frequency is required for recurring billing.");
        }

        /*
         * Check if schedules already exist for this recurring configuration.
         * If they do, skip generation to avoid duplicates.
         */
        List<BillingSchedule> existingSchedules =
                billingScheduleRepository
                        .findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(
                                recurring);

        if (existingSchedules != null && !existingSchedules.isEmpty()) {
            log.info(
                    "Billing schedules already exist for recurring configuration {}. Skipping generation.",
                    recurring.getRecurringConfigurationId());
            return;
        }

        List<BillingPeriodDto> periods =
                billingPeriodCalculatorService.calculatePeriodsWithAmount(
                        startDate,
                        endDate,
                        frequency.getDurationValue(),
                        frequency.getDurationUnit().toString(),
                        recurring.getContractValue(),
                        false // Use total budget distribution (day-based proration) for recurring billing
                );

        for (BillingPeriodDto periodDto : periods) {

            BillingSchedule schedule =
                    BillingSchedule.builder()
                            .billingConfiguration(configuration)
                            .recurringConfiguration(recurring)
                            .periodNumber(periodDto.getPeriodNumber())
                            .periodStartDate(periodDto.getPeriodStartDate())
                            .periodEndDate(periodDto.getPeriodEndDate())
                            .billingDate(periodDto.getPeriodEndDate())
                            .billingAmount(periodDto.getBillingAmount())
                            .scheduleType(BillingScheduleType.PRIMARY)
                            .isPartialPeriod(periodDto.getIsPartialPeriod())
                            .periodStatus(BillingPeriodStatus.SCHEDULED)
                            .taxStatus(BillingPeriodStatus.PENDING)
                            .isInvoiced(false)
                            .isActive(true)
                            .createdAt(LocalDateTime.now())
                            .updatedAt(LocalDateTime.now())
                            .build();

            log.info("[BillingScheduleInsert] source=RecurringBillingServiceImpl.generateBillingSchedule configurationId={} recurringId={} periodStart={} periodEnd={}",
                    configuration.getBillingConfigurationId(), schedule.getRecurringConfiguration() != null ? schedule.getRecurringConfiguration().getRecurringConfigurationId() : null, schedule.getPeriodStartDate(), schedule.getPeriodEndDate());
            billingScheduleRepository.save(schedule);
        }

        log.info(
                "Generated {} billing periods for recurring configuration {}",
                periods.size(),
                recurring.getRecurringConfigurationId()
        );
    }

    private void regenerateBillingSchedule(
            BillingConfiguration configuration,
            BillingRecurringConfiguration recurring) {

        // Delete existing schedules
        billingScheduleRepository.deleteByRecurringConfiguration(recurring);

        // Generate new schedules
        generateBillingSchedule(configuration, recurring);

        log.info("Regenerated billing schedule for recurring configuration {}",
                recurring.getRecurringConfigurationId());
    }

    @Override
    public List<BillingPeriodDto> getBillingSchedule(UUID recurringConfigurationId) {

        BillingRecurringConfiguration recurringConfiguration =
                billingRecurringRepository.findById(recurringConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Recurring billing configuration not found."));

        return billingScheduleRepository
                .findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(
                        recurringConfiguration)
                .stream()
                .map(schedule -> BillingPeriodDto.builder()
                        .periodNumber(schedule.getPeriodNumber())
                        .periodStartDate(schedule.getPeriodStartDate())
                        .periodEndDate(schedule.getPeriodEndDate())
                        .billingAmount(schedule.getBillingAmount())
                        .isPartialPeriod(schedule.getIsPartialPeriod())
                        .build())
                .collect(Collectors.toList());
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
    private void handleApprovalStateTransition(BillingConfiguration configuration) {
        ApprovalStatus currentStatus = configuration.getApprovalStatus();
        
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
                configuration.setSubmittedByUserId(ActorContext.currentUserId());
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

    @Override
    @Transactional
    public RecurringBillingResponseDto renew(
            UUID recurringConfigurationId,
            RenewalRequestDto request) {

        log.info("Renewing recurring configuration: {}", recurringConfigurationId);

        // Get original recurring configuration
        BillingRecurringConfiguration originalRecurring =
                billingRecurringRepository.findById(recurringConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Recurring configuration not found."));

        BillingConfiguration originalConfiguration =
                originalRecurring.getBillingConfiguration();

        if (originalConfiguration == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Billing Configuration is not associated with this recurring configuration.");
        }

        // Block if another user holds the parent BILLING_CONFIGURATION edit lock
        recordActionLockService.validateNotLockedByAnotherUser(
                LockResourceType.BILLING_CONFIGURATION,
                originalConfiguration.getBillingConfigurationId()
        );

        // Validate renewal eligibility
        validateRenewalEligibility(originalRecurring, originalConfiguration);

        // Validate renewal request
        validateRenewalRequest(request);

        // Determine renewal parameters based on renewal option type
        BigDecimal newContractValue;
        BillingFrequencyMaster newFrequency;
        LocalDate newEffectiveFrom = request.getEffectiveFrom();
        LocalDate newEffectiveTo = request.getEffectiveTo();

        if (request.getRenewalOptionType() == RenewalOptionType.SAME_AS_PREVIOUS) {
            // SAME_AS_PREVIOUS: Copy from original
            newContractValue = originalRecurring.getContractValue();
            newFrequency = originalRecurring.getBillingFrequency();

        } else {
            // CUSTOM: Use request values
            newContractValue = request.getRecurringAmount();
            if (newContractValue == null || newContractValue.compareTo(BigDecimal.ZERO) <= 0) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Recurring amount is required for custom renewal.");
            }

            if (request.getBillingFrequencyId() != null) {
                newFrequency = getBillingFrequency(request.getBillingFrequencyId());
            } else {
                newFrequency = originalRecurring.getBillingFrequency();
            }
        }

        // Validate dates
        if (newEffectiveFrom == null || newEffectiveTo == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From and Effective To are required for renewal.");
        }

        if (newEffectiveFrom.isAfter(newEffectiveTo)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From cannot be after Effective To.");
        }

        validateRenewalTerm(originalRecurring, originalConfiguration, newEffectiveFrom, newEffectiveTo);

        // For product/service context, update product name/description if provided
        if (originalConfiguration.getBillingContext() == BillingContext.PRODUCT_SERVICE) {
            if (request.getProductName() != null) {
                originalConfiguration.setProductName(request.getProductName());
            }
            if (request.getProductDescription() != null) {
                originalConfiguration.setProductDescription(request.getProductDescription());
            }
            billingConfigurationRepository.save(originalConfiguration);
        }

        // Create new recurring configuration
        BillingRecurringConfiguration newRecurring =
                BillingRecurringConfiguration.builder()
                        .billingConfiguration(originalConfiguration)
                        .recurringName(originalRecurring.getRecurringName())
                        .contractValue(newContractValue)
                        .contractValueSource(ContractValueSource.MANUAL)
                        .billingFrequency(newFrequency)
                        .recurringStartDate(newEffectiveFrom)
                        .recurringEndDate(newEffectiveTo)
                        .renewedFrom(originalRecurring)
                        .renewalType(null) // Renewal configuration doesn't have renewal config itself
                        .renewalDurationType(null)
                        .renewalDurationValue(null)
                        .renewalDurationUnit(null)
                        .renewalPricingType(null)
                        .renewalContractValue(null)
                        .renewalBillingFrequency(null)
                        .renewalEffectiveFrom(null)
                        .remarks("Renewed from configuration: " + recurringConfigurationId)
                        // Not billable until approved: the existing configuration approval
                        // activates it and generates its occurrences.
                        .isActive(false)
                        .renewalApprovalStatus(ApprovalStatus.PENDING_APPROVAL)
                        .createdAt(LocalDateTime.now())
                        .updatedAt(LocalDateTime.now())
                        .build();

        BillingRecurringConfiguration saved =
                billingRecurringRepository.save(newRecurring);

        /*
         * The renewal goes through the existing approval workflow: the billing
         * configuration awaits approval, as after an edit. Approval activates
         * the renewal and generates its occurrences; rejection marks it
         * REJECTED. The original term is left as it is.
         */
        originalConfiguration.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
        // Whoever requested the renewal is its maker (maker-checker).
        originalConfiguration.setSubmittedByUserId(ActorContext.currentUserId());
        originalConfiguration.setUpdatedAt(LocalDateTime.now());
        billingConfigurationRepository.save(originalConfiguration);

        log.info("Renewal created, pending approval. New configuration ID: {}, Renewed from: {}",
                saved.getRecurringConfigurationId(), recurringConfigurationId);

        return mapToResponse(saved);
    }

    // Read-only transaction so the persistence context stays open while
    // mapToResponse walks the lazy billingFrequency / renewalBillingFrequency
    // associations — without it the mapping hits a detached proxy.
    @Override
    @Transactional(readOnly = true)
    public List<RecurringBillingResponseDto> getRenewalHistory(
            UUID recurringConfigurationId) {

        BillingRecurringConfiguration recurring =
                billingRecurringRepository.findById(recurringConfigurationId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Recurring configuration not found."));

        return billingRecurringRepository.findByRenewedFrom(recurring)
                .stream()
                .map(this::mapToResponse)
                .toList();
    }

    /**
     * A term is renewed once, and the renewal term overlaps no active
     * recurring term of the same billing configuration - an overlapping
     * period would be billed by both terms. Checked before anything is
     * written; renew() is transactional, so a refusal leaves no partial state.
     */
    private void validateRenewalTerm(
            BillingRecurringConfiguration originalRecurring,
            BillingConfiguration configuration,
            LocalDate newEffectiveFrom,
            LocalDate newEffectiveTo) {

        billingRecurringRepository.findByRenewedFrom(originalRecurring).stream()
                .filter(renewal -> Boolean.TRUE.equals(renewal.getIsActive())
                        || renewal.getRenewalApprovalStatus() == ApprovalStatus.PENDING_APPROVAL)
                .findFirst()
                .ifPresent(renewal -> {
                    throw new GlobalExceptionHandler.ValidationException(
                            "Recurring configuration " + originalRecurring.getRecurringConfigurationId()
                                    + " has already been renewed (renewal "
                                    + renewal.getRecurringConfigurationId() + ", "
                                    + renewal.getRecurringStartDate() + " to " + renewal.getRecurringEndDate()
                                    + "); renew that configuration instead.");
                });

        List<BillingRecurringConfiguration> terms = new java.util.ArrayList<>(
                billingRecurringRepository.findAllByBillingConfigurationAndIsActiveTrue(configuration));
        terms.addAll(billingRecurringRepository.findByBillingConfigurationAndRenewalApprovalStatus(
                configuration, ApprovalStatus.PENDING_APPROVAL));
        for (BillingRecurringConfiguration term : terms) {
            LocalDate termStart = term.getRecurringStartDate() != null
                    ? term.getRecurringStartDate() : configuration.getEffectiveFrom();
            LocalDate termEnd = term.getRecurringEndDate() != null
                    ? term.getRecurringEndDate() : configuration.getEffectiveTo();
            if (termStart != null && termEnd != null
                    && !newEffectiveFrom.isAfter(termEnd) && !newEffectiveTo.isBefore(termStart)) {
                throw new GlobalExceptionHandler.ValidationException(
                        "The renewal term " + newEffectiveFrom + " to " + newEffectiveTo
                                + " overlaps the recurring term " + termStart + " to " + termEnd
                                + "; a renewal must start after the term it renews ends.");
            }
        }
    }

    private void validateRenewalEligibility(
            BillingRecurringConfiguration recurring,
            BillingConfiguration configuration) {

        // Only standalone product/service configurations can be renewed
        if (configuration.getBillingContext() != BillingContext.PRODUCT_SERVICE) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only standalone product/service recurring configurations can be renewed.");
        }

        // Only an approved configuration is renewed: a configuration already awaiting
        // approval (an edit or another renewal) must be decided first.
        if (configuration.getApprovalStatus() != ApprovalStatus.APPROVED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only an approved billing configuration can be renewed. Current status: "
                            + configuration.getApprovalStatus() + ".");
        }

        // Configuration must be active
        if (!Boolean.TRUE.equals(recurring.getIsActive())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only active recurring configurations can be renewed.");
        }

        // Optional: Check if period has expired
        LocalDate endDate = recurring.getRecurringEndDate();
        if (endDate != null && endDate.isAfter(LocalDate.now())) {
            log.warn("Renewing a configuration that has not yet expired. End date: {}", endDate);
            // Allow renewal even if not expired (user choice)
        }
    }

    private void validateRenewalRequest(RenewalRequestDto request) {
        if (request.getEffectiveFrom() == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From is required for renewal.");
        }

        if (request.getEffectiveTo() == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective To is required for renewal.");
        }

        if (request.getEffectiveFrom().isAfter(request.getEffectiveTo())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Effective From cannot be after Effective To.");
        }
    }
}
