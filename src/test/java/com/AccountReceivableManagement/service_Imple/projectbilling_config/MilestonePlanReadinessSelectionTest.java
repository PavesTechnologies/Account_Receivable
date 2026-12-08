package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.BillingMilestonePlanRequestDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingPaymentEntryRequestDto;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.project_entity.ProjectMilestoneReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingPaymentEntry;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PaymentStructure;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.project.ProjectMilestoneReferenceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingMilestonePlanRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingPaymentEntryRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import com.AccountReceivableManagement.service_interface.concurrency_approval.RecordActionLockService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/**
 * The readiness rule for putting milestones into a MILESTONES plan: it is applied PER MILESTONE, not to the whole plan.
 * A milestone PMS has not marked READY_FOR_BILLING yet can be planned now - its occurrence is held at SCHEDULED by
 * {@link BillingOccurrenceTransactionServiceImpl} until PMS is ready - so an executive can lay out the whole contract up
 * front instead of editing (and re-approving) the plan once per milestone. The plan only has to contain at least ONE
 * milestone that can actually start billing, and a milestone PMS says is not billable at all is still refused.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MilestonePlanReadinessSelectionTest {

    private static final Long PROJECT_ID = 9002L;

    @Mock private BillingMilestonePlanRepository milestonePlanRepository;
    @Mock private BillingPaymentEntryRepository paymentEntryRepository;
    @Mock private BillingConfigurationRepository configurationRepository;
    @Mock private ProjectMilestoneReferenceRepository milestoneRepository;
    @Mock private BillingOccurrenceServiceImpl occurrenceService;
    @Mock private BillingConfigurationChangeTrackingService changeTrackingService;
    @Mock private RecordActionLockService recordActionLockService;
    @Mock private BillingScheduleRepository scheduleRepository;

    private BillingMilestonePlanServiceImpl service;
    private BillingConfiguration configuration;
    private UUID configurationId;

    @BeforeEach
    void setUp() {
        service = new BillingMilestonePlanServiceImpl(
                milestonePlanRepository, paymentEntryRepository, configurationRepository, milestoneRepository,
                occurrenceService, changeTrackingService, recordActionLockService, scheduleRepository);

        configurationId = UUID.randomUUID();
        configuration = BillingConfiguration.builder()
                .billingConfigurationId(configurationId)
                .billingType(BillingTypeMaster.builder().billingTypeName("Milestone Plan").build())
                .project(ProjectMasterReference.builder()
                        .pmsProjectId(PROJECT_ID)
                        .startDate(LocalDate.of(2026, 1, 1))
                        .endDate(LocalDate.of(2027, 12, 31))
                        .build())
                .build();

        when(configurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(milestonePlanRepository.existsByBillingConfigurationAndIsActiveTrue(configuration)).thenReturn(false);
        when(milestonePlanRepository.save(any(BillingMilestonePlan.class))).thenAnswer(i -> i.getArgument(0));
        when(paymentEntryRepository.saveAll(anyList())).thenAnswer(i -> i.getArgument(0));
        when(paymentEntryRepository.findBilledAssignments(anyCollection(), anyCollection())).thenReturn(List.of());
        when(paymentEntryRepository.findActiveAssignmentsInOtherConfigurations(anyCollection(), any()))
                .thenReturn(List.of());
    }

    /** A PMS milestone of this project, synchronised and not deleted. */
    private static ProjectMilestoneReference milestone(long id, String readiness, boolean billable) {
        return ProjectMilestoneReference.builder()
                .pmsMilestoneId(id)
                .pmsProjectId(PROJECT_ID)
                .milestoneCode("FC-748-M00" + id)
                .billable(billable)
                .billingReadiness(readiness)
                .sourceDeleted(false)
                .build();
    }

    private void pmsHas(ProjectMilestoneReference... milestones) {
        when(milestoneRepository.findAllByIdForUpdate(anyList())).thenReturn(Arrays.asList(milestones));
    }

    /** One 25% entry per milestone id, each on its own billing date. */
    private static BillingMilestonePlanRequestDto planOf(long... milestoneIds) {
        List<BillingPaymentEntryRequestDto> entries = new ArrayList<>();
        for (int i = 0; i < milestoneIds.length; i++) {
            entries.add(BillingPaymentEntryRequestDto.builder()
                    .sequence(i + 1)
                    .percentage(new BigDecimal("25"))
                    .billingDate(LocalDate.of(2026, 6, 1).plusMonths(i))
                    .pmsMilestoneId(milestoneIds[i])
                    .build());
        }
        return BillingMilestonePlanRequestDto.builder()
                .totalContractValue(new BigDecimal("100000.00"))
                .paymentStructure(PaymentStructure.MILESTONES)
                .entries(entries)
                .build();
    }

    // ================================================================ planning ahead is allowed

    @Test
    void oneReadyMilestoneCarriesTheNotYetReadyOnesIntoThePlan() {
        pmsHas(milestone(26, "READY_FOR_BILLING", true),
                milestone(27, "NOT_READY", true),
                milestone(28, "NOT_READY", true));

        var response = service.create(configurationId, planOf(26, 27, 28));

        assertThat(response.getEntries()).extracting(e -> e.getPmsMilestoneId()).containsExactly(26L, 27L, 28L);
    }

    @Test
    void aMilestoneWithNoReadinessValueYetIsAlsoPlannable() {
        pmsHas(milestone(26, "READY_FOR_BILLING", true), milestone(27, null, true));

        assertThatCode(() -> service.create(configurationId, planOf(26, 27))).doesNotThrowAnyException();
    }

    // ================================================================ saving never needs a ready milestone

    /**
     * The normal state when a contract is first laid out: PMS has marked nothing ready yet. Saving must work anyway -
     * this is the whole point of planning up front. The "at least one ready" rule is an APPROVAL rule, exercised by
     * {@link #approvalIsRefusedWhenPmsHasTakenTheOnlyReadyMilestoneOutOfReadiness()} below.
     */
    @Test
    void aPlanOfOnlyNotYetReadyMilestonesIsSavedSoAFreshContractCanBeLaidOutBeforePmsIsReady() {
        pmsHas(milestone(27, "NOT_READY", true), milestone(28, "NOT_READY", true));

        var response = service.create(configurationId, planOf(27, 28));

        assertThat(response.getEntries()).extracting(e -> e.getPmsMilestoneId()).containsExactly(27L, 28L);
    }

    // ================================================================ "not billable" is still a hard no

    @Test
    void aMilestonePmsSaysIsNotBillableIsStillRefusedHoweverReadyTheOthersAre() {
        pmsHas(milestone(26, "READY_FOR_BILLING", true), milestone(27, "NOT_BILLABLE", false));

        assertThatThrownBy(() -> service.create(configurationId, planOf(26, 27)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("PMS milestone 27 (FC-748-M0027) is not billable in PMS");
    }

    /**
     * PMS states "never billable" through the billable flag AND through billingReadiness = NOT_BILLABLE, and the two can
     * disagree. NOT_BILLABLE is a verdict, not a stage - it never becomes READY_FOR_BILLING by waiting - so it must block
     * selection just like the flag does, or a milestone that can never be billed would be planned and its occurrence would
     * sit at SCHEDULED for ever.
     */
    @Test
    void readinessNotBillableIsRefusedEvenWhenPmsStillHasTheBillableFlagOn() {
        pmsHas(milestone(26, "READY_FOR_BILLING", true), milestone(27, "NOT_BILLABLE", true));

        assertThatThrownBy(() -> service.create(configurationId, planOf(26, 27)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("PMS milestone 27 (FC-748-M0027) is marked not billable in PMS")
                .hasMessageContaining("NOT_BILLABLE");
    }

    @Test
    void readinessNotBillableIsRefusedOnSaveUnlikeNotReady() {
        pmsHas(milestone(27, "NOT_BILLABLE", true));

        assertThatThrownBy(() -> service.create(configurationId, planOf(27)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("is marked not billable in PMS");
    }

    @Test
    void onlyNotReadyAndUnknownReadinessMeanWaitEverythingElseIsAVerdict() {
        assertThat(BillingMilestonePlanServiceImpl.notBillableReason(milestone(1, "NOT_READY", true))).isNull();
        assertThat(BillingMilestonePlanServiceImpl.notBillableReason(milestone(2, null, true))).isNull();
        assertThat(BillingMilestonePlanServiceImpl.notBillableReason(milestone(3, "READY_FOR_BILLING", true))).isNull();
        assertThat(BillingMilestonePlanServiceImpl.notBillableReason(milestone(4, "NOT_BILLABLE", true))).isNotNull();
        assertThat(BillingMilestonePlanServiceImpl.notBillableReason(milestone(5, "READY_FOR_BILLING", false))).isNotNull();
    }

    @Test
    void approvalIsRefusedWhenPmsMovesAPlannedMilestoneToReadinessNotBillable() {
        BillingMilestonePlan plan = BillingMilestonePlan.builder()
                .milestonePlanId(UUID.randomUUID())
                .billingConfiguration(configuration)
                .paymentStructure(PaymentStructure.MILESTONES)
                .totalContractValue(new BigDecimal("100000.00"))
                .isActive(true)
                .build();
        when(milestonePlanRepository.findByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(Optional.of(plan));
        when(paymentEntryRepository.findByMilestonePlanAndIsActiveTrue(plan)).thenReturn(List.of(
                BillingPaymentEntry.builder().milestonePlan(plan).pmsMilestoneId(26L)
                        .billingDate(LocalDate.of(2026, 6, 1)).isActive(true).build(),
                BillingPaymentEntry.builder().milestonePlan(plan).pmsMilestoneId(27L)
                        .billingDate(LocalDate.of(2026, 7, 1)).isActive(true).build()));
        when(scheduleRepository.findActiveByConfigurationForUpdate(configuration)).thenReturn(List.of());
        pmsHas(milestone(26, "READY_FOR_BILLING", true), milestone(27, "NOT_BILLABLE", true));

        assertThatThrownBy(() -> service.revalidateMilestoneClaims(configuration))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("is marked not billable in PMS")
                .hasMessageContaining("Remove it from the Milestone Plan");
    }

    @Test
    void aMilestoneDeletedInPmsIsStillRefused() {
        ProjectMilestoneReference deleted = milestone(27, "READY_FOR_BILLING", true);
        deleted.setSourceDeleted(true);
        pmsHas(milestone(26, "READY_FOR_BILLING", true), deleted);

        assertThatThrownBy(() -> service.create(configurationId, planOf(26, 27)))
                .hasMessageContaining("has been deleted in PMS");
    }

    @Test
    void aMilestoneOfAnotherProjectIsStillRefused() {
        ProjectMilestoneReference foreign = milestone(27, "NOT_READY", true);
        foreign.setPmsProjectId(7777L);
        pmsHas(milestone(26, "READY_FOR_BILLING", true), foreign);

        assertThatThrownBy(() -> service.create(configurationId, planOf(26, 27)))
                .hasMessageContaining("belongs to a different project");
    }

    // ================================================================ the billing-time gate is unchanged

    @Test
    void theSchedulerStillHoldsAnOccurrenceWhoseMilestoneIsNotReady() {
        assertThat(BillingMilestonePlanServiceImpl.ineligibilityReason(milestone(27, "NOT_READY", true)))
                .contains("is not ready for billing in PMS");
        assertThat(BillingMilestonePlanServiceImpl.ineligibilityReason(milestone(26, "READY_FOR_BILLING", true)))
                .isNull();
    }

    @Test
    void theSelectionRuleAndTheBillingRuleDisagreeOnlyAboutReadiness() {
        ProjectMilestoneReference notReady = milestone(27, "NOT_READY", true);

        assertThat(BillingMilestonePlanServiceImpl.notBillableReason(notReady)).isNull();
        assertThat(BillingMilestonePlanServiceImpl.ineligibilityReason(notReady)).isNotNull();
    }

    // ================================================================ approval re-check

    /**
     * Approval is Finance signing off the billing terms, not a statement that billing can start today. A contract is
     * normally approved before anything is delivered, so a plan whose milestones PMS has all left NOT_READY must be
     * approvable; its occurrences then wait at SCHEDULED and start by themselves as PMS marks each one ready.
     */
    @Test
    void approvalPassesWhenPmsHasMarkedNoMilestoneReadyYet() {
        BillingMilestonePlan plan = BillingMilestonePlan.builder()
                .milestonePlanId(UUID.randomUUID())
                .billingConfiguration(configuration)
                .paymentStructure(PaymentStructure.MILESTONES)
                .totalContractValue(new BigDecimal("100000.00"))
                .isActive(true)
                .build();
        when(milestonePlanRepository.findByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(Optional.of(plan));
        when(paymentEntryRepository.findByMilestonePlanAndIsActiveTrue(plan)).thenReturn(List.of(
                BillingPaymentEntry.builder().milestonePlan(plan).pmsMilestoneId(27L)
                        .billingDate(LocalDate.of(2026, 6, 1)).isActive(true).build()));
        when(scheduleRepository.findActiveByConfigurationForUpdate(configuration)).thenReturn(List.of());
        pmsHas(milestone(27, "NOT_READY", true));

        assertThatCode(() -> service.revalidateMilestoneClaims(configuration)).doesNotThrowAnyException();
    }

    @Test
    void approvalPassesWhileOneMilestoneIsReadyEvenThoughOthersAreNot() {
        BillingMilestonePlan plan = BillingMilestonePlan.builder()
                .milestonePlanId(UUID.randomUUID())
                .billingConfiguration(configuration)
                .paymentStructure(PaymentStructure.MILESTONES)
                .totalContractValue(new BigDecimal("100000.00"))
                .isActive(true)
                .build();
        when(milestonePlanRepository.findByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(Optional.of(plan));
        when(paymentEntryRepository.findByMilestonePlanAndIsActiveTrue(plan)).thenReturn(List.of(
                BillingPaymentEntry.builder().milestonePlan(plan).pmsMilestoneId(26L)
                        .billingDate(LocalDate.of(2026, 6, 1)).isActive(true).build(),
                BillingPaymentEntry.builder().milestonePlan(plan).pmsMilestoneId(27L)
                        .billingDate(LocalDate.of(2026, 7, 1)).isActive(true).build()));
        when(scheduleRepository.findActiveByConfigurationForUpdate(configuration)).thenReturn(List.of());
        pmsHas(milestone(26, "READY_FOR_BILLING", true), milestone(27, "NOT_READY", true));

        assertThatCode(() -> service.revalidateMilestoneClaims(configuration)).doesNotThrowAnyException();
    }
}
