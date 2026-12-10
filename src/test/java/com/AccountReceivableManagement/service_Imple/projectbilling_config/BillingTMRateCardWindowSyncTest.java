package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.BillingTMRateCardRequestDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingTMRateCardResponseDto;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingFrequencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTMRateCard;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingRatePeriod;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PricingModel;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.RenewalDurationUnit;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingTMRateCardRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingTMRateDiscountRepository;
import com.AccountReceivableManagement.service_interface.concurrency_approval.RecordActionLockService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The configuration's effective dates follow its T&amp;M rate cards, and a rate card edit is a
 * close-and-replace. Both are constrained once the configuration has been acquired for billing: Effective
 * From anchors the whole billing calendar, so moving it then would re-cut periods that have already been
 * billed - see {@code BillingOccurrencePeriodBoundaryTest} for the boundary rule itself.
 */
@ExtendWith(MockitoExtension.class)
class BillingTMRateCardWindowSyncTest {

    private static final UUID CONFIGURATION_ID = UUID.randomUUID();
    private static final UUID RATE_CARD_ID = UUID.randomUUID();

    @Mock private BillingTMRateCardRepository billingTMRateCardRepository;
    @Mock private BillingTMRateDiscountRepository billingTMRateDiscountRepository;
    @Mock private BillingConfigurationRepository billingConfigurationRepository;
    @Mock private RecordActionLockService recordActionLockService;
    @Mock private BillingConfigurationAuditService billingConfigurationAuditService;
    @Mock private BillingSnapshotRepository billingSnapshotRepository;

    private BillingTMRateCardServiceImpl service;
    private BillingConfiguration configuration;
    private BillingTMRateCard rateCard;

    @BeforeEach
    void setUp() {
        BillingOccurrenceServiceImpl occurrenceService = new BillingOccurrenceServiceImpl(
                null, null, null, null, null, null, null, null, null, null, null, null);

        service = new BillingTMRateCardServiceImpl(
                billingTMRateCardRepository,
                billingTMRateDiscountRepository,
                billingConfigurationRepository,
                recordActionLockService,
                billingConfigurationAuditService,
                billingSnapshotRepository,
                occurrenceService);

        BillingTypeMaster billingType = new BillingTypeMaster();
        billingType.setBillingTypeName("Timesheet Based");

        BillingFrequencyMaster weekly = new BillingFrequencyMaster();
        weekly.setBillingFrequencyName("Weekly");
        weekly.setDurationUnit(RenewalDurationUnit.DAYS);
        weekly.setDurationValue(7);

        ProjectMasterReference project = new ProjectMasterReference();
        project.setStartDate(LocalDate.of(2026, 11, 1));
        project.setEndDate(LocalDate.of(2027, 1, 1));

        configuration = BillingConfiguration.builder()
                .billingConfigurationId(CONFIGURATION_ID)
                .billingType(billingType)
                .billingFrequency(weekly)
                .project(project)
                .pricingModel(PricingModel.STANDARD)
                .approvalStatus(ApprovalStatus.DRAFT)
                .effectiveFrom(LocalDate.of(2026, 12, 3))
                .effectiveTo(LocalDate.of(2027, 1, 1))
                .build();

        rateCard = BillingTMRateCard.builder()
                .rateCardId(RATE_CARD_ID)
                .billingConfiguration(configuration)
                .rate(new BigDecimal("5000.00"))
                .ratePeriod(BillingRatePeriod.HOURLY)
                .effectiveFrom(LocalDate.of(2026, 12, 3))
                .effectiveTo(LocalDate.of(2027, 1, 1))
                .includeBaseRateInInvoice(true)
                .isActive(true)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();

        when(billingTMRateCardRepository.findById(RATE_CARD_ID)).thenReturn(Optional.of(rateCard));
        when(billingTMRateCardRepository.lockConfiguration(CONFIGURATION_ID))
                .thenReturn(Optional.of(configuration));
        when(billingTMRateCardRepository.findActiveByConfigurationForUpdate(CONFIGURATION_ID))
                .thenReturn(List.of(rateCard));
        when(billingTMRateDiscountRepository.findActiveByRateCardForUpdate(RATE_CARD_ID))
                .thenReturn(List.of());
    }

