package com.AccountReceivableManagement.repo.projectbilling_config;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingRecurringConfiguration;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingScheduleType;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BillingScheduleRepository extends JpaRepository<BillingSchedule, UUID> {

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("SELECT s FROM BillingSchedule s WHERE s.billingScheduleId = :billingScheduleId")
        Optional<BillingSchedule> findByIdForUpdate(@Param("billingScheduleId") UUID billingScheduleId);

    List<BillingSchedule> findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(
            BillingConfiguration billingConfiguration);

    /** Every occurrence of the configuration, active or not. */
    List<BillingSchedule> findByBillingConfiguration(BillingConfiguration billingConfiguration);

    /**
     * The configuration's active occurrences, each row locked (SELECT ... FOR UPDATE) until the surrounding transaction
     * ends, in ascending id order. A locking read returns the latest COMMITTED row, not the transaction's repeatable-read
     * snapshot, so the status read here is current. The occurrence scheduler locks one row of this set at a time
     * ({@link #findByIdForUpdate}) before moving it SCHEDULED -> TAX_PENDING, so a plan edit that holds these locks and one
     * transition are serialised, and because the scheduler never holds a second lock there is no lock cycle.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from BillingSchedule s where s.billingConfiguration = :configuration and s.isActive = true "
            + "order by s.billingScheduleId asc")
    List<BillingSchedule> findActiveByConfigurationForUpdate(@Param("configuration") BillingConfiguration configuration);

    List<BillingSchedule> findByRecurringConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(
            BillingRecurringConfiguration recurringConfiguration);

    List<BillingSchedule> findByBillingConfigurationAndScheduleTypeAndIsActiveTrueOrderByPeriodNumberAsc(
            BillingConfiguration billingConfiguration,
            BillingScheduleType scheduleType);

    List<BillingSchedule> findByRecurringConfigurationAndScheduleTypeAndIsActiveTrueOrderByPeriodNumberAsc(
            BillingRecurringConfiguration recurringConfiguration,
            BillingScheduleType scheduleType);

    Optional<BillingSchedule> findByBillingConfigurationAndPeriodNumberAndIsActiveTrue(
            BillingConfiguration billingConfiguration,
            Integer periodNumber);

    Optional<BillingSchedule> findByRecurringConfigurationAndPeriodNumberAndIsActiveTrue(
            BillingRecurringConfiguration recurringConfiguration,
            Integer periodNumber);

    List<BillingSchedule> findByBillingConfigurationAndPeriodStatusAndIsActiveTrue(
            BillingConfiguration billingConfiguration,
            BillingPeriodStatus periodStatus);

    List<BillingSchedule> findByRecurringConfigurationAndPeriodStatusAndIsActiveTrue(
            BillingRecurringConfiguration recurringConfiguration,
            BillingPeriodStatus periodStatus);

    boolean existsByBillingConfigurationAndPeriodNumberAndIsActiveTrue(
            BillingConfiguration billingConfiguration,
            Integer periodNumber);

    boolean existsByRecurringConfigurationAndPeriodNumberAndIsActiveTrue(
            BillingRecurringConfiguration recurringConfiguration,
            Integer periodNumber);

    void deleteByBillingConfiguration(BillingConfiguration billingConfiguration);

    void deleteByRecurringConfiguration(BillingRecurringConfiguration recurringConfiguration);

    List<BillingSchedule> findByTaxStatusAndIsActiveTrue(BillingPeriodStatus taxStatus);

    List<BillingSchedule> findByPeriodStatusAndIsActiveTrue(BillingPeriodStatus periodStatus);

    /**
     * Active occurrences in any of {@code periodStatuses}, with everything the
     * occurrence listing displays already loaded.
     *
     * <p>The Tax Calculation workspace wants three period statuses at once. Asking
     * for them one at a time is three round trips for the same rows; worse, the
     * listing's display fields (project, client, currency, tax region) hang off
     * the configuration, which is LAZY, so without these fetch joins every row
     * costs further queries of its own.</p>
     *
     * <p>Every join here is to-one, so they do not multiply rows. Never add a
     * to-many fetch join: duplicates would appear and Hibernate could no longer
     * page the query in SQL.</p>
     */
    @Query("SELECT s FROM BillingSchedule s "
            + "LEFT JOIN FETCH s.billingConfiguration c "
            + "LEFT JOIN FETCH c.project "
            + "LEFT JOIN FETCH c.client "
            + "LEFT JOIN FETCH c.currency "
            + "LEFT JOIN FETCH c.taxRegion "
            + "LEFT JOIN FETCH s.recurringConfiguration "
            + "WHERE s.isActive = true AND s.periodStatus IN :periodStatuses")
    List<BillingSchedule> findActiveByPeriodStatusInWithDisplayFields(
            @Param("periodStatuses") java.util.Collection<BillingPeriodStatus> periodStatuses);

    List<BillingSchedule> findByPeriodStatusAndTaxStatusAndIsActiveTrue(
            BillingPeriodStatus periodStatus,
            BillingPeriodStatus taxStatus);

    List<BillingSchedule> findByBillingConfigurationAndTaxStatusAndIsActiveTrue(
            BillingConfiguration billingConfiguration,
            BillingPeriodStatus taxStatus);

    List<BillingSchedule> findByRecurringConfigurationAndTaxStatusAndIsActiveTrue(
            BillingRecurringConfiguration recurringConfiguration,
            BillingPeriodStatus taxStatus);

    List<BillingSchedule> findByBillingDateBeforeAndTaxStatusAndIsActiveTrue(
            LocalDate billingDate,
            BillingPeriodStatus taxStatus);

    List<BillingSchedule> findByBillingDateLessThanEqualAndTaxStatusAndIsActiveTrue(
            LocalDate billingDate,
            BillingPeriodStatus taxStatus);

    /**
     * Due occurrences still awaiting the SCHEDULED -> TAX_PENDING transition:
     * billing date on or before {@code billingDate} - today's and any missed
     * earlier ones alike - in the given period and tax status.
     */
    List<BillingSchedule> findByBillingDateLessThanEqualAndPeriodStatusAndTaxStatusAndIsActiveTrue(
            LocalDate billingDate,
            BillingPeriodStatus periodStatus,
            BillingPeriodStatus taxStatus);

    List<BillingSchedule> findByBillingConfigurationAndPeriodStatusAndTaxStatusAndIsActiveTrue(
            BillingConfiguration billingConfiguration,
            BillingPeriodStatus periodStatus,
            BillingPeriodStatus taxStatus);

    List<BillingSchedule> findByRecurringConfigurationAndPeriodStatusAndTaxStatusAndIsActiveTrue(
            BillingRecurringConfiguration recurringConfiguration,
            BillingPeriodStatus periodStatus,
            BillingPeriodStatus taxStatus);

    boolean existsByBillingConfigurationAndPeriodStartDateAndPeriodEndDateAndIsActiveTrue(
            BillingConfiguration billingConfiguration,
            LocalDate periodStartDate,
            LocalDate periodEndDate);

    /**
     * Active or inactive: {@code uk_billing_schedule_period} spans
     * (configuration, period start, period end) regardless of {@code isActive},
     * so duplicate protection must see soft-deleted rows too.
     */
    java.util.Optional<BillingSchedule> findByBillingConfigurationAndPeriodStartDateAndPeriodEndDate(
            BillingConfiguration billingConfiguration,
            LocalDate periodStartDate,
            LocalDate periodEndDate);

    boolean existsByRecurringConfigurationAndPeriodStartDateAndPeriodEndDateAndIsActiveTrue(
            BillingRecurringConfiguration recurringConfiguration,
            LocalDate periodStartDate,
            LocalDate periodEndDate);

    /**
     * Monitoring: due, unbilled occurrences of approved AUTOMATIC
     * configurations still without an automatic billing run - the same
     * filter as {@link #findDueOccurrenceIdsWithoutAutomaticRun}, counted.
     */
    @Query("SELECT COUNT(s) FROM BillingSchedule s JOIN s.billingConfiguration c "
            + "WHERE c.approvalStatus = :approvalStatus "
            + "AND c.invoiceGenerationType = :invoiceGenerationType "
            + "AND c.manuallyDeactivated = false "
            + "AND s.isActive = true AND s.isInvoiced = false "
            + "AND s.billingDate <= :asOf "
            + "AND s.periodStatus IN :periodStatuses "
            + "AND NOT EXISTS (SELECT r.automaticBillingRunId FROM AutomaticBillingRun r "
            + "                WHERE r.billingScheduleId = s.billingScheduleId)")
    long countDueOccurrencesWithoutAutomaticRun(
            @Param("asOf") LocalDate asOf,
            @Param("approvalStatus") com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus approvalStatus,
            @Param("invoiceGenerationType") com.AccountReceivableManagement.entity_enums.projectbilling_config.InvoiceGenerationType invoiceGenerationType,
            @Param("periodStatuses") java.util.Collection<BillingPeriodStatus> periodStatuses);

    /**
     * Due, unbilled occurrences of approved AUTOMATIC configurations that have
     * no automatic billing run yet - the automatic billing scheduler's work
     * list, oldest billing date first. One query, ids only, bounded by
     * {@code page}; the configuration filters run in the database. Manually
     * deactivated configurations are excluded (their open occurrences are
     * also deactivated). Occurrences with a run of any status - including a
     * FAILED one - are not returned: a failure is retried through its run,
     * never by creating another. Occurrences billed before
     * {@code earliestBillingDate} are left out (backfill window).
     */
    @Query("SELECT s.billingScheduleId FROM BillingSchedule s JOIN s.billingConfiguration c "
            + "WHERE c.approvalStatus = :approvalStatus "
            + "AND c.invoiceGenerationType = :invoiceGenerationType "
            + "AND c.manuallyDeactivated = false "
            + "AND s.isActive = true AND s.isInvoiced = false "
            + "AND s.billingDate <= :asOf AND s.billingDate >= :earliestBillingDate "
            + "AND s.periodStatus IN :periodStatuses "
            + "AND NOT EXISTS (SELECT r.automaticBillingRunId FROM AutomaticBillingRun r "
            + "                WHERE r.billingScheduleId = s.billingScheduleId) "
            + "ORDER BY s.billingDate ASC, s.billingScheduleId ASC")
    List<UUID> findDueOccurrenceIdsWithoutAutomaticRun(
            @Param("asOf") LocalDate asOf,
            @Param("earliestBillingDate") LocalDate earliestBillingDate,
            @Param("approvalStatus") com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus approvalStatus,
            @Param("invoiceGenerationType") com.AccountReceivableManagement.entity_enums.projectbilling_config.InvoiceGenerationType invoiceGenerationType,
            @Param("periodStatuses") java.util.Collection<BillingPeriodStatus> periodStatuses,
            org.springframework.data.domain.Pageable page);
}
