package com.AccountReceivableManagement.service_Imple.tax_calculation;

import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationResponseDto;
import com.AccountReceivableManagement.dto.tax_calculation.TaxCalculationComponentResponseDto;
import com.AccountReceivableManagement.dto.tax_calculation.TaxCalculationResponseDto;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxConfigurationComponent;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculationComponent;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxApplicabilityType;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxCalculationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.TaxConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.TaxRegionMasterRepository;
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationService;
import com.AccountReceivableManagement.service_interface.tax_calculation.TaxCalculationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Computes tax for an already-acquired {@link BillingSnapshot} and persists
 * the result as a {@link TaxCalculation}. Consumes the existing commercial
 * result rather than recalculating it: {@code BillingSnapshot.totalAmount}
 * (subtotal + expenseAmount) is copied as the taxable amount and is never
 * modified here. Tax applicability is configuration-driven off the
 * Phase 1 {@link TaxConfiguration} resolved for the snapshot's own
 * {@code taxRegionId} and {@code billingPeriodStart} — no state/location
 * comparison logic is introduced.
 */
@Service
@RequiredArgsConstructor
@Transactional
@Slf4j
public class TaxCalculationServiceImpl implements TaxCalculationService {

    private static final BigDecimal ONE_HUNDRED =
            BigDecimal.valueOf(100);

    private static final int MONEY_SCALE = 2;

    private final TaxCalculationRepository taxCalculationRepository;

    private final BillingSnapshotRepository billingSnapshotRepository;

    private final BillingScheduleRepository billingScheduleRepository;

    private final TaxConfigurationRepository taxConfigurationRepository;

    private final TaxRegionMasterRepository taxRegionMasterRepository;

    private final BillingConfigurationRepository billingConfigurationRepository;

    /** Financial checks shared with invoicing and automatic billing (requireOccurrenceBillable). */
    private final com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl
            billingOccurrenceService;

    /** Reads the workspace's pipeline - both billing types - as flat rows. */
    private final com.AccountReceivableManagement.repo.tax_calculation.TaxPipelineQueryRepository
            taxPipelineQueryRepository;

    /** Filters, orders, pages and summarises those rows. */
    private final TaxPipelineAssembler taxPipelineAssembler;

//    private final BillingConfigurationService billingConfigurationService;

    /**
     * GST determination (state-level place of supply, LUT, SAC rates). Setter-injected so existing constructions of
     * this service keep compiling; it is always present in the application. A GST tax configuration is never
     * calculated without it (see {@link #gstFor}); other regimes keep the jurisdiction comparison.
     */
    private com.AccountReceivableManagement.service_Imple.tax_compliance.GstDeterminationService gstDeterminationService;

    private com.AccountReceivableManagement.config.properties.TaxComplianceProperties taxComplianceProperties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setGstDeterminationService(
            com.AccountReceivableManagement.service_Imple.tax_compliance.GstDeterminationService gstDeterminationService,
            com.AccountReceivableManagement.config.properties.TaxComplianceProperties taxComplianceProperties) {
        this.gstDeterminationService = gstDeterminationService;
        this.taxComplianceProperties = taxComplianceProperties;
    }

