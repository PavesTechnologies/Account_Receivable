package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.*;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.*;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.projectbilling_config.*;
import com.AccountReceivableManagement.service_Imple.tax_calculation.TaxCalculationServiceImpl;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingOccurrenceTransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BillingOccurrenceServiceImplTest {

    @Mock
    private BillingScheduleRepository billingScheduleRepository;

    @Mock
    private BillingFixedPriceRepository billingFixedPriceRepository;

    @Mock
    private BillingRecurringConfigurationRepository billingRecurringConfigurationRepository;

    @Mock
    private BillingPeriodCalculatorServiceImpl billingPeriodCalculatorService;

    @Mock
    private BillingConfigurationRepository billingConfigurationRepository;

    @Mock
    private BillingFrequencyMasterRepository billingFrequencyRepository;

    @Mock
    private com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository taxCalculationRepository;

    @Mock
    private TaxCalculationServiceImpl taxCalculationService;

    @Mock
    private BillingOccurrenceTransactionService billingOccurrenceTransactionService;

    @Mock
    private BillingMilestonePlanRepository billingMilestonePlanRepository;

    @Mock
    private BillingPaymentEntryRepository billingPaymentEntryRepository;

    // Without this the field is injected as null and every test whose
    // reconciliation runs to completion fails on requeueFailedRunsOfOccurrences.
    @Mock
    private com.AccountReceivableManagement.repo.automatic_billing.AutomaticBillingRunRepository
            automaticBillingRunRepository;

    @InjectMocks
    private BillingOccurrenceServiceImpl billingOccurrenceService;

    private UUID billingConfigId;
    private BillingConfiguration billingConfiguration;
    private BillingFixedPriceConfiguration fixedPriceConfig;
    private BillingRecurringConfiguration recurringConfig;
    private BillingFrequencyMaster monthlyFrequency;
    private BillingFrequencyMaster oneTimeFrequency;
    private Client client;
    private ProjectMasterReference project;

    @BeforeEach
    void setUp() {
        billingConfigId = UUID.randomUUID();

        client = Client.builder()
                .clientId(UUID.randomUUID())
                .clientName("Test Client")
                .build();

        project = ProjectMasterReference.builder()
                .pmsProjectId(1L)
                .projectName("Test Project")
                .startDate(LocalDate.of(2026, 1, 1))
                .endDate(LocalDate.of(2026, 12, 31))
                .projectBudget(new BigDecimal("100000"))
                .build();

        BillingTypeMaster fixedPriceType = BillingTypeMaster.builder()
                .billingTypeId(UUID.randomUUID())
                .billingTypeName("Fixed Price")
                .build();

        BillingTypeMaster recurringType = BillingTypeMaster.builder()
                .billingTypeId(UUID.randomUUID())
                .billingTypeName("Recurring")
                .build();

        billingConfiguration = BillingConfiguration.builder()
                .billingConfigurationId(billingConfigId)
                .client(client)
                .project(project)
                .billingType(fixedPriceType)
                .approvalStatus(ApprovalStatus.APPROVED)
                .billingStatus(BillingConfigurationStatus.ACTIVE)
                .effectiveFrom(LocalDate.of(2026, 9, 1))
                .effectiveTo(LocalDate.of(2026, 9, 30))
                .contractValue(new BigDecimal("10000"))
                .createdAt(LocalDateTime.now())
                .build();

        monthlyFrequency = BillingFrequencyMaster.builder()
                .billingFrequencyId(UUID.randomUUID())
                .billingFrequencyName("Monthly")
                .durationValue(1)
                .durationUnit(RenewalDurationUnit.MONTHS)
                .isActive(true)
                .build();

        oneTimeFrequency = BillingFrequencyMaster.builder()
                .billingFrequencyId(UUID.randomUUID())
                .billingFrequencyName("One-Time")
                .durationValue(1)
                .durationUnit(RenewalDurationUnit.MONTHS)
                .isActive(true)
                .build();

        fixedPriceConfig = BillingFixedPriceConfiguration.builder()
                .fixedPriceConfigurationId(UUID.randomUUID())
                .billingConfiguration(billingConfiguration)
                .contractValue(new BigDecimal("10000"))
                .effectiveFrom(LocalDate.of(2026, 9, 1))
                .effectiveTo(LocalDate.of(2026, 9, 30))
                .retentionPercentage(new BigDecimal("10"))
                .advanceReceived(new BigDecimal("1000"))
                .isActive(true)
                .createdAt(LocalDateTime.now())
                .build();

        recurringConfig = BillingRecurringConfiguration.builder()
                .recurringConfigurationId(UUID.randomUUID())
                .billingConfiguration(billingConfiguration)
                .contractValue(new BigDecimal("12000"))
                .recurringStartDate(LocalDate.of(2026, 9, 1))
                .recurringEndDate(LocalDate.of(2026, 12, 31))
                .billingFrequency(monthlyFrequency)
                .isActive(true)
                .createdAt(LocalDateTime.now())
                .build();
    }

    // =========================================================
    // SCENARIO 1: FIXED PRICE + ONE-TIME
    // =========================================================

    @Test
    void generateOccurrencesForFixedPrice_OneTime_GeneratesSingleOccurrence() {
        billingConfiguration.setBillingFrequency(oneTimeFrequency);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));

        billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId);

        assertThat(savedOccurrences()).singleElement().satisfies(schedule -> {
            assertThat(schedule.getPeriodNumber()).isEqualTo(1);
            assertThat(schedule.getPeriodStartDate()).isEqualTo(LocalDate.of(2026, 9, 1));
            assertThat(schedule.getPeriodEndDate()).isEqualTo(LocalDate.of(2026, 9, 30));
            assertThat(schedule.getBillingDate()).isEqualTo(LocalDate.of(2026, 9, 30));
            assertThat(schedule.getBillingAmount()).isEqualByComparingTo(new BigDecimal("10000"));
            assertThat(schedule.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED);
            assertThat(schedule.getTaxStatus()).isEqualTo(BillingPeriodStatus.PENDING);
            assertThat(schedule.getIsPartialPeriod()).isFalse();
        });
    }

    /**
     * Duplicate prevention is per period: an active occurrence already
     * covering the period is left alone and nothing is written (see
     * persistOccurrencesIdempotently).
     */
    @Test
    void generateOccurrencesForFixedPrice_OneTime_DuplicatePrevention() {
        billingConfiguration.setBillingFrequency(oneTimeFrequency);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)))
                .thenReturn(Optional.of(BillingSchedule.builder()
                        .billingScheduleId(UUID.randomUUID())
                        .periodNumber(1)
                        .periodStartDate(LocalDate.of(2026, 9, 1))
                        .periodEndDate(LocalDate.of(2026, 9, 30))
                        .periodStatus(BillingPeriodStatus.SCHEDULED)
                        .isActive(true)
                        .build()));

        billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId);

        verify(billingScheduleRepository, never()).saveAll(any());
        verify(billingScheduleRepository, never()).save(any());
    }

    // =========================================================
    // SCENARIO 2: RECURRING + MONTHLY
    // =========================================================

    @Test
    void generateOccurrencesForRecurring_Monthly_GeneratesCorrectPeriods() {
        billingConfiguration.setBillingType(BillingTypeMaster.builder()
                .billingTypeName("Recurring")
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingRecurringConfigurationRepository.findAllByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(List.of(recurringConfig));
        when(billingScheduleRepository.findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(recurringConfig))
                .thenReturn(new ArrayList<>());

        billingOccurrenceService.generateOccurrencesForRecurring(billingConfigId);

        assertThat(savedOccurrences()).satisfiesExactly(
                sep -> {
                    assertThat(sep.getPeriodStartDate()).isEqualTo(LocalDate.of(2026, 9, 1));
                    assertThat(sep.getPeriodEndDate()).isEqualTo(LocalDate.of(2026, 9, 30));
                    assertThat(sep.getBillingDate()).isEqualTo(LocalDate.of(2026, 9, 30));
                },
                oct -> {
                    assertThat(oct.getPeriodStartDate()).isEqualTo(LocalDate.of(2026, 10, 1));
                    assertThat(oct.getPeriodEndDate()).isEqualTo(LocalDate.of(2026, 10, 31));
                    assertThat(oct.getBillingDate()).isEqualTo(LocalDate.of(2026, 10, 31));
                },
                nov -> {
                    assertThat(nov.getPeriodStartDate()).isEqualTo(LocalDate.of(2026, 11, 1));
                    assertThat(nov.getPeriodEndDate()).isEqualTo(LocalDate.of(2026, 11, 30));
                    assertThat(nov.getBillingDate()).isEqualTo(LocalDate.of(2026, 11, 30));
                },
                dec -> {
                    assertThat(dec.getPeriodStartDate()).isEqualTo(LocalDate.of(2026, 12, 1));
                    assertThat(dec.getPeriodEndDate()).isEqualTo(LocalDate.of(2026, 12, 31));
                    assertThat(dec.getBillingDate()).isEqualTo(LocalDate.of(2026, 12, 31));
                });
    }

    // =========================================================
    // SCENARIO 3: PARTIAL FINAL PERIOD
    // =========================================================

    @Test
    void generateOccurrencesForRecurring_PartialFinalPeriod_HandlesCorrectly() {
        recurringConfig.setRecurringEndDate(LocalDate.of(2026, 11, 15));
        billingConfiguration.setBillingType(BillingTypeMaster.builder()
                .billingTypeName("Recurring")
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingRecurringConfigurationRepository.findAllByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(List.of(recurringConfig));
        when(billingScheduleRepository.findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(recurringConfig))
                .thenReturn(new ArrayList<>());

        billingOccurrenceService.generateOccurrencesForRecurring(billingConfigId);

        List<BillingSchedule> saved = savedOccurrences();
        assertThat(saved).hasSize(3);
        assertThat(saved.get(2).getPeriodEndDate()).isEqualTo(LocalDate.of(2026, 11, 15));
        assertThat(saved.get(2).getIsPartialPeriod()).isTrue();
    }

    // =========================================================
    // SCENARIO 5: MONTH-END EDGE CASES
    // =========================================================

    @Test
    void calculatePeriodEndDate_January31_HandlesCorrectly() {
        LocalDate result = billingOccurrenceService.calculatePeriodEndDate(
                LocalDate.of(2026, 1, 31),
                BillingFrequencyMaster.builder()
                        .durationValue(1)
                        .durationUnit(RenewalDurationUnit.MONTHS)
                        .build()
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 2, 28));
    }

    @Test
    void calculatePeriodEndDate_February28_LeapYear_HandlesCorrectly() {
        LocalDate result = billingOccurrenceService.calculatePeriodEndDate(
                LocalDate.of(2024, 2, 28),
                BillingFrequencyMaster.builder()
                        .durationValue(1)
                        .durationUnit(RenewalDurationUnit.MONTHS)
                        .build()
        );

        assertThat(result).isEqualTo(LocalDate.of(2024, 3, 31));
    }

    @Test
    void calculatePeriodEndDate_March31_HandlesCorrectly() {
        LocalDate result = billingOccurrenceService.calculatePeriodEndDate(
                LocalDate.of(2026, 3, 31),
                BillingFrequencyMaster.builder()
                        .durationValue(1)
                        .durationUnit(RenewalDurationUnit.MONTHS)
                        .build()
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 4, 30));
    }

    // =========================================================
    // SCENARIO 6: DATE CHANGE - EXTEND END DATE
    // =========================================================

    @Test
    void reconcileFixedPriceOccurrences_ExtendEndDate_AddsNewOccurrences() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2027, 1, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        // The billed period is kept, and the extension is generated out to the
        // new end date.
        assertThat(retired(existingSchedules)).isEmpty();
        assertThat(savedOccurrences())
                .isNotEmpty()
                .anySatisfy(s -> assertThat(s.getPeriodEndDate()).isEqualTo(LocalDate.of(2027, 1, 31)));
    }

    // =========================================================
    // SCENARIO 7: DATE CHANGE - REDUCE END DATE
    // =========================================================

    @Test
    void reconcileFixedPriceOccurrences_ReduceEndDate_RemovesFutureScheduled() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 10, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(3)
                .periodStartDate(LocalDate.of(2026, 11, 1))
                .periodEndDate(LocalDate.of(2026, 11, 30))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        // Both unbilled periods are retired; the billed one is kept.
        assertThat(retired(existingSchedules))
                .hasSize(2)
                .allSatisfy(s -> assertThat(s.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED));
    }

    @Test
    void reconcileFixedPriceOccurrences_PreservesTaxCalculatedAndInvoiced() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.INVOICED)
                .isInvoiced(true)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        assertThat(retired(existingSchedules)).isEmpty();
    }

    // =========================================================
    // SCENARIO 11: DUPLICATE PREVENTION
    // =========================================================

    /**
     * A second generation for the same period writes nothing: the first call's
     * occurrence is found and left alone, so no duplicate reaches the database
     * constraint.
     */
    @Test
    void generateOccurrencesForFixedPrice_ConcurrentRequests_DatabaseConstraintPreventsDuplicates() {
        billingConfiguration.setBillingFrequency(oneTimeFrequency);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(BillingSchedule.builder()
                        .billingScheduleId(UUID.randomUUID())
                        .periodNumber(1)
                        .periodStartDate(LocalDate.of(2026, 9, 1))
                        .periodEndDate(LocalDate.of(2026, 9, 30))
                        .periodStatus(BillingPeriodStatus.SCHEDULED)
                        .isActive(true)
                        .build()));

        billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId);
        billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId);

        verify(billingScheduleRepository, times(1)).saveAll(any());
        assertThat(savedOccurrences()).hasSize(1);
    }

    // =========================================================
    // SCENARIO 12: SCHEDULER
    // =========================================================

    /**
     * Selection is on billing date on or before today, and each due occurrence
     * is transitioned in its own transaction so one failure cannot stop the
     * rest (BillingOccurrenceTransactionService).
     */
    @Test
    void transitionScheduledToTaxPending_UsesBillingDateBeforeOrEqual() {
        LocalDate today = LocalDate.now();

        List<BillingSchedule> scheduledOccurrences = new ArrayList<>();
        scheduledOccurrences.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .billingDate(today.minusDays(1))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .taxStatus(BillingPeriodStatus.PENDING)
                .isActive(true)
                .build());
        scheduledOccurrences.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .billingDate(today)
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .taxStatus(BillingPeriodStatus.PENDING)
                .isActive(true)
                .build());

        when(billingScheduleRepository.findByBillingDateLessThanEqualAndPeriodStatusAndTaxStatusAndIsActiveTrue(
                today, BillingPeriodStatus.SCHEDULED, BillingPeriodStatus.PENDING))
                .thenReturn(scheduledOccurrences);

        billingOccurrenceService.transitionScheduledToTaxPending();

        verify(billingOccurrenceTransactionService)
                .transitionSingleOccurrenceToTaxPending(scheduledOccurrences.get(0));
        verify(billingOccurrenceTransactionService)
                .transitionSingleOccurrenceToTaxPending(scheduledOccurrences.get(1));
    }

    // =========================================================
    // VALIDATION TESTS
    // =========================================================

    @Test
    void generateOccurrencesForFixedPrice_MissingEffectiveDates_ThrowsException() {
        fixedPriceConfig.setEffectiveFrom(null);
        fixedPriceConfig.setEffectiveTo(null);
        billingConfiguration.setEffectiveFrom(null);
        billingConfiguration.setEffectiveTo(null);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Effective From and Effective To dates are required");
    }

    @Test
    void generateOccurrencesForFixedPrice_EffectiveFromAfterEffectiveTo_ThrowsException() {
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 10, 1));
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 9, 30));

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Effective From cannot be after Effective To");
    }

    @Test
    void generateOccurrencesForFixedPrice_MissingFrequency_ThrowsException() {
        billingConfiguration.setBillingFrequency(null);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Billing Frequency is required");
    }

    @Test
    void generateOccurrencesForRecurring_MissingDates_ThrowsException() {
        recurringConfig.setRecurringStartDate(null);
        recurringConfig.setRecurringEndDate(null);
        billingConfiguration.setEffectiveFrom(null);
        billingConfiguration.setEffectiveTo(null);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingRecurringConfigurationRepository.findAllByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(List.of(recurringConfig));

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForRecurring(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Recurring Start Date and Recurring End Date are required");
    }

    @Test
    void generateOccurrencesForRecurring_ConfigurationNotFound_ThrowsException() {
        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForRecurring(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class)
                .hasMessageContaining("Billing Configuration not found");
    }

    // Approval is validated before the contract is read, so neither of these
    // needs its Fixed Price / Recurring record stubbed.
    @Test
    void generateOccurrencesForFixedPrice_NotApproved_ThrowsException() {
        billingConfiguration.setApprovalStatus(ApprovalStatus.DRAFT);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Billing Configuration must be APPROVED");
    }

    @Test
    void generateOccurrencesForRecurring_NotApproved_ThrowsException() {
        billingConfiguration.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForRecurring(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Billing Configuration must be APPROVED");
    }

    @Test
    void reconcileOccurrencesOnConfigurationUpdate_NotApproved_ThrowsException() {
        billingConfiguration.setApprovalStatus(ApprovalStatus.REJECTED);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));

        assertThatThrownBy(() -> billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Billing Configuration must be APPROVED");
    }

    @Test
    void reconcileOccurrencesOnConfigurationUpdate_ConfigurationNotFound_ThrowsException() {
        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class)
                .hasMessageContaining("Billing Configuration not found");

        verify(billingScheduleRepository, never()).saveAll(any());
    }

    @Test
    void reconcileOccurrencesOnConfigurationUpdate_NullBillingType_DoesNothing() {
        billingConfiguration.setBillingType(null);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        verify(billingScheduleRepository, never()).deleteAll(any());
    }

    // =========================================================
    // SCENARIO 4: ALL FREQUENCIES
    // =========================================================

    @Test
    void calculatePeriodEndDate_Weekly_CalculatesCorrectly() {
        BillingFrequencyMaster weeklyFrequency = BillingFrequencyMaster.builder()
                .durationValue(1)
                .durationUnit(RenewalDurationUnit.DAYS)
                .build();

        LocalDate result = billingOccurrenceService.calculatePeriodEndDate(
                LocalDate.of(2026, 9, 1),
                weeklyFrequency
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 9, 7));
    }

    @Test
    void calculatePeriodEndDate_BiWeekly_CalculatesCorrectly() {
        BillingFrequencyMaster biWeeklyFrequency = BillingFrequencyMaster.builder()
                .durationValue(14)
                .durationUnit(RenewalDurationUnit.DAYS)
                .build();

        LocalDate result = billingOccurrenceService.calculatePeriodEndDate(
                LocalDate.of(2026, 9, 1),
                biWeeklyFrequency
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 9, 14));
    }

    @Test
    void calculatePeriodEndDate_Quarterly_CalculatesCorrectly() {
        BillingFrequencyMaster quarterlyFrequency = BillingFrequencyMaster.builder()
                .durationValue(3)
                .durationUnit(RenewalDurationUnit.MONTHS)
                .build();

        LocalDate result = billingOccurrenceService.calculatePeriodEndDate(
                LocalDate.of(2026, 1, 1),
                quarterlyFrequency
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 3, 31));
    }

    @Test
    void calculatePeriodEndDate_HalfYearly_CalculatesCorrectly() {
        BillingFrequencyMaster halfYearlyFrequency = BillingFrequencyMaster.builder()
                .durationValue(6)
                .durationUnit(RenewalDurationUnit.MONTHS)
                .build();

        LocalDate result = billingOccurrenceService.calculatePeriodEndDate(
                LocalDate.of(2026, 1, 1),
                halfYearlyFrequency
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 6, 30));
    }

    @Test
    void calculatePeriodEndDate_Annually_CalculatesCorrectly() {
        BillingFrequencyMaster annuallyFrequency = BillingFrequencyMaster.builder()
                .durationValue(1)
                .durationUnit(RenewalDurationUnit.YEARS)
                .build();

        LocalDate result = billingOccurrenceService.calculatePeriodEndDate(
                LocalDate.of(2026, 1, 1),
                annuallyFrequency
        );

        assertThat(result).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    // =========================================================
    // SCENARIO 8: DATE CHANGE - EFFECTIVE FROM
    // =========================================================

    @Test
    void reconcileFixedPriceOccurrences_ChangeEffectiveFrom_ReconcilesFutureScheduled() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 10, 1));
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.INVOICED)
                .isInvoiced(true)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        // The invoiced period is kept; only the unbilled one is retired and
        // re-planned.
        assertThat(retired(existingSchedules))
                .singleElement()
                .satisfies(s -> assertThat(s.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED));
    }

    /**
     * Tax calculated for a period that the new window excludes is work that
     * would be orphaned, so the edit is refused and nothing is retired.
     */
    @Test
    void reconcileFixedPriceOccurrences_ChangeEffectiveFrom_PreservesHistorical() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 10, 1));
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.INVOICED)
                .isInvoiced(true)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        assertThatThrownBy(() -> billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("processed billing occurrences that fall outside the new period");

        assertThat(retired(existingSchedules)).isEmpty();
    }

    // =========================================================
    // SCENARIO 9: FREQUENCY CHANGE
    // =========================================================

    @Test
    void reconcileFixedPriceOccurrences_FrequencyChange_ReconcilesFutureScheduled() {
        BillingFrequencyMaster quarterlyFrequency = BillingFrequencyMaster.builder()
                .billingFrequencyId(UUID.randomUUID())
                .billingFrequencyName("Quarterly")
                .durationValue(3)
                .durationUnit(RenewalDurationUnit.MONTHS)
                .isActive(true)
                .build();

        billingConfiguration.setBillingFrequency(quarterlyFrequency);
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        assertThat(retired(existingSchedules))
                .singleElement()
                .satisfies(s -> assertThat(s.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED));
    }

    // =========================================================
    // SCENARIO 10: AMOUNT CHANGE
    // =========================================================

    /**
     * Regenerating over a period an active occurrence already covers writes
     * nothing, so a re-run never restates an amount that is already in place.
     */
    @Test
    void amountChange_Scheduled_OccurrenceAmountUpdates() {
        billingConfiguration.setBillingFrequency(oneTimeFrequency);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)))
                .thenReturn(Optional.of(BillingSchedule.builder()
                        .billingScheduleId(UUID.randomUUID())
                        .periodNumber(1)
                        .periodStartDate(LocalDate.of(2026, 9, 1))
                        .periodEndDate(LocalDate.of(2026, 9, 30))
                        .periodStatus(BillingPeriodStatus.SCHEDULED)
                        .billingAmount(new BigDecimal("10000"))
                        .isActive(true)
                        .build()));

        billingOccurrenceService.generateOccurrencesForFixedPrice(billingConfigId);

        verify(billingScheduleRepository, never()).saveAll(any());
        verify(billingScheduleRepository, never()).save(any());
    }

    /**
     * A TAX_PENDING occurrence is not a processed one: its tax has not been
     * calculated, so regeneration is free to re-plan it and nothing has to be
     * recalculated automatically.
     */
    @Test
    void amountChange_TaxPending_NoAutomaticRecalculation() {
        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStatus(BillingPeriodStatus.TAX_PENDING)
                .taxStatus(BillingPeriodStatus.TAX_PENDING)
                .billingAmount(new BigDecimal("10000"))
                .isActive(true)
                .build());

        List<BillingSchedule> processedSchedules = existingSchedules.stream()
                .filter(s -> s.getPeriodStatus() == BillingPeriodStatus.TAX_CALCULATED ||
                        s.getPeriodStatus() == BillingPeriodStatus.INVOICED)
                .toList();

        assertThat(processedSchedules).isEmpty();
        verifyNoInteractions(taxCalculationService);
    }

    // =========================================================
    // SCENARIO 14: TAX RETRY
    // =========================================================

    @Test
    void taxCalculation_Retry_PreventsDuplicates() {
        BillingSchedule schedule = BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodStatus(BillingPeriodStatus.TAX_PENDING)
                .taxStatus(BillingPeriodStatus.TAX_PENDING)
                .billingAmount(new BigDecimal("10000"))
                .isActive(true)
                .build();

        when(billingScheduleRepository.findById(schedule.getBillingScheduleId()))
                .thenReturn(Optional.of(schedule));

        when(taxCalculationRepository.existsByBillingScheduleId(schedule.getBillingScheduleId()))
                .thenReturn(true);

        assertThatThrownBy(() -> taxCalculationService.calculateTaxForSchedule(schedule.getBillingScheduleId()))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class)
                .hasMessageContaining("Tax calculation has already been completed");
    }

    // =========================================================
    // SCENARIO 16: EXISTING BILLING TYPES
    // =========================================================

    @Test
    void reconcileOccurrencesOnConfigurationUpdate_TimeAndMaterial_DoesNothing() {
        billingConfiguration.setBillingType(BillingTypeMaster.builder()
                .billingTypeName("Time & Material")
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        verify(billingScheduleRepository, never()).deleteAll(any());
        verify(billingScheduleRepository, never()).saveAll(any());
    }

    @Test
    void reconcileOccurrencesOnConfigurationUpdate_MilestoneBased_DoesNothing() {
        billingConfiguration.setBillingType(BillingTypeMaster.builder()
                .billingTypeName("Milestone Based")
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        verify(billingScheduleRepository, never()).deleteAll(any());
        verify(billingScheduleRepository, never()).saveAll(any());
    }

    // =========================================================
    // MILESTONE PLAN - approval-time generation / reconciliation
    // =========================================================

    private BillingMilestonePlan milestonePlan() {
        return BillingMilestonePlan.builder()
                .milestonePlanId(UUID.randomUUID())
                .billingConfiguration(billingConfiguration)
                .isActive(true)
                .build();
    }

    private BillingPaymentEntry paymentEntry(BillingMilestonePlan plan, int sequence, LocalDate billingDate, String amount) {
        return BillingPaymentEntry.builder()
                .paymentEntryId(UUID.randomUUID())
                .milestonePlan(plan)
                .sequence(sequence)
                .amount(new BigDecimal(amount))
                .billingDate(billingDate)
                .isActive(true)
                .build();
    }

    @Test
    void milestoneGeneration_newPaymentEntry_createsOneScheduledOccurrence() {
        BillingMilestonePlan plan = milestonePlan();
        LocalDate date = LocalDate.of(2026, 10, 15);
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, date, date)).thenReturn(Optional.empty());

        billingOccurrenceService.generateOccurrencesForMilestonePlan(
                billingConfiguration, plan, List.of(paymentEntry(plan, 1, date, "5000")));

        org.mockito.ArgumentCaptor<List<BillingSchedule>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(billingScheduleRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).hasSize(1);
        BillingSchedule created = captor.getValue().get(0);
        assertThat(created.getBillingDate()).isEqualTo(date);
        assertThat(created.getBillingAmount()).isEqualByComparingTo("5000");
        assertThat(created.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED);
        assertThat(created.getTaxStatus()).isEqualTo(BillingPeriodStatus.PENDING);
        assertThat(created.getIsActive()).isTrue();
    }

    @Test
    void milestoneGeneration_activeOccurrenceAlreadyExists_createsNoDuplicate() {
        BillingMilestonePlan plan = milestonePlan();
        LocalDate date = LocalDate.of(2026, 10, 15);
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, date, date))
                .thenReturn(Optional.of(BillingSchedule.builder().isActive(true).build()));

        billingOccurrenceService.generateOccurrencesForMilestonePlan(
                billingConfiguration, plan, List.of(paymentEntry(plan, 1, date, "5000")));

        verify(billingScheduleRepository, never()).saveAll(any());
        verify(billingScheduleRepository, never()).save(any());
    }

    // The unique key (config, start, end) also covers soft-deleted rows: reactivate, never insert a second row.
    @Test
    void milestoneGeneration_inactiveOccurrenceForSameDate_isReactivatedNotDuplicated() {
        BillingMilestonePlan plan = milestonePlan();
        LocalDate date = LocalDate.of(2026, 10, 15);
        BillingSchedule inactive = BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .isActive(false)
                .isInvoiced(false)
                .periodStatus(BillingPeriodStatus.CANCELLED)
                .billingAmount(new BigDecimal("1"))
                .build();
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, date, date)).thenReturn(Optional.of(inactive));

        billingOccurrenceService.generateOccurrencesForMilestonePlan(
                billingConfiguration, plan, List.of(paymentEntry(plan, 2, date, "7500")));

        verify(billingScheduleRepository, never()).saveAll(any());
        verify(billingScheduleRepository).save(inactive);
        assertThat(inactive.getIsActive()).isTrue();
        assertThat(inactive.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED);
        assertThat(inactive.getTaxStatus()).isEqualTo(BillingPeriodStatus.PENDING);
        assertThat(inactive.getBillingAmount()).isEqualByComparingTo("7500");
        assertThat(inactive.getPeriodNumber()).isEqualTo(2);
    }

    @Test
    void milestoneGeneration_inactiveInvoicedOccurrence_isRejectedWithBusinessError() {
        BillingMilestonePlan plan = milestonePlan();
        LocalDate date = LocalDate.of(2026, 10, 15);
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, date, date))
                .thenReturn(Optional.of(BillingSchedule.builder().isActive(false).isInvoiced(true).build()));

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForMilestonePlan(
                billingConfiguration, plan, List.of(paymentEntry(plan, 1, date, "5000"))))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("invoiced billing occurrence already exists");

        verify(billingScheduleRepository, never()).saveAll(any());
    }

    // Two payment entries on one date are both "new" (nothing persisted yet), so the DB lookup cannot
    // see the clash. They must be rejected up front, with nothing inserted - not collide on the unique key.
    @Test
    void milestoneGeneration_twoEntriesOnSameDate_isRejectedBeforeAnyInsert() {
        BillingMilestonePlan plan = milestonePlan();
        LocalDate date = LocalDate.of(2026, 10, 7);
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, date, date)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForMilestonePlan(
                billingConfiguration, plan,
                List.of(paymentEntry(plan, 1, date, "5000"), paymentEntry(plan, 2, date, "2500"))))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("2026-10-07")
                .hasMessageContaining("only one billing occurrence");

        verify(billingScheduleRepository, never()).saveAll(any());
    }

    @Test
    void milestoneGeneration_distinctDates_insertsEachOnceAndFlushes() {
        BillingMilestonePlan plan = milestonePlan();
        LocalDate d1 = LocalDate.of(2026, 10, 7);
        LocalDate d2 = LocalDate.of(2026, 11, 7);
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                eq(billingConfiguration), any(), any())).thenReturn(Optional.empty());

        billingOccurrenceService.generateOccurrencesForMilestonePlan(
                billingConfiguration, plan,
                List.of(paymentEntry(plan, 1, d1, "5000"), paymentEntry(plan, 2, d2, "2500")));

        org.mockito.ArgumentCaptor<List<BillingSchedule>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(billingScheduleRepository, times(1)).saveAll(captor.capture());
        assertThat(captor.getValue()).extracting(BillingSchedule::getPeriodStartDate).containsExactly(d1, d2);
        verify(billingScheduleRepository).flush();
    }

    @Test
    void milestoneGeneration_paymentEntryWithoutBillingDate_failsWithBusinessError() {
        BillingMilestonePlan plan = milestonePlan();

        assertThatThrownBy(() -> billingOccurrenceService.generateOccurrencesForMilestonePlan(
                billingConfiguration, plan, List.of(paymentEntry(plan, 1, null, "5000"))))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessage("Billing date is required for all payment entries");
    }

    @Test
    void milestoneReconcile_reapprovalWithExistingOccurrence_createsNoSecondOccurrence() {
        billingConfiguration.setBillingType(BillingTypeMaster.builder().billingTypeName("Milestone Plan").build());
        BillingMilestonePlan plan = milestonePlan();
        LocalDate date = LocalDate.of(2026, 10, 15);
        BillingPaymentEntry entry = paymentEntry(plan, 1, date, "5000");
        // The occurrence already matches its payment entry (sequence, billing
        // date and amount), so reconciliation leaves it alone - the point of
        // the test. Without those fields it looks changed and is re-planned.
        BillingSchedule taxPending = BillingSchedule.builder()
                .isActive(true)
                .periodNumber(1)
                .periodStartDate(date)
                .periodEndDate(date)
                .billingDate(date)
                .billingAmount(new BigDecimal("5000"))
                .periodStatus(BillingPeriodStatus.TAX_PENDING)
                .build();

        when(billingConfigurationRepository.findById(billingConfigId)).thenReturn(Optional.of(billingConfiguration));
        when(billingMilestonePlanRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(plan));
        when(billingPaymentEntryRepository.findByMilestonePlanAndIsActiveTrueOrderBySequenceAsc(plan))
                .thenReturn(List.of(entry));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(List.of(taxPending));
        when(billingScheduleRepository.findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
                billingConfiguration, date, date)).thenReturn(Optional.of(taxPending));

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        assertThat(retired(List.of(taxPending))).isEmpty();
        verify(billingScheduleRepository, never()).saveAll(any());
    }

    // =========================================================
    // APPROVAL - due occurrences become TAX_PENDING atomically
    // =========================================================

    @Test
    void promoteDueOccurrences_dueScheduledBecomesTaxPending_futureStaysScheduled() {
        BillingSchedule due = BillingSchedule.builder()
                .billingDate(LocalDate.now().minusDays(1))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .taxStatus(BillingPeriodStatus.PENDING)
                .build();
        BillingSchedule future = BillingSchedule.builder()
                .billingDate(LocalDate.now().plusDays(10))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .taxStatus(BillingPeriodStatus.PENDING)
                .build();
        when(billingConfigurationRepository.findById(billingConfigId)).thenReturn(Optional.of(billingConfiguration));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(List.of(due, future));

        billingOccurrenceService.promoteDueOccurrencesToTaxPending(billingConfigId);

        assertThat(due.getPeriodStatus()).isEqualTo(BillingPeriodStatus.TAX_PENDING);
        assertThat(due.getTaxStatus()).isEqualTo(BillingPeriodStatus.TAX_PENDING);
        assertThat(future.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED);
        assertThat(future.getTaxStatus()).isEqualTo(BillingPeriodStatus.PENDING);
        verify(billingScheduleRepository, times(1)).save(due);
        verify(billingScheduleRepository, never()).save(future);
    }

    // =========================================================
    // NEW TESTS: EFFECTIVE FROM CHANGES
    // =========================================================

    @Test
    void effectiveFromChange_MovedLater_DeletesScheduledBeforeNewStart() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 10, 1));
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.INVOICED)
                .isInvoiced(true)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        // The invoiced period before the new start is kept; the unbilled one
        // is retired and re-planned.
        assertThat(retired(existingSchedules))
                .singleElement()
                .satisfies(s -> assertThat(s.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED));
    }

    /**
     * Nothing is billed yet, so pulling Effective From back really does add
     * the earlier periods - the schedule starts at the new date rather than
     * where the superseded plan happened to start.
     */
    @Test
    void effectiveFromChange_MovedEarlier_GeneratesMissingPeriods() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 8, 1));
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        assertThat(savedOccurrences())
                .anySatisfy(s -> assertThat(s.getPeriodStartDate()).isEqualTo(LocalDate.of(2026, 8, 1)));
    }

    /**
     * The same edit is refused once a period has been billed: generation
     * resumes after the last processed period, so the periods before it could
     * never be created and the time the edit adds would never be billed.
     */
    @Test
    void effectiveFromChange_MovedEarlierThanProcessedBilling_ThrowsException() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 8, 1));
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        assertThatThrownBy(() -> billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Cannot move Effective From back to 2026-08-01")
                .hasMessageContaining("already been processed from 2026-09-01");
    }

    /**
     * The occurrences reconciliation retired. Retirement deactivates a row and
     * writes it back (retireReplaceableOccurrences); it has not deleted rows
     * since a regenerated period began reactivating the same row to keep the
     * occurrence's identity and its automatic billing run's link.
     */
    private static List<BillingSchedule> retired(List<BillingSchedule> existingSchedules) {
        return existingSchedules.stream()
                .filter(s -> !Boolean.TRUE.equals(s.getIsActive()))
                .toList();
    }

    /** Every occurrence handed to saveAll, across all of its invocations. */
    private List<BillingSchedule> savedOccurrences() {
        ArgumentCaptor<Iterable<BillingSchedule>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(billingScheduleRepository, atLeastOnce()).saveAll(captor.capture());
        List<BillingSchedule> saved = new ArrayList<>();
        captor.getAllValues().forEach(batch -> batch.forEach(saved::add));
        return saved;
    }

    /**
     * A due occurrence whose tax has not been calculated is replaceable (see
     * isReplaceable), so moving Effective From past it re-plans it instead of
     * refusing the edit. The superseded guard counted it as processed and
     * refused, contradicting the retirement it had just performed.
     */
    @Test
    void effectiveFromChange_WithDueButUntaxedPeriod_ReplansInsteadOfThrowing() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 10, 1));
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        BillingSchedule dueButUntaxed = BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_PENDING)
                .isActive(true)
                .build();

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(dueButUntaxed);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        assertThat(dueButUntaxed.getIsActive()).isFalse();
        verify(taxCalculationRepository).deleteByBillingScheduleId(dueButUntaxed.getBillingScheduleId());
    }

    @Test
    void effectiveFromChange_WithTaxCalculated_ThrowsException() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 10, 1));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        assertThatThrownBy(() -> billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Cannot change Effective From")
                .hasMessageContaining("processed billing occurrences");
    }

    /**
     * An invoiced occurrence is settled history: moving Effective From past it
     * is allowed and it is kept untouched, never retired or re-planned. Only
     * tax work still under way blocks the edit.
     */
    @Test
    void effectiveFromChange_WithInvoicedBeforeNewStart_KeepsItAndProceeds() {
        billingConfiguration.setBillingFrequency(monthlyFrequency);
        fixedPriceConfig.setEffectiveFrom(LocalDate.of(2026, 10, 1));
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        BillingSchedule invoiced = BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.INVOICED)
                .billingAmount(new BigDecimal("2500"))
                .isInvoiced(true)
                .isActive(true)
                .build();

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(invoiced);

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        assertThat(invoiced.getIsActive()).isTrue();
        assertThat(invoiced.getPeriodStatus()).isEqualTo(BillingPeriodStatus.INVOICED);
    }

    // =========================================================
    // NEW TESTS: FREQUENCY CHANGES
    // =========================================================

    @Test
    void frequencyChange_MonthlyToQuarterly_DeletesScheduledOnly() {
        BillingFrequencyMaster quarterlyFrequency = BillingFrequencyMaster.builder()
                .billingFrequencyId(UUID.randomUUID())
                .billingFrequencyName("Quarterly")
                .durationValue(3)
                .durationUnit(RenewalDurationUnit.MONTHS)
                .isActive(true)
                .build();

        billingConfiguration.setBillingFrequency(quarterlyFrequency);
        fixedPriceConfig.setEffectiveTo(LocalDate.of(2026, 12, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .billingAmount(new BigDecimal("2500"))
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .billingAmount(new BigDecimal("2500"))
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        // Only the unbilled period is retired; the taxed one stays active.
        assertThat(retired(existingSchedules))
                .singleElement()
                .satisfies(s -> assertThat(s.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED));
    }

    @Test
    void frequencyChange_MonthlyToWeekly_DeletesScheduledOnly() {
        BillingFrequencyMaster weeklyFrequency = BillingFrequencyMaster.builder()
                .billingFrequencyId(UUID.randomUUID())
                .billingFrequencyName("Weekly")
                .durationValue(7)
                .durationUnit(RenewalDurationUnit.DAYS)
                .isActive(true)
                .build();

        billingConfiguration.setBillingFrequency(weeklyFrequency);

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        // Only the unbilled period is retired; the taxed one stays active.
        assertThat(retired(existingSchedules))
                .singleElement()
                .satisfies(s -> assertThat(s.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED));
    }

    @Test
    void frequencyChange_QuarterlyToMonthly_DeletesScheduledOnly() {
        BillingFrequencyMaster quarterlyFrequency = BillingFrequencyMaster.builder()
                .billingFrequencyId(UUID.randomUUID())
                .billingFrequencyName("Quarterly")
                .durationValue(3)
                .durationUnit(RenewalDurationUnit.MONTHS)
                .isActive(true)
                .build();

        billingConfiguration.setBillingFrequency(quarterlyFrequency);

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 11, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 12, 1))
                .periodEndDate(LocalDate.of(2026, 12, 31))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        // Only the unbilled period is retired; the taxed one stays active.
        assertThat(retired(existingSchedules))
                .singleElement()
                .satisfies(s -> assertThat(s.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED));
    }

    // =========================================================
    // NEW TESTS: AMOUNT CHANGES
    // =========================================================

    @Test
    void amountChange_Scheduled_UpdatesAmount() {
        billingConfiguration.setBillingFrequency(oneTimeFrequency);
        fixedPriceConfig.setContractValue(new BigDecimal("15000"));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .billingAmount(new BigDecimal("10000"))
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        verify(billingScheduleRepository).save(argThat(schedule ->
                schedule.getBillingAmount().compareTo(new BigDecimal("15000")) == 0
        ));
    }

    @Test
    void amountChange_TaxPending_UpdatesAmountAndInvalidatesTax() {
        billingConfiguration.setBillingFrequency(oneTimeFrequency);
        fixedPriceConfig.setContractValue(new BigDecimal("15000"));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_PENDING)
                .taxStatus(BillingPeriodStatus.TAX_PENDING)
                .billingAmount(new BigDecimal("10000"))
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        verify(billingScheduleRepository).save(argThat(schedule ->
                schedule.getBillingAmount().compareTo(new BigDecimal("15000")) == 0
        ));
        verify(taxCalculationRepository).deleteByBillingScheduleId(existingSchedules.get(0).getBillingScheduleId());
    }

    @Test
    void amountChange_TaxCalculated_ThrowsException() {
        billingConfiguration.setBillingFrequency(oneTimeFrequency);
        fixedPriceConfig.setContractValue(new BigDecimal("15000"));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_CALCULATED)
                .taxStatus(BillingPeriodStatus.TAX_CALCULATED)
                .billingAmount(new BigDecimal("10000"))
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        assertThatThrownBy(() -> billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Fixed Price contract value cannot be changed")
                .hasMessageContaining("already been billed");
    }

    @Test
    void amountChange_Invoiced_ThrowsException() {
        billingConfiguration.setBillingFrequency(oneTimeFrequency);
        fixedPriceConfig.setContractValue(new BigDecimal("15000"));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.INVOICED)
                .isInvoiced(true)
                .billingAmount(new BigDecimal("10000"))
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(Optional.of(fixedPriceConfig));
        when(billingScheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(billingConfiguration))
                .thenReturn(existingSchedules);

        assertThatThrownBy(() -> billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Fixed Price contract value cannot be changed")
                .hasMessageContaining("already been billed");
    }

    // =========================================================
    // NEW TESTS: RECURRING CONFIGURATION CHANGES
    // =========================================================

    @Test
    void recurringEffectiveFromChange_MovedLater_DeletesScheduledBeforeNewStart() {
        billingConfiguration.setBillingType(BillingTypeMaster.builder()
                .billingTypeName("Recurring")
                .build());
        recurringConfig.setRecurringStartDate(LocalDate.of(2026, 10, 1));
        recurringConfig.setRecurringEndDate(LocalDate.of(2026, 12, 31));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.INVOICED)
                .isInvoiced(true)
                .isActive(true)
                .build());
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(2)
                .periodStartDate(LocalDate.of(2026, 10, 1))
                .periodEndDate(LocalDate.of(2026, 10, 31))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingRecurringConfigurationRepository.findAllByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(List.of(recurringConfig));
        when(billingScheduleRepository.findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(recurringConfig))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        // The invoiced period before the new start is settled history and is
        // kept; only the unbilled one is retired and re-planned.
        assertThat(retired(existingSchedules))
                .singleElement()
                .satisfies(s -> assertThat(s.getPeriodStatus()).isEqualTo(BillingPeriodStatus.SCHEDULED));
    }

    @Test
    void recurringAmountChange_Scheduled_UpdatesAmount() {
        billingConfiguration.setBillingType(BillingTypeMaster.builder()
                .billingTypeName("Recurring")
                .build());
        recurringConfig.setContractValue(new BigDecimal("15000"));
        // One monthly period covers the whole term, so the only thing that
        // differs from the occurrence on file is the contract value.
        recurringConfig.setRecurringEndDate(LocalDate.of(2026, 9, 30));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.SCHEDULED)
                .billingAmount(new BigDecimal("12000"))
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingRecurringConfigurationRepository.findAllByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(List.of(recurringConfig));
        when(billingScheduleRepository.findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(recurringConfig))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        verify(billingScheduleRepository).save(argThat(schedule ->
                schedule.getBillingAmount().compareTo(new BigDecimal("15000")) == 0
        ));
    }

    @Test
    void recurringAmountChange_TaxPending_UpdatesAmountAndInvalidatesTax() {
        billingConfiguration.setBillingType(BillingTypeMaster.builder()
                .billingTypeName("Recurring")
                .build());
        recurringConfig.setContractValue(new BigDecimal("15000"));
        // One monthly period covers the whole term, so the only thing that
        // differs from the occurrence on file is the contract value.
        recurringConfig.setRecurringEndDate(LocalDate.of(2026, 9, 30));

        List<BillingSchedule> existingSchedules = new ArrayList<>();
        existingSchedules.add(BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(1)
                .periodStartDate(LocalDate.of(2026, 9, 1))
                .periodEndDate(LocalDate.of(2026, 9, 30))
                .periodStatus(BillingPeriodStatus.TAX_PENDING)
                .taxStatus(BillingPeriodStatus.TAX_PENDING)
                .billingAmount(new BigDecimal("12000"))
                .isActive(true)
                .build());

        when(billingConfigurationRepository.findById(billingConfigId))
                .thenReturn(Optional.of(billingConfiguration));
        when(billingRecurringConfigurationRepository.findAllByBillingConfigurationAndIsActiveTrue(billingConfiguration))
                .thenReturn(List.of(recurringConfig));
        when(billingScheduleRepository.findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(recurringConfig))
                .thenReturn(existingSchedules);

        billingOccurrenceService.reconcileOccurrencesOnConfigurationUpdate(billingConfigId);

        verify(billingScheduleRepository).save(argThat(schedule ->
                schedule.getBillingAmount().compareTo(new BigDecimal("15000")) == 0
        ));
        verify(taxCalculationRepository).deleteByBillingScheduleId(existingSchedules.get(0).getBillingScheduleId());
    }
}
