package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Component
// Defaults to enabled; only the local-demo profile switches it off (seeded demo data must not be changed by the clock).
@ConditionalOnProperty(name = "ar.billing.status-schedulers.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class BillingConfigurationStatusScheduler {

    private final BillingConfigurationRepository repository;
    private final BillingScheduleRepository billingScheduleRepository;
    private final MeterRegistry registry;

//    @Scheduled(cron = "0 0 0 * * *")
    @Scheduled(cron = "0 * * * * *")
    @Transactional
    public void updateBillingConfigurationStatuses() {

        LocalDate today = LocalDate.now();

        List<BillingConfiguration> configurations =
                repository.findByApprovalStatus(
                        ApprovalStatus.APPROVED
                );

        for (BillingConfiguration config : configurations) {

            /*
             * Do not automatically reactivate manually deactivated records. Skipped rather than recalculated: the
             * status is already INACTIVE (deactivateBillingConfiguration sets it) and the row must not be written
             * again on every tick.
             */
            if (Boolean.TRUE.equals(
                    config.getManuallyDeactivated())) {

                continue;
            }

            /*
             * One shared rule with the approval-time calculation
             * (BillingConfigurationServiceImpl.calculateBillingStatus), so the two cannot drift.
             */
            BillingConfigurationStatus newStatus =
                    BillingConfigurationStatusRule.statusOn(config, today);

            BillingConfigurationStatus previousStatus = config.getBillingStatus();

            /*
             * Update only when the status actually changes.
             */
            if (previousStatus != newStatus) {

                log.info(
                        "Updating billing configuration {} status from {} to {}. " +
                                "Project: {}, Project End Date: {}, Today: {}",
                        config.getBillingConfigurationId(),
                        previousStatus,
                        newStatus,
                        config.getProject() != null
                                ? config.getProject().getProjectName()
                                : null,
                        config.getProject() != null
                                ? config.getProject().getEndDate()
                                : null,
                        today
                );

                config.setBillingStatus(newStatus);
                config.setUpdatedAt(LocalDateTime.now());

                repository.save(config);

                if (newStatus == BillingConfigurationStatus.EXPIRED) {
                    alertOnStrandedMilestoneOccurrences(config);
                }
            }
        }
    }

    /**
     * Raise an alert when a Milestone Plan configuration expires while occurrences of it are still SCHEDULED.
     *
     * <p>Those occurrences are stranded: expiry releases the configuration's milestones to any replacement
     * ({@code BillingPaymentEntryRepository.CONFIGURATION_HOLDS_ITS_MILESTONES}), and from this moment
     * {@code BillingOccurrenceTransactionServiceImpl.milestoneHoldReason} refuses to move a SCHEDULED occurrence on to
     * TAX_PENDING, so this configuration can never bill them. Occurrences already past SCHEDULED are unaffected - they
     * tax and invoice normally - which is why only SCHEDULED is counted here.
     *
     * <p>In the normal flow this never fires: PMS auto-completes a milestone on its planned due date, that date is
     * validated to fall within the project duration, and the CDC inbox (every 5s) plus
     * {@code BillingOccurrenceStatusScheduler} (every 60s) move the occurrence out of SCHEDULED the same day. It fires
     * when that chain does not complete in time - PMS auto-completion disabled or failing for a project, this service
     * down across the day the project ends, or a milestone due on the project's last day whose completion lands after
     * midnight. Without it, the revenue simply goes missing with nothing in the logs.
     *
     * <p>Alerting only: nothing is changed, and the expiry stands. Follows the {@code OperationsAlertJob} convention -
     * one WARN line plus a counter, with routing left to the log/metrics platform.
     */
    private void alertOnStrandedMilestoneOccurrences(BillingConfiguration config) {

        if (!BillingOccurrenceTransactionServiceImpl.isMilestonePlan(config)) {
            return;
        }

        List<BillingSchedule> stranded = billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(config)
                .stream()
                .filter(schedule -> schedule.getPeriodStatus() == BillingPeriodStatus.SCHEDULED)
                .toList();

        if (stranded.isEmpty()) {
            return;
        }

        log.warn("[MilestoneExpiryAlert] condition=STRANDED_MILESTONE_OCCURRENCES billingConfigurationId={} "
                        + "projectEndDate={} occurrences={} periodNumbers={}",
                config.getBillingConfigurationId(),
                config.getProject() != null ? config.getProject().getEndDate() : null,
                stranded.size(),
                stranded.stream().map(BillingSchedule::getPeriodNumber).toList());

        registry.counter("ar.billing.milestone.stranded_occurrences").increment(stranded.size());
    }
}
