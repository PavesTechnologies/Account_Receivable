package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * The shared status rule ({@link BillingConfigurationStatusRule}) and the stranded-milestone alert that
 * {@link BillingConfigurationStatusScheduler} raises when a Milestone Plan configuration expires with occurrences
 * still SCHEDULED.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BillingConfigurationExpiryAlertTest {

    private static final String STRANDED_COUNTER = "ar.billing.milestone.stranded_occurrences";
    /** The scheduler reads LocalDate.now(), so the fixtures are dated relative to it and so are the rule tests. */
    private static final LocalDate TODAY = LocalDate.now();

    @Mock private BillingConfigurationRepository configurationRepository;
    @Mock private BillingScheduleRepository scheduleRepository;

    private MeterRegistry registry;
    private BillingConfigurationStatusScheduler scheduler;
    private final List<BillingSchedule> occurrences = new ArrayList<>();

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        scheduler = new BillingConfigurationStatusScheduler(configurationRepository, scheduleRepository, registry);
        occurrences.clear();
    }

    // -----------------------------------------------------------------------------------------------------------
    // The shared rule
    // -----------------------------------------------------------------------------------------------------------

    @Test
    void projectEndedAndEffectiveFromStillInTheFuture_isExpiredNotInactive() {
        // The case the two copies of the rule used to answer differently: the scheduler said EXPIRED (and won, since
        // it runs every minute), calculateBillingStatus said INACTIVE. EXPIRED is correct - it will never bill, and
        // only EXPIRED releases its milestones to a replacement configuration.
        BillingConfiguration configuration = milestoneConfiguration();
        configuration.setEffectiveFrom(TODAY.plusMonths(1));

        assertThat(BillingConfigurationStatusRule.statusOn(configuration, TODAY))
                .isEqualTo(BillingConfigurationStatus.EXPIRED);
    }

    @Test
    void withinTheProjectAndItsEffectivePeriod_isActive() {
        BillingConfiguration configuration = milestoneConfiguration();
        configuration.getProject().setEndDate(TODAY.plusMonths(1));
        configuration.setEffectiveFrom(TODAY.minusMonths(1));

        assertThat(BillingConfigurationStatusRule.statusOn(configuration, TODAY))
                .isEqualTo(BillingConfigurationStatus.ACTIVE);
    }

    @Test
    void manuallyDeactivated_staysInactiveEvenWhenTheProjectHasEnded() {
        BillingConfiguration configuration = milestoneConfiguration();
        configuration.setManuallyDeactivated(true);

        assertThat(BillingConfigurationStatusRule.statusOn(configuration, TODAY))
                .isEqualTo(BillingConfigurationStatus.INACTIVE);
    }

    // -----------------------------------------------------------------------------------------------------------
    // The alert
    // -----------------------------------------------------------------------------------------------------------

    @Test
    void milestoneConfigurationExpiringWithScheduledOccurrences_raisesTheAlert() {
        BillingConfiguration configuration = milestoneConfiguration();
        occurrences.add(occurrence(1, BillingPeriodStatus.SCHEDULED));
        occurrences.add(occurrence(2, BillingPeriodStatus.SCHEDULED));
        schedulerSees(configuration);

        scheduler.updateBillingConfigurationStatuses();

        assertThat(configuration.getBillingStatus()).isEqualTo(BillingConfigurationStatus.EXPIRED);
        assertThat(strandedCount()).isEqualTo(2.0);
    }

    @Test
    void occurrencesAlreadyPastScheduled_areNotStrandedAndRaiseNoAlert() {
        // TAX_PENDING and later are unaffected by expiry: they still tax and invoice.
        BillingConfiguration configuration = milestoneConfiguration();
        occurrences.add(occurrence(1, BillingPeriodStatus.TAX_PENDING));
        occurrences.add(occurrence(2, BillingPeriodStatus.INVOICED));
        schedulerSees(configuration);

        scheduler.updateBillingConfigurationStatuses();

        assertThat(configuration.getBillingStatus()).isEqualTo(BillingConfigurationStatus.EXPIRED);
        assertThat(strandedCount()).isZero();
    }

    @Test
    void nonMilestoneConfiguration_raisesNoAlert() {
        // Only a Milestone Plan is blocked from leaving SCHEDULED by expiry; the other billing types keep billing.
        BillingConfiguration configuration = milestoneConfiguration();
        configuration.setBillingType(BillingTypeMaster.builder()
                .billingTypeId(UUID.randomUUID()).billingTypeName("Fixed Price").build());
        occurrences.add(occurrence(1, BillingPeriodStatus.SCHEDULED));
        schedulerSees(configuration);

        scheduler.updateBillingConfigurationStatuses();

        assertThat(strandedCount()).isZero();
    }

    @Test
    void configurationAlreadyExpired_raisesNoAlertOnTheNextTick() {
        // The alert is tied to the transition, not to the state: it must not repeat every minute.
        BillingConfiguration configuration = milestoneConfiguration();
        configuration.setBillingStatus(BillingConfigurationStatus.EXPIRED);
        occurrences.add(occurrence(1, BillingPeriodStatus.SCHEDULED));
        schedulerSees(configuration);

        scheduler.updateBillingConfigurationStatuses();

        assertThat(strandedCount()).isZero();
    }

    @Test
    void stillActiveMilestoneConfiguration_raisesNoAlert() {
        BillingConfiguration configuration = milestoneConfiguration();
        configuration.getProject().setEndDate(LocalDate.now().plusMonths(1));
        configuration.setEffectiveFrom(LocalDate.now().minusMonths(1));
        occurrences.add(occurrence(1, BillingPeriodStatus.SCHEDULED));
        schedulerSees(configuration);

        scheduler.updateBillingConfigurationStatuses();

        assertThat(configuration.getBillingStatus()).isEqualTo(BillingConfigurationStatus.ACTIVE);
        assertThat(strandedCount()).isZero();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------------------------------------------------

    /** An APPROVED Milestone Plan configuration whose project ended yesterday, so today's tick expires it. */
    private BillingConfiguration milestoneConfiguration() {
        return BillingConfiguration.builder()
                .billingConfigurationId(UUID.randomUUID())
                .approvalStatus(ApprovalStatus.APPROVED)
                .billingStatus(BillingConfigurationStatus.ACTIVE)
                .manuallyDeactivated(false)
                .effectiveFrom(LocalDate.now().minusMonths(6))
                .billingType(BillingTypeMaster.builder()
                        .billingTypeId(UUID.randomUUID()).billingTypeName("Milestone Plan").build())
                .project(ProjectMasterReference.builder()
                        .pmsProjectId(1L).projectName("Apollo").endDate(LocalDate.now().minusDays(1)).build())
                .build();
    }

    private BillingSchedule occurrence(int periodNumber, BillingPeriodStatus status) {
        return BillingSchedule.builder()
                .billingScheduleId(UUID.randomUUID())
                .periodNumber(periodNumber)
                .periodStatus(status)
                .isActive(true)
                .build();
    }

    private void schedulerSees(BillingConfiguration configuration) {
        when(configurationRepository.findByApprovalStatus(ApprovalStatus.APPROVED)).thenReturn(List.of(configuration));
        when(scheduleRepository.findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration))
                .thenReturn(occurrences);
    }

    private double strandedCount() {
        var counter = registry.find(STRANDED_COUNTER).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
