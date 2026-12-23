package com.AccountReceivableManagement.controller.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.BillingOccurrenceResponseDto;
import com.AccountReceivableManagement.dto.centralizeddto.ApiResponse;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceResponseDto;
import com.AccountReceivableManagement.dto.tax_calculation.TaxCalculationResponseDto;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingRecurringConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingOccurrenceView;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingRecurringConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationService;
import com.AccountReceivableManagement.service_interface.invoice_generation.InvoiceService;
import com.AccountReceivableManagement.service_interface.tax_calculation.TaxCalculationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ExecutiveOnly;

@RestController
@RequestMapping("/api/billing-occurrences")
@RequiredArgsConstructor
public class BillingOccurrenceController {

    private final BillingScheduleRepository billingScheduleRepository;
    private final BillingConfigurationRepository billingConfigurationRepository;
    private final BillingRecurringConfigurationRepository billingRecurringConfigurationRepository;
    private final TaxCalculationRepository taxCalculationRepository;
    private final BillingConfigurationService billingConfigurationService;
    private final TaxCalculationService taxCalculationService;
        private final InvoiceService invoiceService;
    private final com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl billingOccurrenceService;

    @AnyFinanceRole
    @GetMapping("/{occurrenceId}")
    public ResponseEntity<BillingOccurrenceResponseDto> getOccurrence(
            @PathVariable UUID occurrenceId) {

        BillingSchedule schedule = billingScheduleRepository.findById(occurrenceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing occurrence not found"));

        return ResponseEntity.ok(mapToResponse(schedule));
    }

    /**
     * The occurrence listing.
     *
     * <p>{@code periodStatus} may be repeated ({@code ?periodStatus=SCHEDULED&periodStatus=TAX_PENDING}):
     * a caller that wants several statuses - the Tax Calculation workspace wants
     * three - gets them in one request instead of one request per status, and the
     * rows come back with their configuration already loaded.</p>
     */
    @ExecutiveOnly
    @GetMapping
    public ResponseEntity<List<BillingOccurrenceResponseDto>> getOccurrences(
            @RequestParam(required = false) UUID billingConfigurationId,
            @RequestParam(required = false) UUID recurringConfigurationId,
            @RequestParam(name = "periodStatus", required = false) List<BillingPeriodStatus> periodStatuses,
            @RequestParam(required = false) BillingPeriodStatus taxStatus,
            @RequestParam(required = false) LocalDate billingDateBefore,
            @RequestParam(required = false) LocalDate billingDateAfter,
            @RequestParam(required = false) BillingOccurrenceView view) {

        // Several period statuses without any other narrowing filter: the one
        // query this endpoint exists to serve, answered from a single fetch-joined
        // read. Every other combination keeps its existing single-status path.
        if (periodStatuses != null && periodStatuses.size() > 1
                && billingConfigurationId == null && recurringConfigurationId == null
                && taxStatus == null) {

            List<BillingSchedule> matches = billingScheduleRepository
                    .findActiveByPeriodStatusInWithDisplayFields(new java.util.LinkedHashSet<>(periodStatuses));

            return ResponseEntity.ok(
                    mapToResponses(applyRemainingFilters(matches, billingDateBefore, billingDateAfter, taxStatus, view)));
        }

        BillingPeriodStatus periodStatus =
                periodStatuses == null || periodStatuses.isEmpty() ? null : periodStatuses.get(0);

        List<BillingSchedule> schedules;

        if (billingConfigurationId != null) {
            BillingConfiguration configuration = billingConfigurationRepository
                    .findById(billingConfigurationId)
                    .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                            "Billing configuration not found"));

            if (periodStatus != null && taxStatus != null) {
                schedules = billingScheduleRepository
                        .findByBillingConfigurationAndPeriodStatusAndTaxStatusAndIsActiveTrue(
                                configuration, periodStatus, taxStatus);
            } else if (periodStatus != null) {
                schedules = billingScheduleRepository.findByBillingConfigurationAndPeriodStatusAndIsActiveTrue(
                        configuration, periodStatus);
            } else if (taxStatus != null) {
                schedules = billingScheduleRepository.findByBillingConfigurationAndTaxStatusAndIsActiveTrue(
                        configuration, taxStatus);
            } else {
                schedules = billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(
                        configuration);
            }
        } else if (recurringConfigurationId != null) {
            BillingRecurringConfiguration recurring = billingRecurringConfigurationRepository
                    .findById(recurringConfigurationId)
                    .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                            "Recurring configuration not found"));

            if (periodStatus != null && taxStatus != null) {
                schedules = billingScheduleRepository
                        .findByRecurringConfigurationAndPeriodStatusAndTaxStatusAndIsActiveTrue(
                                recurring, periodStatus, taxStatus);
            } else if (periodStatus != null) {
                schedules = billingScheduleRepository.findByRecurringConfigurationAndPeriodStatusAndIsActiveTrue(
                        recurring, periodStatus);
            } else if (taxStatus != null) {
                schedules = billingScheduleRepository.findByRecurringConfigurationAndTaxStatusAndIsActiveTrue(
                        recurring, taxStatus);
            } else {
                schedules = billingScheduleRepository.findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(
                        recurring);
            }
        } else if (periodStatus != null && taxStatus != null) {
            schedules = billingScheduleRepository.findByPeriodStatusAndTaxStatusAndIsActiveTrue(
                    periodStatus, taxStatus);
        } else if (periodStatus != null) {
            schedules = billingScheduleRepository.findByPeriodStatusAndIsActiveTrue(periodStatus);
        } else if (taxStatus != null && billingDateBefore != null) {
            schedules = billingScheduleRepository.findByBillingDateBeforeAndTaxStatusAndIsActiveTrue(
                    billingDateBefore, taxStatus);
        } else if (taxStatus != null) {
            schedules = billingScheduleRepository.findByTaxStatusAndIsActiveTrue(taxStatus);
        } else {
            throw new GlobalExceptionHandler.ValidationException(
                    "At least one filter parameter is required");
        }

        return ResponseEntity.ok(
                mapToResponses(applyRemainingFilters(schedules, billingDateBefore, billingDateAfter, taxStatus, view)));
    }

    /** The in-memory filters both query paths above share, in the same order as before. */
    private List<BillingSchedule> applyRemainingFilters(
            List<BillingSchedule> schedules,
            LocalDate billingDateBefore,
            LocalDate billingDateAfter,
            BillingPeriodStatus taxStatus,
            BillingOccurrenceView view) {

        if (billingDateAfter != null) {
            schedules = schedules.stream()
                    .filter(s -> s.getBillingDate() != null && !s.getBillingDate().isBefore(billingDateAfter))
                    .collect(Collectors.toList());
        }

        if (billingDateBefore != null && taxStatus == null) {
            schedules = schedules.stream()
                    .filter(s -> s.getBillingDate() != null && !s.getBillingDate().isAfter(billingDateBefore))
                    .collect(Collectors.toList());
        }

        // Without a view every active occurrence is returned, as before.
        if (view == BillingOccurrenceView.CURRENT || view == BillingOccurrenceView.HISTORICAL) {
            boolean historical = view == BillingOccurrenceView.HISTORICAL;
            schedules = schedules.stream()
                    .filter(s -> isOfManuallyDeactivatedConfiguration(s) == historical)
                    .collect(Collectors.toList());
        }

        return schedules;
    }

    /**
     * Maps a whole listing, reading every row's tax calculation in one query
     * rather than one per row.
     */
    private List<BillingOccurrenceResponseDto> mapToResponses(List<BillingSchedule> schedules) {
        if (schedules.isEmpty()) {
            return List.of();
        }

        java.util.Map<UUID, com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation> taxByScheduleId =
                taxCalculationRepository
                        .findAllByBillingScheduleIdInWithComponents(
                                schedules.stream()
                                        .map(BillingSchedule::getBillingScheduleId)
                                        .collect(Collectors.toSet()))
                        .stream()
                        .collect(Collectors.toMap(
                                com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation
                                        ::getBillingScheduleId,
                                tc -> tc,
                                (first, second) -> first));

        return schedules.stream()
                .map(schedule -> mapToResponse(
                        schedule,
                        java.util.Optional.ofNullable(
                                taxByScheduleId.get(schedule.getBillingScheduleId()))))
                .collect(Collectors.toList());
    }

    @AnyFinanceRole
    @GetMapping("/{occurrenceId}/tax-calculation")
    public ResponseEntity<TaxCalculationResponseDto> getTaxCalculation(
            @PathVariable UUID occurrenceId) {

        BillingSchedule schedule = billingScheduleRepository.findById(occurrenceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing occurrence not found"));

        return taxCalculationRepository.findByBillingScheduleId(occurrenceId)
                .map(taxCalculation -> ResponseEntity.ok(
                        taxCalculationService.getTaxCalculationByScheduleId(occurrenceId)))
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Tax calculation not found for this billing occurrence"));
    }

    @ExecutiveOnly
    @PostMapping("/{occurrenceId}/calculate-tax")
    public ResponseEntity<TaxCalculationResponseDto> calculateTax(
            @PathVariable UUID occurrenceId) {

        BillingSchedule schedule = billingScheduleRepository.findById(occurrenceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing occurrence not found"));

        if (schedule.getPeriodStatus() != BillingPeriodStatus.TAX_PENDING) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Tax calculation can only be triggered for occurrences in TAX_PENDING status");
        }

        return ResponseEntity.ok(taxCalculationService.calculateTaxForSchedule(occurrenceId));
    }

        @ExecutiveOnly
        @PostMapping("/{occurrenceId}/invoice")
        public ResponseEntity<ApiResponse<InvoiceResponseDto>> generateInvoice(
                        @PathVariable UUID occurrenceId) {

                return ResponseEntity.status(201).body(
                                ApiResponse.<InvoiceResponseDto>builder()
                                                .success(true)
                                                .message("Invoice generated successfully.")
                                                .data(invoiceService.generateInvoiceForSchedule(occurrenceId))
                                                .build());
        }

    /**
     * Whether the occurrence belongs to a manually deactivated configuration -
     * the same test automatic billing uses to stop billing one. Configurations
     * that are merely not yet effective, expired or pending re-approval are not
     * deactivated.
     */
    private static boolean isOfManuallyDeactivatedConfiguration(BillingSchedule schedule) {
        return schedule.getBillingConfiguration() != null
                && Boolean.TRUE.equals(schedule.getBillingConfiguration().getManuallyDeactivated());
    }

    /** One occurrence, reading its tax calculation itself - for the single-occurrence endpoints. */
    private BillingOccurrenceResponseDto mapToResponse(BillingSchedule schedule) {
        return mapToResponse(
                schedule,
                taxCalculationRepository.findByBillingScheduleId(schedule.getBillingScheduleId()));
    }

    /**
     * One occurrence, with its tax calculation supplied by the caller so a listing
     * can read them all in one query.
     */
    private BillingOccurrenceResponseDto mapToResponse(
            BillingSchedule schedule,
            java.util.Optional<com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation> taxCalculationOfSchedule) {

        BillingOccurrenceResponseDto.BillingOccurrenceResponseDtoBuilder builder = BillingOccurrenceResponseDto.builder()
                .billingScheduleId(schedule.getBillingScheduleId())
                .periodNumber(schedule.getPeriodNumber())
                .periodStartDate(schedule.getPeriodStartDate())
                .periodEndDate(schedule.getPeriodEndDate())
                .billingDate(schedule.getBillingDate())
                .billingAmount(schedule.getBillingAmount())
                .scheduleType(schedule.getScheduleType())
                .isPartialPeriod(schedule.getIsPartialPeriod())
                .periodStatus(schedule.getPeriodStatus())
                .taxStatus(schedule.getTaxStatus())
                .isInvoiced(schedule.getIsInvoiced())
                .invoiceDate(schedule.getInvoiceDate())
                .remarks(schedule.getRemarks())
                .isActive(schedule.getIsActive())
                .createdAt(schedule.getCreatedAt())
                .updatedAt(schedule.getUpdatedAt())
                // Derived, not stored: a milestone completed early reads UPCOMING until its planned due date and
                // READY_FOR_TAX from that date on, which is the same value the scheduled transition gates on.
                .milestoneTaxReadiness(billingOccurrenceService.milestoneTaxReadiness(schedule));

        if (schedule.getBillingConfiguration() != null) {
            builder.billingConfigurationId(schedule.getBillingConfiguration().getBillingConfigurationId())
                    .billingConfigurationStatus(schedule.getBillingConfiguration().getBillingStatus())
                    .configurationManuallyDeactivated(isOfManuallyDeactivatedConfiguration(schedule));
        }

        if (schedule.getRecurringConfiguration() != null) {
            builder.recurringConfigurationId(schedule.getRecurringConfiguration().getRecurringConfigurationId());
        }

        // Include tax calculation details if available
        taxCalculationOfSchedule
                .ifPresent(taxCalculation -> {
                    builder.taxCalculationId(taxCalculation.getTaxCalculationId())
                            .taxCalculationStatus(taxCalculation.getStatus())
                            .taxableAmount(taxCalculation.getTaxableAmount())
                            .totalTaxAmount(taxCalculation.getTotalTaxAmount())
                            .grandTotal(taxCalculation.getGrandTotal())
                            .taxCalculatedAt(taxCalculation.getCalculatedAt())
                            .taxComponents(taxCalculation.getComponents().stream()
                                    .map(component -> com.AccountReceivableManagement.dto.tax_calculation.TaxCalculationComponentResponseDto.builder()
                                            .taxCalculationComponentId(component.getTaxCalculationComponentId())
                                            .taxTypeId(component.getTaxTypeId())
                                            .taxTypeCode(component.getTaxTypeCode())
                                            .taxTypeName(component.getTaxTypeName())
                                            .appliedRate(component.getAppliedRate())
                                            .taxAmount(component.getTaxAmount())
                                            .applicabilityType(component.getApplicabilityType())
                                            .build())
                                    .collect(Collectors.toList()));
                });

        // Include configuration details if available.
        //
        // Read straight off the configuration entity rather than through
        // billingConfigurationService.getBillingConfiguration: that call builds the
        // whole configuration - fixed price, recurring term, T&M rate cards,
        // milestone schedules and, while pending, its change snapshot - several
        // extra queries per occurrence, for the nine scalar display fields below.
        // The listing fetches these associations with the schedules
        // (findActiveByPeriodStatusInWithDisplayFields), so nothing is lazily
        // loaded per row there.
        BillingConfiguration configuration = schedule.getBillingConfiguration();
        if (configuration != null) {
            try {
                if (configuration.getProject() != null) {
                    builder.projectName(configuration.getProject().getProjectName())
                            .projectStartDate(configuration.getProject().getStartDate())
                            .projectEndDate(configuration.getProject().getEndDate());
                }
                if (configuration.getClient() != null) {
                    builder.clientName(configuration.getClient().getClientName())
                            // Client.countryName via BillingConfiguration.client
                            .clientCountryName(configuration.getClient().getCountryName())
                            .clientCountryCode(configuration.getClient().getCountryCode());
                }
                if (configuration.getCurrency() != null) {
                    builder.currencyCode(configuration.getCurrency().getCurrencyCode());
                }
                if (configuration.getTaxRegion() != null) {
                    builder.taxRegionName(configuration.getTaxRegion().getTaxRegionName())
                            .taxRegionCode(configuration.getTaxRegion().getTaxRegionCode());
                }
            } catch (Exception e) {
                // Ignore if configuration details cannot be retrieved
            }
        }

        return builder.build();
    }
}