    /**
     * The GST determination of a supply taxed under a GST configuration: supplier = the approved default company
     * registration, place of supply = the customer's approved tax profile, both in force on the supply date. It decides
     * intra-state (CGST + SGST) versus inter-state / export / SEZ (IGST) and supplies the SAC rates (zero under a valid
     * LUT). A GST configuration without that context is refused with the missing record named - the split between
     * CGST + SGST and IGST is never guessed. Empty only for a non-GST configuration, which keeps the jurisdiction
     * comparison.
     */
    private Optional<com.AccountReceivableManagement.service_Imple.tax_compliance.GstDetermination> gstFor(
            TaxConfiguration configuration, UUID clientId, String projectSacCode, java.time.LocalDate supplyDate) {
        if (!isGstConfiguration(configuration)) {
            return Optional.empty();
        }
        if (gstDeterminationService == null || taxComplianceProperties == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "GST cannot be determined: the GST determination service is not available.");
        }
        // The project-level SAC chosen at billing setup comes first; the service falls back to the defaults.
        return Optional.of(gstDeterminationService.determineForSupply(clientId, supplyDate, projectSacCode, null));
    }

    /**
     * A tax configuration under the GST regime, or one whose components include a GST tax type (CGST, SGST, IGST or
     * cess, as configured): the intra/inter-state choice between its components is a GST place-of-supply decision.
     */
    private boolean isGstConfiguration(TaxConfiguration configuration) {
        if (configuration == null) {
            return false;
        }
        if ("GST".equalsIgnoreCase(trimmed(configuration.getTaxRegime()))
                || (configuration.getTaxRegimeMaster() != null
                && "GST".equalsIgnoreCase(trimmed(configuration.getTaxRegimeMaster().getTaxRegimeCode())))) {
            return true;
        }
        com.AccountReceivableManagement.config.properties.TaxComplianceProperties codes =
                taxComplianceProperties != null ? taxComplianceProperties
                        : new com.AccountReceivableManagement.config.properties.TaxComplianceProperties();
        java.util.Set<String> gstTypes = java.util.Set.of(
                codes.getCgstTaxTypeCode().toUpperCase(), codes.getSgstTaxTypeCode().toUpperCase(),
                codes.getIgstTaxTypeCode().toUpperCase(), codes.getCessTaxTypeCode().toUpperCase());
        return configuration.getComponents() != null && configuration.getComponents().stream()
                .anyMatch(c -> c.getTaxType() != null && c.getTaxType().getTaxTypeCode() != null
                        && gstTypes.contains(c.getTaxType().getTaxTypeCode().trim().toUpperCase()));
    }

    private static String trimmed(String value) {
        return value == null ? null : value.trim();
    }

    /**
     * Time of supply of an occurrence: its billing date, else the end of its billing period. Shared with
     * {@link TaxRecalculationRecoveryService}, which must re-determine GST on the same date as the calculation.
     */
    static java.time.LocalDate supplyDate(BillingSchedule schedule) {
        return schedule.getBillingDate() != null ? schedule.getBillingDate() : schedule.getPeriodEndDate();
    }

    /** Time of supply of a billing snapshot: the end of its billing period, else its start. */
    private static java.time.LocalDate supplyDate(BillingSnapshot snapshot) {
        return snapshot.getBillingPeriodEnd() != null ? snapshot.getBillingPeriodEnd() : snapshot.getBillingPeriodStart();
    }

    private BigDecimal effectiveRate(
            TaxConfigurationComponent component,
            Optional<com.AccountReceivableManagement.service_Imple.tax_compliance.GstDetermination> gst) {
        if (gst.isEmpty() || component.getTaxType() == null) {
            return component.getTaxRate();
        }
        return gst.get().rateFor(component.getTaxType().getTaxTypeCode(), taxComplianceProperties)
                .orElse(component.getTaxRate());
    }

    @Override
    public TaxCalculationResponseDto calculateTax(
            UUID billingSnapshotId
    ) {

        BillingSnapshot snapshot =
                billingSnapshotRepository.findById(
                                billingSnapshotId
                        )
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Billing snapshot could not be found."
                                )
                        );

        if (taxCalculationRepository
                .existsByBillingSnapshotId(
                        billingSnapshotId
                )) {

            throw new GlobalExceptionHandler
                    .DuplicateResourceException(
                    "Tax calculation has already been completed for this billing snapshot."
            );
        }

        if (snapshot.getStatus()
                != BillingSnapshotStatus.READY_FOR_TAX) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Tax calculation cannot be started because this billing snapshot is not ready for tax calculation."
            );
        }

        if (snapshot.getTaxRegionId() == null) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Tax region is not configured for this billing snapshot."
            );
        }

        /*
         * Resolve the tax configuration using:
         *
         * Tax Region
         * +
         * Billing Period
         */
        List<TaxConfiguration> configurations =
                taxConfigurationRepository
                        .findApplicableConfigurations(
                                snapshot.getTaxRegionId(),
                                snapshot.getBillingPeriodStart()
                        );

        if (configurations.isEmpty()) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "No active tax configuration is available for the selected tax region and billing period."
            );
        }

        TaxConfiguration configuration =
                configurations.get(0);

        /*
         * Determine transaction relationship.
         */
        Optional<com.AccountReceivableManagement.service_Imple.tax_compliance.GstDetermination> gst =
                gstFor(configuration, snapshot.getClientId(),
                        !isGstConfiguration(configuration) || snapshot.getBillingConfigurationId() == null ? null
                        : billingConfigurationRepository.findById(snapshot.getBillingConfigurationId())
                        .map(BillingConfiguration::getSacCode).orElse(null),
                        supplyDate(snapshot));

        TaxApplicabilityType transactionApplicability =
                gst.map(com.AccountReceivableManagement.service_Imple.tax_compliance.GstDetermination::applicability)
                        .orElseGet(() -> resolveApplicability(snapshot));

        requireJurisdictionsWhenConfigurationNeedsThem(
                configuration, transactionApplicability, "billing snapshot");

        snapshot.setStatus(
                BillingSnapshotStatus.IN_TAX
        );

        BigDecimal taxableAmount =
                snapshot.getTotalAmount();

        if (taxableAmount == null) {
            taxableAmount = BigDecimal.ZERO;
        }

        TaxCalculation calculation =
                TaxCalculation.builder()
                        .billingSnapshotId(
                                snapshot.getId()
                        )
                        .taxRegionId(
                                snapshot.getTaxRegionId()
                        )
                        .currencyCode(
                                snapshot.getCurrencyCode()
                        )
                        .taxConfigurationId(
                                configuration
                                        .getTaxConfigurationId()
                        )
                        .taxableAmount(
                                taxableAmount
                        )
                        .status(
                                TaxCalculationStatus.CALCULATED
                        )
                        .calculatedAt(
                                LocalDateTime.now()
                        )
                        .build();

        BigDecimal totalTax =
                BigDecimal.ZERO;

        /*
         * Dynamically process all configured components.
         *
         * No CGST/SGST/IGST code exists here.
         */
        for (
                TaxConfigurationComponent configuredComponent
                : configuration.getComponents()
        ) {

            if (!Boolean.TRUE.equals(
                    configuredComponent.getIsActive()
            )) {
                continue;
            }

            if (!isApplicable(
                    configuredComponent,
                    transactionApplicability
            )) {
                continue;
            }

            BigDecimal appliedRate =
                    effectiveRate(configuredComponent, gst);

            BigDecimal taxAmount =
                    calculateComponent(
                            taxableAmount,
                            appliedRate
                    );

            TaxCalculationComponent calculatedComponent =
                    TaxCalculationComponent.builder()
                            .taxCalculation(calculation)
                            .taxTypeId(
                                    configuredComponent
                                            .getTaxType()
                                            .getTaxTypeId()
                            )
                            .taxTypeCode(
                                    configuredComponent
                                            .getTaxType()
                                            .getTaxTypeCode()
                            )
                            .taxTypeName(
                                    configuredComponent
                                            .getTaxType()
                                            .getTaxTypeName()
                            )
                            .appliedRate(
                                    appliedRate
                            )
                            .taxAmount(taxAmount)
                            .applicabilityType(
                                    configuredComponent
                                            .getApplicabilityType()
                            )
                            .build();

            calculation.getComponents()
                    .add(calculatedComponent);

            totalTax =
                    totalTax.add(taxAmount);
        }

        /*
         * No applicable component means the tax configuration or the
         * snapshot's jurisdictions are incomplete - not that tax is zero.
         * Fail with the missing prerequisite (as calculateTaxForSchedule
         * does) rather than completing the snapshot with a fabricated zero
         * tax that invoice generation would then copy. A configured 0% rate
         * still produces a component and is unaffected.
         */
        if (calculation.getComponents().isEmpty()) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    describeNoApplicableComponents(
                            configuration,
                            snapshot,
                            transactionApplicability
                    )
            );
        }

        calculation.setTotalTaxAmount(totalTax);

        calculation.setGrandTotal(
                taxableAmount.add(totalTax)
        );

        TaxCalculation saved;

        try {

            saved =
                    taxCalculationRepository.save(
                            calculation
                    );

            // Flushed so a concurrent duplicate on billing_snapshot_id is
            // reported here as DuplicateResourceException, not at commit.
            taxCalculationRepository.flush();

        } catch (DataIntegrityViolationException ex) {

            throw new GlobalExceptionHandler
                    .DuplicateResourceException(
                    "Tax calculation has already been completed for this billing snapshot."
            );
        }

        snapshot.setStatus(
                BillingSnapshotStatus.TAX_COMPLETED
        );

        billingSnapshotRepository.save(snapshot);

        BillingConfiguration snapshotBillingConfiguration =
                billingConfigurationRepository.findById(
                        snapshot.getBillingConfigurationId()
                ).orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException(
                                "Billing configuration could not be found."
                        )
                );

        BillingConfigurationResponseDto snapshotConfiguration =
                mapBillingConfigurationToResponse(snapshotBillingConfiguration);

        return mapToResponse(
                saved,
                snapshot,
                snapshotConfiguration
        );
    }

    /**
     * Idempotent form of {@link #calculateTax(UUID)} for callers that may
     * repeat the request: an existing CALCULATED tax calculation for the
     * snapshot is returned as-is - never recalculated, never duplicated;
     * otherwise tax is calculated through {@link #calculateTax(UUID)}.
     */
    @Override
    public TaxCalculationResponseDto findOrCalculateTax(
            UUID billingSnapshotId
    ) {

        Optional<TaxCalculation> existing =
                taxCalculationRepository.findByBillingSnapshotId(
                        billingSnapshotId
                );

        if (existing.isPresent()) {
            requireCalculated(existing.get(), "billing snapshot");
            return getTaxCalculationBySnapshotId(billingSnapshotId);
        }

        return calculateTax(billingSnapshotId);
    }

    /**
     * Idempotent form of {@link #calculateTaxForSchedule(UUID)} - see
     * {@link #findOrCalculateTax(UUID)}.
     */
    @Override
    public TaxCalculationResponseDto findOrCalculateTaxForSchedule(
            UUID billingScheduleId
    ) {

        Optional<TaxCalculation> existing =
                taxCalculationRepository.findByBillingScheduleId(
                        billingScheduleId
                );

        if (existing.isPresent()) {
            requireCalculated(existing.get(), "billing occurrence");
            return getTaxCalculationByScheduleId(billingScheduleId);
        }

        return calculateTaxForSchedule(billingScheduleId);
    }

    /**
     * An existing tax calculation that did not complete is not reused - it
     * is reported, since recalculating over it would need the existing
     * record to be resolved first.
     */
    private void requireCalculated(
            TaxCalculation calculation,
            String source
    ) {

        if (calculation.getStatus() != TaxCalculationStatus.CALCULATED) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    "A tax calculation already exists for this " + source
                            + " but has status " + calculation.getStatus()
                            + "; it cannot be reused."
            );
        }
    }

    @Override
    public TaxCalculationResponseDto calculateTaxForSchedule(
            UUID billingScheduleId
    ) {

        BillingSchedule schedule =
                billingScheduleRepository.findById(billingScheduleId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Billing schedule could not be found."
                                )
                        );

        if (taxCalculationRepository.existsByBillingScheduleId(billingScheduleId)) {
            throw new GlobalExceptionHandler
                    .DuplicateResourceException(
                    "Tax calculation has already been completed for this billing schedule."
            );
        }

        if (schedule.getPeriodStatus() != BillingPeriodStatus.TAX_PENDING) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Tax calculation cannot be started because this billing schedule is not in TAX_PENDING status."
            );
        }

        if (!Boolean.TRUE.equals(schedule.getIsActive())) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Tax calculation cannot be started because this billing schedule is inactive."
            );
        }

        // The same financial checks automatic billing applies: approved
        // configuration and the billing type's contract / payment-entry /
        // term rules - so the manual endpoint cannot tax what automation refuses.
        billingOccurrenceService.requireOccurrenceBillable(billingScheduleId);

        // Never taxed as zero: a missing or negative amount would otherwise
        // flow on into a zero-value (or negative) invoice.
        BigDecimal taxableAmount = schedule.getBillingAmount();
        if (taxableAmount == null || taxableAmount.signum() < 0) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Tax calculation cannot be started because this billing schedule has no valid billing amount."
            );
        }

        BillingConfiguration configuration = schedule.getBillingConfiguration();
        if (configuration == null) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Billing configuration is not associated with this billing schedule."
            );
        }

        if (configuration.getTaxRegion() == null) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Tax region is not configured for this billing configuration."
            );
        }

        List<TaxConfiguration> configurations =
                taxConfigurationRepository
                        .findApplicableConfigurations(
                                configuration.getTaxRegion().getTaxRegionId(),
                                schedule.getPeriodStartDate()
                        );

        if (configurations.isEmpty()) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    "No active tax configuration is available for the selected tax region and billing period."
            );
        }

        TaxConfiguration taxConfiguration = configurations.get(0);

        Optional<com.AccountReceivableManagement.service_Imple.tax_compliance.GstDetermination> gst =
                gstFor(taxConfiguration,
                        configuration.getClient() != null ? configuration.getClient().getClientId() : null,
                        configuration.getSacCode(), supplyDate(schedule));

        TaxApplicabilityType transactionApplicability = gst
                .map(com.AccountReceivableManagement.service_Imple.tax_compliance.GstDetermination::applicability)
                .orElseGet(() -> resolveApplicabilityForSchedule(schedule, configuration));

        requireJurisdictionsWhenConfigurationNeedsThem(
                taxConfiguration, transactionApplicability, "billing schedule");

        TaxCalculation calculation =
                TaxCalculation.builder()
                        .billingScheduleId(
                                schedule.getBillingScheduleId()
                        )
                        .taxRegionId(
                                configuration.getTaxRegion().getTaxRegionId()
                        )
                        .currencyCode(
                                configuration.getCurrency() != null
                                        ? configuration.getCurrency().getCurrencyCode()
                                        : null
                        )
                        .taxConfigurationId(
                                taxConfiguration.getTaxConfigurationId()
                        )
                        .taxableAmount(
                                taxableAmount
                        )
                        .status(
                                TaxCalculationStatus.CALCULATED
                        )
                        .calculatedAt(
                                LocalDateTime.now()
                        )
                        .build();

        BigDecimal totalTax = BigDecimal.ZERO;

        log.debug("Tax Calculation Diagnostics for BillingSchedule: {}", billingScheduleId);
        log.debug("Tax Configuration ID: {}", taxConfiguration.getTaxConfigurationId());
        log.debug("Tax Configuration Components Size: {}", taxConfiguration.getComponents().size());
        log.info("Transaction Applicability: {}", transactionApplicability);

        for (TaxConfigurationComponent configuredComponent
                : taxConfiguration.getComponents()) {

            boolean isActive = Boolean.TRUE.equals(configuredComponent.getIsActive());
            boolean applicable = isActive && isApplicable(
                    configuredComponent,
                    transactionApplicability
            );

            log.debug("Component: {} | active={} | rate={} | applicability={} | applicable={}",
                    configuredComponent.getTaxType() != null ? configuredComponent.getTaxType().getTaxTypeCode() : "NULL",
                    isActive,
                    configuredComponent.getTaxRate(),
                    configuredComponent.getApplicabilityType(),
                    applicable
            );

            if (!isActive) {
                continue;
            }

            if (!applicable) {
                continue;
            }

            BigDecimal appliedRate = effectiveRate(configuredComponent, gst);

            BigDecimal taxAmount =
                    calculateComponent(
                            taxableAmount,
                            appliedRate
                    );

            TaxCalculationComponent calculatedComponent =
                    TaxCalculationComponent.builder()
                            .taxCalculation(calculation)
                            .taxTypeId(
                                    configuredComponent
                                            .getTaxType()
                                            .getTaxTypeId()
                            )
                            .taxTypeCode(
                                    configuredComponent
                                            .getTaxType()
                                            .getTaxTypeCode()
                            )
                            .taxTypeName(
                                    configuredComponent
                                            .getTaxType()
                                            .getTaxTypeName()
                            )
                            .appliedRate(
                                    appliedRate
                            )
                            .taxAmount(taxAmount)
                            .applicabilityType(
                                    configuredComponent
                                            .getApplicabilityType()
                            )
                            .build();

            calculation.getComponents().add(calculatedComponent);
            totalTax = totalTax.add(taxAmount);
        }

        calculation.setTotalTaxAmount(totalTax);
        calculation.setGrandTotal(taxableAmount.add(totalTax));

        if (calculation.getComponents().isEmpty()) {
            if (taxConfiguration.getComponents().isEmpty()) {
                throw new GlobalExceptionHandler
                        .ValidationException(
                        "No active tax components are configured for the selected Tax Configuration."
                );
            } else {
                throw new GlobalExceptionHandler
                        .ValidationException(
                        "Unable to determine applicable tax components because source and destination jurisdictions are not available."
                );
            }
        }

        TaxCalculation saved;

        try {
            saved = taxCalculationRepository.save(calculation);

            // Flushed so a concurrent duplicate on billing_schedule_id is
            // reported here as DuplicateResourceException, not at commit.
            taxCalculationRepository.flush();
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler
                    .DuplicateResourceException(
                    "Tax calculation has already been completed for this billing schedule."
            );
        }

        schedule.setPeriodStatus(BillingPeriodStatus.TAX_CALCULATED);
        schedule.setTaxStatus(BillingPeriodStatus.TAX_CALCULATED);
        billingScheduleRepository.save(schedule);

        BillingConfiguration billingConfiguration =
                billingConfigurationRepository.findById(
                        configuration.getBillingConfigurationId()
                ).orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException(
                                "Billing configuration could not be found."
                        )
                );

        BillingConfigurationResponseDto configurationDto =
                mapBillingConfigurationToResponse(billingConfiguration);

        return mapToResponseForSchedule(
                saved,
                schedule,
                configurationDto
        );
    }

    @Override
    @Transactional(readOnly = true)
    public TaxCalculationResponseDto
    getTaxCalculationBySnapshotId(
            UUID billingSnapshotId
    ) {

        BillingSnapshot snapshot =
                billingSnapshotRepository.findById(
                                billingSnapshotId
                        )
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Billing snapshot could not be found."
                                )
                        );

        TaxCalculation calculation =
                taxCalculationRepository
                        .findByBillingSnapshotId(
                                billingSnapshotId
                        )
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "No tax calculation has been completed for this billing snapshot."
                                )
                        );

        BillingConfiguration billingConfiguration =
                billingConfigurationRepository.findById(
                        snapshot.getBillingConfigurationId()
                ).orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException(
                                "Billing configuration could not be found."
                        )
                );

        BillingConfigurationResponseDto configuration =
                mapBillingConfigurationToResponse(billingConfiguration);

        return mapToResponse(
                calculation,
                snapshot,
                configuration
        );
    }

    /**
     * Determines the transaction relationship from the
     * snapshot's source and destination jurisdictions.
     * Used only for non-GST tax configurations; GST is decided by {@link #gstFor}.
     */
    private TaxApplicabilityType resolveApplicability(
            BillingSnapshot snapshot
    ) {

        String source =
                normalize(
                        snapshot
                                .getSourceTaxJurisdictionCode()
                );

        String destination =
                normalize(
                        snapshot
                                .getDestinationTaxJurisdictionCode()
                );

        /*
         * If no jurisdiction comparison is required/available,
         * ALL is used.
         */
        if (source == null || destination == null) {

            return TaxApplicabilityType.ALL;
        }

        if (source.equalsIgnoreCase(destination)) {

            return TaxApplicabilityType.SAME_JURISDICTION;
        }

        return TaxApplicabilityType.DIFFERENT_JURISDICTION;
    }

    /**
     * Determines the transaction relationship for Fixed Price/Recurring billing.
     * Uses the same business logic as T&M BillingSnapshot:
     * - Source jurisdiction: BillingConfiguration.taxRegion.taxRegionCode (seller's country code)
     * - Destination jurisdiction: Resolve project location to TaxRegion, then use taxRegionCode
     *
     * This ensures we compare country codes (e.g., "IN" == "IN") rather than comparing
     * a code with a location name (e.g., "IN" vs "India").
     * Used only for non-GST tax configurations; GST is decided by {@link #gstFor}.
     */
    private TaxApplicabilityType resolveApplicabilityForSchedule(
            BillingSchedule schedule,
            BillingConfiguration configuration
    ) {

        String source = null;
        String destination = null;

        // Source jurisdiction: Seller's location (from TaxRegion code)
        if (configuration.getTaxRegion() != null) {
            source = normalize(configuration.getTaxRegion().getTaxRegionCode());
        }

        // Destination jurisdiction: Resolve project location to TaxRegion, then get its code
        if (configuration.getProject() != null && configuration.getProject().getPrimaryLocation() != null) {
            String projectLocationName = normalize(configuration.getProject().getPrimaryLocation());
            destination = taxRegionMasterRepository.findByTaxRegionNameIgnoreCase(projectLocationName)
                    .map(taxRegion -> normalize(taxRegion.getTaxRegionCode()))
                    .orElse(null);
        }

        log.debug("Jurisdiction Resolution for Schedule {}: source (TaxRegion code)={}, destination (resolved from Project Location)={}",
                schedule.getBillingScheduleId(), source, destination);

        /*
         * If no jurisdiction comparison is required/available,
         * ALL is used.
         */
        if (source == null || destination == null) {
            log.warn("Cannot determine source/destination jurisdictions for schedule {}. Source: {}, Destination: {}. Using ALL applicability.",
                    schedule.getBillingScheduleId(), source, destination);
            return TaxApplicabilityType.ALL;
        }

        if (source.equalsIgnoreCase(destination)) {
            log.debug("Jurisdictions are SAME: {} == {}", source, destination);
            return TaxApplicabilityType.SAME_JURISDICTION;
        }

        log.debug("Jurisdictions are DIFFERENT: {} != {}", source, destination);
        return TaxApplicabilityType.DIFFERENT_JURISDICTION;
    }


    /**
     * Names the exact missing prerequisite when no configured tax component
     * applies to a billing snapshot's transaction.
     */
    private String describeNoApplicableComponents(
            TaxConfiguration configuration,
            BillingSnapshot snapshot,
            TaxApplicabilityType transactionApplicability
    ) {

        List<TaxApplicabilityType> activeApplicabilities =
                configuration.getComponents()
                        .stream()
                        .filter(component ->
                                Boolean.TRUE.equals(component.getIsActive()))
                        .map(TaxConfigurationComponent::getApplicabilityType)
                        .distinct()
                        .toList();

        if (activeApplicabilities.isEmpty()) {
            return "No active tax components are configured for the selected Tax Configuration.";
        }

        if (transactionApplicability == TaxApplicabilityType.ALL) {
            return "Unable to determine applicable tax components because source and destination "
                    + "jurisdictions are not available for this billing snapshot.";
        }

        return "No active tax component in the selected Tax Configuration applies to this billing snapshot: "
                + "the transaction is " + transactionApplicability
                + " (source jurisdiction " + normalize(snapshot.getSourceTaxJurisdictionCode())
                + ", destination jurisdiction " + normalize(snapshot.getDestinationTaxJurisdictionCode())
                + ") but active components are configured only for " + activeApplicabilities + ".";
    }

    /**
     * G-12: {@code ALL} is the transaction applicability only when the source
     * or destination jurisdiction could not be determined. If the Tax
     * Configuration has active jurisdiction-specific components (e.g.
     * CGST/SGST vs IGST), taxing with only its {@code ALL} components would
     * silently under-tax - so the calculation fails with the missing
     * prerequisite instead. A configuration made only of {@code ALL}
     * components needs no jurisdictions and is unaffected; one without any
     * {@code ALL} component already fails (no applicable component).
     */
    private void requireJurisdictionsWhenConfigurationNeedsThem(
            TaxConfiguration taxConfiguration,
            TaxApplicabilityType transactionApplicability,
            String record
    ) {

        if (transactionApplicability != TaxApplicabilityType.ALL) {
            return;
        }

        List<TaxApplicabilityType> jurisdictionSpecific =
                taxConfiguration.getComponents()
                        .stream()
                        .filter(component ->
                                Boolean.TRUE.equals(component.getIsActive()))
                        .map(TaxConfigurationComponent::getApplicabilityType)
                        .filter(type -> type != null && type != TaxApplicabilityType.ALL)
                        .distinct()
                        .toList();

        boolean hasJurisdictionIndependent =
                taxConfiguration.getComponents()
                        .stream()
                        .anyMatch(component ->
                                Boolean.TRUE.equals(component.getIsActive())
                                        && component.getApplicabilityType() == TaxApplicabilityType.ALL);

        if (hasJurisdictionIndependent && !jurisdictionSpecific.isEmpty()) {
            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Tax cannot be calculated for this " + record
                            + ": its source and destination tax jurisdictions could not be determined, "
                            + "but the Tax Configuration has jurisdiction-specific components ("
                            + jurisdictionSpecific + "). Set the tax region and the project location "
                            + "to a known tax region, then calculate tax again."
            );
        }
    }

    private boolean isApplicable(
            TaxConfigurationComponent component,
            TaxApplicabilityType transactionApplicability
    ) {

        TaxApplicabilityType configured =
                component.getApplicabilityType();

        if (configured ==
                TaxApplicabilityType.ALL) {

            return true;
        }

        return configured ==
                transactionApplicability;
    }

    private BigDecimal calculateComponent(
            BigDecimal taxableAmount,
            BigDecimal rate
    ) {

        return taxableAmount
                .multiply(rate)
                .divide(
                        ONE_HUNDRED,
                        MONEY_SCALE,
                        RoundingMode.HALF_UP
                );
    }

    private String normalize(String value) {

        if (value == null) {
            return null;
        }

        String normalized =
                value.trim();

        return normalized.isEmpty()
                ? null
                : normalized.toUpperCase();
    }

    private TaxCalculationResponseDto mapToResponse(
            TaxCalculation calculation,
            BillingSnapshot snapshot,
            BillingConfigurationResponseDto configuration
    ) {

        List<TaxCalculationComponentResponseDto>
                components =
                calculation.getComponents()
                        .stream()
                        .map(component ->
                                TaxCalculationComponentResponseDto
                                        .builder()
                                        .taxCalculationComponentId(
                                                component
                                                        .getTaxCalculationComponentId()
                                        )
                                        .taxTypeId(
                                                component
                                                        .getTaxTypeId()
                                        )
                                        .taxTypeCode(
                                                component
                                                        .getTaxTypeCode()
                                        )
                                        .taxTypeName(
                                                component
                                                        .getTaxTypeName()
                                        )
                                        .appliedRate(
                                                component
                                                        .getAppliedRate()
                                        )
                                        .taxAmount(
                                                component
                                                        .getTaxAmount()
                                        )
                                        .applicabilityType(
                                                component
                                                        .getApplicabilityType()
                                        )
                                        .build()
                        )
                        .toList();

        return TaxCalculationResponseDto.builder()
                .taxCalculationId(
                        calculation.getTaxCalculationId()
                )
                .billingSnapshotId(
                        calculation.getBillingSnapshotId()
                )
                .snapshotNumber(
                        snapshot.getSnapshotNumber()
                )
                .projectName(
                        configuration.getProjectName()
                )
                .clientName(
                        configuration.getClientName()
                )
                .billingPeriodStart(
                        snapshot.getBillingPeriodStart()
                )
                .billingPeriodEnd(
                        snapshot.getBillingPeriodEnd()
                )
                .projectStartDate(
                        configuration.getProjectStartDate()
                )
                .projectEndDate(
                        configuration.getProjectEndDate()
                )
                .currencyCode(
                        configuration.getCurrencyCode()
                )
                .snapshotStatus(
                        snapshot.getStatus()
                )
                .taxRegionName(
                        configuration.getTaxRegionName()
                )
                .taxRegionCode(
                        configuration.getTaxRegionCode()
                )
                .taxRegionId(
                        calculation.getTaxRegionId()
                )
                .taxConfigurationId(
                        calculation
                                .getTaxConfigurationId()
                )
                .taxableAmount(
                        calculation.getTaxableAmount()
                )
                .components(components)
                .totalTaxAmount(
                        calculation.getTotalTaxAmount()
                )
                .grandTotal(
                        calculation.getGrandTotal()
                )
                .status(
                        calculation.getStatus()
                )
                .calculatedAt(
                        calculation.getCalculatedAt()
                )
                .build();
    }

    private TaxCalculationResponseDto mapToResponseForSchedule(
            TaxCalculation calculation,
            BillingSchedule schedule,
            BillingConfigurationResponseDto configuration
    ) {

        List<TaxCalculationComponentResponseDto>
                components =
                calculation.getComponents()
                        .stream()
                        .map(component ->
                                TaxCalculationComponentResponseDto
                                        .builder()
                                        .taxCalculationComponentId(
                                                component
                                                        .getTaxCalculationComponentId()
                                        )
                                        .taxTypeId(
                                                component
                                                        .getTaxTypeId()
                                        )
                                        .taxTypeCode(
                                                component
                                                        .getTaxTypeCode()
                                        )
                                        .taxTypeName(
                                                component
                                                        .getTaxTypeName()
                                        )
                                        .appliedRate(
                                                component
                                                        .getAppliedRate()
                                        )
                                        .taxAmount(
                                                component
                                                        .getTaxAmount()
                                        )
                                        .applicabilityType(
                                                component
                                                        .getApplicabilityType()
                                        )
                                        .build()
                        )
                        .toList();

        return TaxCalculationResponseDto.builder()
                .taxCalculationId(
                        calculation.getTaxCalculationId()
                )
                .billingSnapshotId(null)
                .billingScheduleId(
                        calculation.getBillingScheduleId()
                )
                .snapshotNumber(null)
                .projectName(
                        configuration.getProjectName()
                )
                .clientName(
                        configuration.getClientName()
                )
                .billingPeriodStart(
                        schedule.getPeriodStartDate()
                )
                .billingPeriodEnd(
                        schedule.getPeriodEndDate()
                )
                .projectStartDate(
                        configuration.getProjectStartDate()
                )
                .projectEndDate(
                        configuration.getProjectEndDate()
                )
                .currencyCode(
                        configuration.getCurrencyCode()
                )
                .snapshotStatus(null)
                .taxRegionName(
                        configuration.getTaxRegionName()
                )
                .taxRegionCode(
                        configuration.getTaxRegionCode()
                )
                .taxRegionId(
                        calculation.getTaxRegionId()
                )
                .taxConfigurationId(
                        calculation
                                .getTaxConfigurationId()
                )
                .taxableAmount(
                        calculation.getTaxableAmount()
                )
                .components(components)
                .totalTaxAmount(
                        calculation.getTotalTaxAmount()
                )
                .grandTotal(
                        calculation.getGrandTotal()
                )
                .status(
                        calculation.getStatus()
                )
                .calculatedAt(
                        calculation.getCalculatedAt()
                )
                .build();
    }

    private BillingConfigurationResponseDto mapBillingConfigurationToResponse(
            BillingConfiguration configuration) {

        if (configuration == null) {
            throw new GlobalExceptionHandler.ResourceNotFoundException(
                    "Billing configuration could not be found."
            );
        }

        return BillingConfigurationResponseDto.builder()

                .billingConfigurationId(
                        configuration.getBillingConfigurationId()
                )

                .clientId(
                        configuration.getClient() != null
                                ? configuration.getClient().getClientId()
                                : null
                )

                .clientName(
                        configuration.getClient() != null
                                ? configuration.getClient().getClientName()
                                : null
                )

                .projectId(
                        configuration.getProject() != null
                                ? configuration.getProject().getPmsProjectId()
                                : null
                )

                .projectName(
                        configuration.getProject() != null
                                ? configuration.getProject().getProjectName()
                                : null
                )

                .projectStartDate(
                        configuration.getProject() != null
                                ? configuration.getProject().getStartDate()
                                : null
                )

                .projectEndDate(
                        configuration.getProject() != null
                                ? configuration.getProject().getEndDate()
                                : null
                )

                .billingTypeId(
                        configuration.getBillingType() != null
                                ? configuration.getBillingType().getBillingTypeId()
                                : null
                )

                .billingTypeName(
                        configuration.getBillingType() != null
                                ? configuration.getBillingType().getBillingTypeName()
                                : null
                )

                .currencyId(
                        configuration.getCurrency() != null
                                ? configuration.getCurrency().getCurrencyId()
                                : null
                )

                .currencyCode(
                        configuration.getCurrency() != null
                                ? configuration.getCurrency().getCurrencyCode()
                                : null
                )

                .paymentTermId(
                        configuration.getPaymentTerm() != null
                                ? configuration.getPaymentTerm().getPaymentTermId()
                                : null
                )

                .paymentTermName(
                        configuration.getPaymentTerm() != null
                                ? configuration.getPaymentTerm().getPaymentTermName()
                                : null
                )

                .billingFrequencyId(
                        configuration.getBillingFrequency() != null
                                ? configuration.getBillingFrequency().getBillingFrequencyId()
                                : null
                )

                .billingFrequencyName(
                        configuration.getBillingFrequency() != null
                                ? configuration.getBillingFrequency().getBillingFrequencyName()
                                : null
                )

                .taxRegionId(
                        configuration.getTaxRegion() != null
                                ? configuration.getTaxRegion().getTaxRegionId()
                                : null
                )

                .taxRegionName(
                        configuration.getTaxRegion() != null
                                ? configuration.getTaxRegion().getTaxRegionName()
                                : null
                )

                .taxRegionCode(
                        configuration.getTaxRegion() != null
                                ? configuration.getTaxRegion().getTaxRegionCode()
                                : null
                )

                .expenseBillingEligible(
                        configuration.getExpenseBillingEligible()
                )

//                .status(
//                        configuration.getBillingStatus()
//                )

                .effectiveFrom(
                        configuration.getEffectiveFrom()
                )

                .effectiveTo(
                        configuration.getEffectiveTo()
                )

//                .isActive(
//                        configuration.getBillingStatus()
//                                == BillingConfigurationStatus.ACTIVE
//
//                )

                .rejectionReason(
                        configuration.getRejectionReason()
                )

                .pricingModel(
                        configuration.getPricingModel()
                )

                .invoiceGenerationType(
                        configuration.getInvoiceGenerationType()
                )

                .hourlyRate(
                        configuration.getHourlyRate()
                )

                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public TaxCalculationResponseDto getTaxCalculationByScheduleId(
            UUID billingScheduleId) {

        BillingSchedule schedule =
                billingScheduleRepository.findById(billingScheduleId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Billing schedule could not be found."
                                )
                        );

        TaxCalculation calculation =
                taxCalculationRepository
                        .findByBillingScheduleId(billingScheduleId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "No tax calculation has been completed for this billing schedule."
                                )
                        );

        BillingConfiguration billingConfiguration =
                billingConfigurationRepository.findById(
                        schedule.getBillingConfiguration()
                                .getBillingConfigurationId()
                ).orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException(
                                "Billing configuration could not be found."
                        )
                );

        BillingConfigurationResponseDto configuration =
                mapBillingConfigurationToResponse(billingConfiguration);

        return mapToResponseForSchedule(
                calculation,
                schedule,
                configuration
        );
    }

    /**
     * Billing snapshot statuses that belong in the Tax Calculation workspace: a
     * snapshot still being assembled ({@code IN_PROGRESS}) has nothing to tax
     * yet, and a cancelled one is out of the pipeline for good.
     */
    private static final java.util.Set<
            com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus>
            TAX_PIPELINE_SNAPSHOT_STATUSES = java.util.EnumSet.of(
            com.AccountReceivableManagement.entity_enums.billing_data_acquisition
                    .BillingSnapshotStatus.READY_FOR_TAX,
            com.AccountReceivableManagement.entity_enums.billing_data_acquisition
                    .BillingSnapshotStatus.IN_TAX,
            com.AccountReceivableManagement.entity_enums.billing_data_acquisition
                    .BillingSnapshotStatus.TAX_COMPLETED,
            com.AccountReceivableManagement.entity_enums.billing_data_acquisition
                    .BillingSnapshotStatus.INVOICED);

    @Override
    @Transactional(readOnly = true)
    public java.util.List<com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineSnapshotDto>
    getSnapshotTaxPipeline(UUID billingSnapshotId) {

        return billingSnapshotRepository.findTaxPipeline(
                TAX_PIPELINE_SNAPSHOT_STATUSES, billingSnapshotId);
    }

    @Override
    @Transactional(readOnly = true)
    public com.AccountReceivableManagement.dto.tax_calculation.TaxPipelinePageDto getTaxPipeline(
            com.AccountReceivableManagement.dto.tax_calculation.TaxPipelineFilter filter, int page, int size) {

        return taxPipelineAssembler.assemble(
                taxPipelineQueryRepository.findPipelineRows(),
                filter,
                page,
                size,
                java.time.LocalDate.now());
    }

}
