package com.AccountReceivableManagement.repo.projectbilling_config;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingPaymentEntry;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface BillingPaymentEntryRepository extends JpaRepository<BillingPaymentEntry, UUID> {

    // ---------------------------------------------------------------------------------------------------------------
    // The ONE JPQL definition of "this entry's occurrence has started billing", shared by findEntriesInBilling,
    // findBilledAssignments and findMilestoneAssignmentRows (aliases: e = entry, c = its configuration, s = occurrence).
    // Its Java counterpart is BillingMilestonePlanServiceImpl.billingStarted / singleDayOccurrences / isFrozen, used by
    // plan update, delete and revalidation on locked rows and by the plan response. JPQL cannot call Java, so the two
    // are kept in step by the parity tests in MilestoneAssignmentQueriesTest; the status list itself is a single Java
    // constant (BillingMilestonePlanServiceImpl.IN_BILLING_STATUSES) bound to :inBillingStatuses by every caller.
    // Constants only (compile-time strings), so the queries below are textually identical to what they were before.
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * The occurrence that belongs to an entry: same configuration as the entry's plan, a single day equal to the entry's
     * billing date, and active. (No foreign key links an entry to its occurrence; occurrence generation creates exactly one
     * single-day occurrence per entry date, unique per configuration.)
     */
    String OCCURRENCE_OF_ENTRY = "s.billingConfiguration = c and s.periodStartDate = e.billingDate "
            + "and s.periodEndDate = e.billingDate and s.isActive = true";

    /** Billing has started for the occurrence {@code s}: it is flagged invoiced or is in one of {@code :inBillingStatuses}. */
    String BILLING_STARTED = "(s.isInvoiced = true or s.periodStatus in :inBillingStatuses)";

    /**
     * The configuration {@code c} still reserves the milestones of its plan. Two states let go of them:
     * <ul>
     *   <li>{@code billingStatus = EXPIRED} - the configuration is over (project end date or effectiveTo passed);</li>
     *   <li>{@code approvalStatus = REJECTED} - Finance has refused it, so it is not going to bill anything as it
     *       stands. A rejected configuration is normally replaced rather than corrected, and holding the milestones
     *       made the replacement impossible to create. It can still be edited back to DRAFT
     *       (BillingConfigurationServiceImpl.handleApprovalStateTransition), and it then has to re-take its milestones
     *       like any other plan - submit/approve re-check the claims, so a milestone taken meanwhile is reported there.</li>
     *   <li>{@code manuallyDeactivated = true} - an approved configuration somebody switched off. That is a terminal
     *       state, not a pause: {@code deactivateBillingConfiguration} deactivates every SCHEDULED and TAX_PENDING
     *       occurrence, {@code BillingConfigurationStatusScheduler} is told never to reactivate it, and no endpoint
     *       reactivates it either, so its remaining milestones would never be billed by it. A Finance Executive has to
     *       build the replacement from scratch, and while this one held the milestones that was impossible.</li>
     * </ul>
     * Deliberately NOT keyed on {@code billingStatus = INACTIVE}: INACTIVE is also the state of every DRAFT and
     * PENDING_APPROVAL configuration, and of an APPROVED one whose {@code effectiveFrom} is still in the future. Those
     * all intend to bill, so releasing on INACTIVE would let two configurations reserve one milestone and then both
     * bill it.
     *
     * A milestone whose billing has actually STARTED is a separate matter and is never released by any of these states -
     * see {@link #findBilledAssignments}, which ignores them all.
     */
    String CONFIGURATION_HOLDS_ITS_MILESTONES =
            "(c.billingStatus <> com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus.EXPIRED "
            + "and c.approvalStatus <> com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus.REJECTED "
            + "and c.manuallyDeactivated = false)";

    List<BillingPaymentEntry> findByMilestonePlanAndIsActiveTrueOrderBySequenceAsc(BillingMilestonePlan milestonePlan);

    List<BillingPaymentEntry> findByMilestonePlanAndIsActiveTrue(BillingMilestonePlan milestonePlan);

    List<BillingPaymentEntry> findByMilestonePlan(BillingMilestonePlan milestonePlan);

    void deleteByMilestonePlan(BillingMilestonePlan milestonePlan);

    /**
     * Active payment entries of OTHER billing configurations that already claim any of the given PMS milestones. "Other
     * live configuration" means the entry and its plan are active and the configuration still holds its milestones -
     * DRAFT, PENDING_APPROVAL and APPROVED do; EXPIRED and REJECTED do not (see
     * {@link #CONFIGURATION_HOLDS_ITS_MILESTONES}).
     *
     * A locking read (SELECT ... FOR SHARE) on purpose: MySQL's default REPEATABLE READ would otherwise answer from the
     * transaction's snapshot and miss a plan another transaction committed a moment ago.
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select e from BillingPaymentEntry e join e.milestonePlan p join p.billingConfiguration c "
            + "where e.pmsMilestoneId in :milestoneIds and e.isActive = true and p.isActive = true "
            + "and c.billingConfigurationId <> :billingConfigurationId "
            + "and " + CONFIGURATION_HOLDS_ITS_MILESTONES + " "
            + "order by e.pmsMilestoneId asc")
    List<BillingPaymentEntry> findActiveAssignmentsInOtherConfigurations(
            @Param("milestoneIds") Collection<Long> milestoneIds,
            @Param("billingConfigurationId") UUID billingConfigurationId);

    /**
     * Active entries of ONE plan whose billing occurrence has left the plan's control: the occurrence is active and either
     * invoiced or in TAX_PENDING / TAX_CALCULATED / INVOICED ({@code inBillingStatuses}). There is no foreign key from an
     * entry to its occurrence: occurrence generation creates exactly one single-day occurrence per entry on the entry's
     * billing date (unique per configuration and date), so (configuration, billing date) is the link. These entries are
     * frozen - they can be neither changed nor removed - and their milestone is billed for good.
     *
     * No production code calls this any more: plan update, delete and revalidation decide from the LOCKED occurrence rows
     * in Java (a plain read can use an older repeatable-read snapshot). It is kept as the plan-scoped statement of the same
     * definition and is exercised by the parity tests.
     */
    @Query("select e from BillingPaymentEntry e join e.milestonePlan p join p.billingConfiguration c "
            + "where p = :plan and e.isActive = true "
            + "and exists (select 1 from BillingSchedule s where " + OCCURRENCE_OF_ENTRY + " and " + BILLING_STARTED + ") "
            + "order by e.sequence asc")
    List<BillingPaymentEntry> findEntriesInBilling(
            @Param("plan") BillingMilestonePlan plan,
            @Param("inBillingStatuses") Collection<BillingPeriodStatus> inBillingStatuses);

    /**
     * Active entries of ANY billing configuration - whatever its approval or billing status, EXPIRED included - that bill one
     * of the given PMS milestones and whose occurrence is already in billing (see {@link #findEntriesInBilling}). Unlike a
     * plain reservation, a milestone that has reached billing is never handed out again, not even when its configuration
     * has since expired. Locking read for the same reason as {@link #findActiveAssignmentsInOtherConfigurations}.
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select e from BillingPaymentEntry e join e.milestonePlan p join p.billingConfiguration c "
            + "where e.pmsMilestoneId in :milestoneIds and e.isActive = true and p.isActive = true "
            + "and exists (select 1 from BillingSchedule s where " + OCCURRENCE_OF_ENTRY + " and " + BILLING_STARTED + ") "
            + "order by e.pmsMilestoneId asc")
    List<BillingPaymentEntry> findBilledAssignments(
            @Param("milestoneIds") Collection<Long> milestoneIds,
            @Param("inBillingStatuses") Collection<BillingPeriodStatus> inBillingStatuses);

    /**
     * The active milestone entries of a configuration's active plan that bill on the given date - the entry behind a
     * single-day milestone occurrence. Used right before the occurrence starts billing.
     */
    @Query("""
            select e from BillingPaymentEntry e
              join e.milestonePlan p
             where p.billingConfiguration = :configuration
               and p.isActive = true
               and e.isActive = true
               and e.billingDate = :billingDate
               and e.pmsMilestoneId is not null
            """)
    List<BillingPaymentEntry> findActiveMilestoneEntries(
            @Param("configuration") com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration configuration,
            @Param("billingDate") java.time.LocalDate billingDate);

    /**
     * Where each of the given milestones stands in billing, one row per active entry that claims it (normally one). The
     * occurrence columns are null while no occurrence exists yet (plan not approved, or still to be generated). Read-only;
     * used to show a milestone's billing state, never to decide anything.
     *
     * Same business rule as the claim queries: an EXPIRED or REJECTED configuration does not reserve a milestone
     * ({@link #findActiveAssignmentsInOtherConfigurations} excludes both), so its rows are listed only when billing has
     * started - the occurrence is flagged invoiced or is in {@code inBillingStatuses} - exactly the condition of
     * {@link #findBilledAssignments}. A milestone such a configuration has billed therefore stays unavailable, and one it
     * merely reserved is available again.
     */
    @Query("select new com.AccountReceivableManagement.repo.projectbilling_config.MilestoneAssignmentRow("
            + "e.pmsMilestoneId, c.billingConfigurationId, c.approvalStatus, c.billingStatus, "
            + "s.billingScheduleId, s.periodStatus, s.isInvoiced) "
            + "from BillingPaymentEntry e join e.milestonePlan p join p.billingConfiguration c "
            + "left join BillingSchedule s on " + OCCURRENCE_OF_ENTRY + " "
            + "where e.pmsMilestoneId in :milestoneIds and e.isActive = true and p.isActive = true "
            + "and (" + CONFIGURATION_HOLDS_ITS_MILESTONES + " or " + BILLING_STARTED + ") "
            + "order by e.pmsMilestoneId asc")
    List<MilestoneAssignmentRow> findMilestoneAssignmentRows(
            @Param("milestoneIds") Collection<Long> milestoneIds,
            @Param("inBillingStatuses") Collection<BillingPeriodStatus> inBillingStatuses);

}