    private BillingTMRateCardRequestDto startingOn(LocalDate effectiveFrom) {
        return BillingTMRateCardRequestDto.builder()
                .rate(new BigDecimal("5000.00"))
                .ratePeriod(BillingRatePeriod.HOURLY)
                .effectiveFrom(effectiveFrom)
                .effectiveTo(LocalDate.of(2027, 1, 1))
                .build();
    }

    @Test
    void noSnapshotsYet_configurationWindowFollowsTheCardFreely() {
        when(billingSnapshotRepository.existsByBillingConfigurationId(CONFIGURATION_ID)).thenReturn(false);
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        BillingTMRateCardResponseDto response = service.updateRateCard(RATE_CARD_ID, startingOn(
                LocalDate.of(2026, 12, 1)));

        assertThat(configuration.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(response.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 12, 1));
        // Close-and-replace: the edited card is deactivated and a new active card carries the new values.
        assertThat(rateCard.getIsActive()).isFalse();
        assertThat(response.getRateCardId()).isNotEqualTo(RATE_CARD_ID);
    }

    @Test
    void alreadyBilled_shiftingTheAnchorIsRefusedAndNothingChanges() {
        when(billingSnapshotRepository.existsByBillingConfigurationId(CONFIGURATION_ID)).thenReturn(true);

        assertThatThrownBy(() -> service.updateRateCard(RATE_CARD_ID, startingOn(LocalDate.of(2026, 12, 1))))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("re-cuts every billing period");

        assertThat(configuration.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(rateCard.getIsActive()).isTrue();
        assertThat(rateCard.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 12, 3));
        verify(billingTMRateCardRepository, never()).save(any());
    }

    @Test
    void alreadyBilled_movingTheAnchorBackByWholePeriodsIsAllowed() {
        when(billingSnapshotRepository.existsByBillingConfigurationId(CONFIGURATION_ID)).thenReturn(true);
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.updateRateCard(RATE_CARD_ID, startingOn(LocalDate.of(2026, 11, 26)));

        assertThat(configuration.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 11, 26));
    }

    @Test
    void alreadyBilled_shorteningTheWindowIsRefused() {
        when(billingSnapshotRepository.existsByBillingConfigurationId(CONFIGURATION_ID)).thenReturn(true);

        BillingTMRateCardRequestDto shorter = BillingTMRateCardRequestDto.builder()
                .rate(new BigDecimal("5000.00"))
                .ratePeriod(BillingRatePeriod.HOURLY)
                .effectiveFrom(LocalDate.of(2026, 12, 3))
                .effectiveTo(LocalDate.of(2026, 12, 20))
                .build();

        assertThatThrownBy(() -> service.updateRateCard(RATE_CARD_ID, shorter))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("shortening a configuration that has already been acquired");

        assertThat(configuration.getEffectiveTo()).isEqualTo(LocalDate.of(2027, 1, 1));
        verify(billingTMRateCardRepository, never()).save(any());
    }

    @Test
    void alreadyBilled_aRateChangeThatLeavesTheDatesAloneIsStillAllowed() {
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        BillingTMRateCardRequestDto repriced = BillingTMRateCardRequestDto.builder()
                .rate(new BigDecimal("6000.00"))
                .ratePeriod(BillingRatePeriod.HOURLY)
                .effectiveFrom(LocalDate.of(2026, 12, 3))
                .effectiveTo(LocalDate.of(2027, 1, 1))
                .build();

        BillingTMRateCardResponseDto response = service.updateRateCard(RATE_CARD_ID, repriced);

        assertThat(response.getRate()).isEqualByComparingTo("6000.00");
        assertThat(configuration.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 12, 3));
    }
}
