package com.AccountReceivableManagement.repo.projectbilling_config;

import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingPaymentEntry;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingScheduleType;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PaymentStructure;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which billing configurations still RESERVE their PMS milestones, against a real (in-memory H2, MySQL mode) database.
 * The rule lives entirely in JPQL ({@code BillingPaymentEntryRepository.CONFIGURATION_HOLDS_ITS_MILESTONES}), so mocks
 * cannot cover it.
 *
 * The rule: a configuration holds its milestones while it is alive - DRAFT, PENDING_APPROVAL, APPROVED - and lets go of
 * them when it is EXPIRED or REJECTED. Billing that has actually STARTED is a separate matter and is never released,
 * whatever the configuration's status.
 *
 * The two queries must agree: {@code findActiveAssignmentsInOtherConfigurations} decides whether a plan save is refused,
 * {@code findMilestoneAssignmentRows} decides what the milestone picker shows. A disagreement means the screen offers a
 * milestone the server then rejects, or hides one that is in fact free.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:milestone_claim_status;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class MilestoneClaimByConfigurationStatusTest {

    /** The same list the production callers bind, so "billing has started" means the same here as in the service. */
    private static final Set<BillingPeriodStatus> IN_BILLING = EnumSet.of(
            BillingPeriodStatus.TAX_PENDING, BillingPeriodStatus.TAX_CALCULATED, BillingPeriodStatus.INVOICED);

    private static final long MILESTONE_ID = 28L;
    private static final LocalDate BILLING_DATE = LocalDate.of(2026, 12, 8);

    @Autowired private BillingPaymentEntryRepository repository;
    @Autowired private TestEntityManager em;

    private BillingTypeMaster billingType;
    private Client client;
    private long nextProjectId = 1L;

    /** The configuration doing the asking - the new plan being saved; it never appears in its own results. */
    private UUID asker;

    @BeforeEach
    void setUp() {
        billingType = em.persist(BillingTypeMaster.builder()
                .billingTypeName("Fixed Price").isActive(true).createdAt(LocalDateTime.now()).build());
        client = em.persist(Client.builder().clientId(UUID.randomUUID()).clientName("Acme Corp").build());
        asker = UUID.randomUUID();
    }

    // -----------------------------------------------------------------------------------------------------------
    // A configuration that has not started billing
    // -----------------------------------------------------------------------------------------------------------

    @Test
    void aDraftConfigurationKeepsItsMilestone() {
        claim(ApprovalStatus.DRAFT, BillingConfigurationStatus.INACTIVE);
        assertThat(claimants()).hasSize(1);
        assertThat(listedRows()).hasSize(1);
    }

    @Test
    void aConfigurationAwaitingApprovalKeepsItsMilestone() {
        claim(ApprovalStatus.PENDING_APPROVAL, BillingConfigurationStatus.INACTIVE);
        assertThat(claimants()).hasSize(1);
        assertThat(listedRows()).hasSize(1);
    }

    @Test
    void anApprovedConfigurationKeepsItsMilestone() {
        claim(ApprovalStatus.APPROVED, BillingConfigurationStatus.ACTIVE);
        assertThat(claimants()).hasSize(1);
        assertThat(listedRows()).hasSize(1);
    }

    @Test
    void aRejectedConfigurationReleasesItsMilestoneSoAReplacementCanBePlanned() {
        // Finance has refused it: it will not bill anything as it stands, and holding the milestone made the
        // replacement plan impossible to create at all. The old one can still be corrected back to DRAFT - it then
        // re-takes the milestone like any other plan, and submit/approve report it if somebody else has taken it.
        claim(ApprovalStatus.REJECTED, BillingConfigurationStatus.INACTIVE);
        assertThat(claimants()).isEmpty();
        assertThat(listedRows()).isEmpty();
    }

    @Test
    void anExpiredConfigurationReleasesItsMilestone() {
        claim(ApprovalStatus.APPROVED, BillingConfigurationStatus.EXPIRED);
        assertThat(claimants()).isEmpty();
        assertThat(listedRows()).isEmpty();
    }

    @Test
    void aManuallyDeactivatedConfigurationReleasesItsMilestone() {
        // Switching an approved configuration off is terminal: its unbilled occurrences are deactivated, the status
        // scheduler is told not to bring it back, and nothing reactivates it. It will never bill these milestones, and
        // it cannot be edited either - the Finance Executive has to build the replacement from scratch.
        deactivated(claim(ApprovalStatus.APPROVED, BillingConfigurationStatus.INACTIVE));
        assertThat(claimants()).isEmpty();
        assertThat(listedRows()).isEmpty();
    }

    @Test
    void anApprovedConfigurationNotYetEffectiveKeepsItsMilestone() {
        // INACTIVE on its own means nothing: an approved configuration is INACTIVE until its effective-from date, and
        // the status scheduler activates it on that date. It fully intends to bill these milestones.
        claim(ApprovalStatus.APPROVED, BillingConfigurationStatus.INACTIVE);
        assertThat(claimants()).hasSize(1);
        assertThat(listedRows()).hasSize(1);
    }

    @Test
    void aDraftIsInactiveTooAndStillKeepsItsMilestone() {
        // The same trap from the other side: every DRAFT is INACTIVE. Releasing on INACTIVE would let two drafts
        // reserve one milestone and both go on to bill it.
        claim(ApprovalStatus.DRAFT, BillingConfigurationStatus.INACTIVE);
        assertThat(claimants()).hasSize(1);
    }

    // -----------------------------------------------------------------------------------------------------------
    // ... and the same configurations once billing has actually started
    // -----------------------------------------------------------------------------------------------------------

    @Test
    void aMilestoneRejectionCannotUnbillStaysUnavailable() {
        // Billed first, rejected afterwards (an APPROVED configuration edited and then refused). The invoice exists;
        // releasing the milestone would let a second configuration bill the same work.
        occurrence(claim(ApprovalStatus.REJECTED, BillingConfigurationStatus.INACTIVE), BillingPeriodStatus.INVOICED);
        assertThat(billed()).hasSize(1);
        assertThat(listedRows()).hasSize(1);
    }

    @Test
    void aMilestoneAnExpiredConfigurationHasBilledStaysUnavailable() {
        occurrence(claim(ApprovalStatus.APPROVED, BillingConfigurationStatus.EXPIRED), BillingPeriodStatus.TAX_PENDING);
        assertThat(billed()).hasSize(1);
        assertThat(listedRows()).hasSize(1);
    }

    @Test
    void aMilestoneBilledBeforeTheConfigurationWasSwitchedOffStaysUnavailable() {
        // Deactivation leaves TAX_CALCULATED and INVOICED occurrences alone, on purpose - they are history. The
        // milestone they billed must not be handed to the replacement configuration.
        occurrence(deactivated(claim(ApprovalStatus.APPROVED, BillingConfigurationStatus.INACTIVE)),
                BillingPeriodStatus.TAX_CALCULATED);
        assertThat(billed()).hasSize(1);
        assertThat(listedRows()).hasSize(1);
    }

    @Test
    void anOccurrenceStillScheduledIsNotBillingSoARejectedConfigurationStillReleasesIt() {
        // SCHEDULED is the plan's own territory: nothing has been handed to tax or invoicing yet.
        occurrence(claim(ApprovalStatus.REJECTED, BillingConfigurationStatus.INACTIVE), BillingPeriodStatus.SCHEDULED);
        assertThat(billed()).isEmpty();
        assertThat(claimants()).isEmpty();
        assertThat(listedRows()).isEmpty();
    }

    // -----------------------------------------------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------------------------------------------

    /** Would saving a plan that selects {@link #MILESTONE_ID} be refused? */
    private List<BillingPaymentEntry> claimants() {
        return repository.findActiveAssignmentsInOtherConfigurations(List.of(MILESTONE_ID), asker);
    }

    /** Has the milestone been billed by anyone, whatever that configuration's status? */
    private List<BillingPaymentEntry> billed() {
        return repository.findBilledAssignments(List.of(MILESTONE_ID), IN_BILLING);
    }

    /** What the milestone listing shows about the milestone (the picker's view of the same rule). */
    private List<MilestoneAssignmentRow> listedRows() {
        return repository.findMilestoneAssignmentRows(List.of(MILESTONE_ID), IN_BILLING);
    }

    /** A configuration in the given state whose active plan claims {@link #MILESTONE_ID}. */
    private BillingConfiguration claim(ApprovalStatus approvalStatus, BillingConfigurationStatus billingStatus) {
        ProjectMasterReference project = em.persist(ProjectMasterReference.builder()
                .pmsProjectId(nextProjectId++)
                .projectName("Thrinadh")
                .projectCode("T-565-" + nextProjectId)
                .build());
        BillingConfiguration configuration = em.persist(BillingConfiguration.builder()
                .project(project)
                .client(client)
                .billingType(billingType)
                .approvalStatus(approvalStatus)
                .billingStatus(billingStatus)
                .build());
        BillingMilestonePlan plan = em.persist(BillingMilestonePlan.builder()
                .billingConfiguration(configuration)
                .totalContractValue(new BigDecimal("100.00"))
                .paymentStructure(PaymentStructure.MILESTONES)
                .isActive(true)
                .build());
        em.persist(BillingPaymentEntry.builder()
                .milestonePlan(plan)
                .sequence(1)
                .percentage(new BigDecimal("10.00"))
                .amount(new BigDecimal("10.00"))
                .billingDate(BILLING_DATE)
                .pmsMilestoneId(MILESTONE_ID)
                .isActive(true)
                .build());
        em.flush();
        return configuration;
    }

    /** What {@code BillingConfigurationServiceImpl.deactivateBillingConfiguration} leaves behind on the configuration. */
    private BillingConfiguration deactivated(BillingConfiguration configuration) {
        configuration.setManuallyDeactivated(true);
        em.persist(configuration);
        em.flush();
        return configuration;
    }

    /** The single-day occurrence of that configuration's entry - the link is (configuration, billing date). */
    private void occurrence(BillingConfiguration configuration, BillingPeriodStatus status) {
        em.persist(BillingSchedule.builder()
                .billingConfiguration(configuration)
                .periodNumber(1)
                .periodStartDate(BILLING_DATE)
                .periodEndDate(BILLING_DATE)
                .billingDate(BILLING_DATE)
                .billingAmount(new BigDecimal("10.00"))
                .scheduleType(BillingScheduleType.PRIMARY)
                .periodStatus(status)
                .taxStatus(BillingPeriodStatus.PENDING)
                .isInvoiced(false)
                .isActive(true)
                .build());
        em.flush();
    }
}
