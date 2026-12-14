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
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingTMRateCardRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingTMRateDiscountRepository;
import com.AccountReceivableManagement.service_Imple.billing_data_acquisition.BillingConfigurationSnapshotResyncService;
import com.AccountReceivableManagement.service_interface.concurrency_approval.RecordActionLockService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The configuration's effective dates follow its T&amp;M rate cards, and a rate card edit is a
 * close-and-replace. Moving that window moves the billing calendar with it, so the snapshots already
 * acquired under the old window are handed to the resync: it cancels the stale ones and has the periods
 * of the new window acquired when the rate card change is approved (any rate card change sends the
 * configuration back for approval).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BillingTMRateCardWindowSyncTest {

    private static final UUID CONFIGURATION_ID = UUID.randomUUID();
    private static final UUID RATE_CARD_ID = UUID.randomUUID();

    private static final LocalDate ORIGINAL_FROM = LocalDate.of(2026, 12, 3);
    private static final LocalDate ORIGINAL_TO = LocalDate.of(2027, 1, 1);

    @Mock private BillingTMRateCardRepository billingTMRateCardRepository;
    @Mock private BillingTMRateDiscountRepository billingTMRateDiscountRepository;
    @Mock private BillingConfigurationRepository billingConfigurationRepository;
    @Mock private RecordActionLockService recordActionLockService;
    @Mock private BillingConfigurationAuditService billingConfigurationAuditService;
    @Mock private BillingConfigurationSnapshotResyncService snapshotResyncService;

    private BillingTMRateCardServiceImpl service;
    private BillingConfiguration configuration;
    private BillingTMRateCard rateCard;

    @BeforeEach
    void setUp() {
        service = new BillingTMRateCardServiceImpl(
                billingTMRateCardRepository,
                billingTMRateDiscountRepository,
                billingConfigurationRepository,
                recordActionLockService,
                billingConfigurationAuditService,
                snapshotResyncService);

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
                .effectiveFrom(ORIGINAL_FROM)
                .effectiveTo(ORIGINAL_TO)
                .build();

        rateCard = BillingTMRateCard.builder()
                .rateCardId(RATE_CARD_ID)
                .billingConfiguration(configuration)
                .rate(new BigDecimal("5000.00"))
                .ratePeriod(BillingRatePeriod.HOURLY)
                .effectiveFrom(ORIGINAL_FROM)
                .effectiveTo(ORIGINAL_TO)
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
                .effectiveTo(ORIGINAL_TO)
                .build();
    }

    @Test
    void theConfigurationWindowFollowsTheCard() {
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
    void shiftingTheAnchor_handsTheOldWindowToTheResync() {
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.updateRateCard(RATE_CARD_ID, startingOn(LocalDate.of(2026, 12, 1)));

        // The window as it was: the resync decides from it which snapshots the new one leaves stale.
        verify(snapshotResyncService).cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, ORIGINAL_FROM, ORIGINAL_TO);
    }

    @Test
    void movingTheAnchorBackByWholePeriods_alsoGoesThroughTheResync() {
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.updateRateCard(RATE_CARD_ID, startingOn(LocalDate.of(2026, 11, 26)));

        assertThat(configuration.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 11, 26));
        verify(snapshotResyncService).cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, ORIGINAL_FROM, ORIGINAL_TO);
    }

    @Test
    void shorteningTheWindow_isAllowedAndResynced() {
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        BillingTMRateCardRequestDto shorter = BillingTMRateCardRequestDto.builder()
                .rate(new BigDecimal("5000.00"))
                .ratePeriod(BillingRatePeriod.HOURLY)
                .effectiveFrom(ORIGINAL_FROM)
                .effectiveTo(LocalDate.of(2026, 12, 20))
                .build();

        service.updateRateCard(RATE_CARD_ID, shorter);

        assertThat(configuration.getEffectiveTo()).isEqualTo(LocalDate.of(2026, 12, 20));
        verify(snapshotResyncService).cancelSnapshotsStaleAfterEffectiveDateChange(
                configuration, ORIGINAL_FROM, ORIGINAL_TO);
    }

    @Test
    void aRateChangeThatLeavesTheDatesAlone_touchesNoSnapshot() {
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        BillingTMRateCardRequestDto repriced = BillingTMRateCardRequestDto.builder()
                .rate(new BigDecimal("6000.00"))
                .ratePeriod(BillingRatePeriod.HOURLY)
                .effectiveFrom(ORIGINAL_FROM)
                .effectiveTo(ORIGINAL_TO)
                .build();

        BillingTMRateCardResponseDto response = service.updateRateCard(RATE_CARD_ID, repriced);

        assertThat(response.getRate()).isEqualByComparingTo("6000.00");
        assertThat(configuration.getEffectiveFrom()).isEqualTo(ORIGINAL_FROM);
        verifyNoInteractions(snapshotResyncService);
    }

    /**
     * A delete must not follow the supersession chain, however convenient that is for an edit.
     *
     * <p>The billing setup wizard saves a Standard rate card by updating it and then deleting every card id
     * it did not touch. The update replaces the row, so the id it just edited is now a retired row in that
     * list - and resolving it forward turned the tidy-up into "delete the replacement I just created",
     * leaving the configuration with no active rate card and every acquisition failing on a missing rate.
     * The retired row is already inactive, so the delete has nothing to do.</p>
     */
    @Test
    void deletingWithTheIdFromBeforeAnEdit_leavesTheReplacementAlone() {
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> {
                    BillingTMRateCard card = invocation.getArgument(0);
                    if (card.getRateCardId() == null) {
                        card.setRateCardId(UUID.randomUUID());
                    }
                    // The repository the service reads back from.
                    when(billingTMRateCardRepository.findById(card.getRateCardId()))
                            .thenReturn(Optional.of(card));
                    return card;
                });

        BillingTMRateCardResponseDto replacement =
                service.updateRateCard(RATE_CARD_ID, startingOn(LocalDate.of(2026, 12, 1)));

        assertThat(rateCard.getIsActive()).isFalse();
        assertThat(rateCard.getSupersededByRateCardId()).isEqualTo(replacement.getRateCardId());

        when(billingTMRateCardRepository.findActiveByConfigurationForUpdate(CONFIGURATION_ID))
                .thenReturn(List.of());

        // The wizard still holds the pre-edit id.
        service.deleteRateCard(RATE_CARD_ID);

        // The replacement is the live card and must survive a delete aimed at the id it replaced.
        assertThat(billingTMRateCardRepository.findById(replacement.getRateCardId()))
                .get()
                .extracting(BillingTMRateCard::getIsActive)
                .isEqualTo(true);
    }

    /** Idempotent: the row named is already inactive, so there is nothing to deactivate and no error. */
    @Test
    void deletingACardThatWasAlreadyDeleted_changesNothing() {
        rateCard.setIsActive(false);

        service.deleteRateCard(RATE_CARD_ID);

        verify(billingTMRateCardRepository, never()).save(any(BillingTMRateCard.class));
        verifyNoInteractions(billingConfigurationAuditService);
    }

    /** A delete still has to reject an id that names no row at all. */
    @Test
    void deletingAnIdThatExistsNowhere_isNotFound() {
        UUID unknown = UUID.randomUUID();
        when(billingTMRateCardRepository.findById(unknown)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteRateCard(unknown))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class)
                .hasMessageContaining("Rate Card not found");
    }

    @Test
    void deactivatingACardNeverTouchesTheCardsThatStay() {
        when(billingTMRateCardRepository.save(any(BillingTMRateCard.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.updateRateCard(RATE_CARD_ID, startingOn(LocalDate.of(2026, 12, 1)));

        assertThat(rateCard.getEffectiveFrom()).isEqualTo(ORIGINAL_FROM);
        verify(billingTMRateDiscountRepository, never()).deleteAll(any());
    }
}
