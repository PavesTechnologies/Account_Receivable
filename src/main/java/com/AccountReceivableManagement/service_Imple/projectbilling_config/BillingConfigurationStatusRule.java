package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;

import java.time.LocalDate;

/**
 * The single rule that decides a billing configuration's {@link BillingConfigurationStatus} from the calendar.
 *
 * <p>It used to be written twice - once in {@code BillingConfigurationServiceImpl.calculateBillingStatus} (applied when
 * a configuration is approved) and once inline in {@link BillingConfigurationStatusScheduler} (applied every minute
 * thereafter). The two had drifted: the scheduler tested the project end date BEFORE the effective-from dates, the
 * service tested it after, so an APPROVED configuration whose project had already ended but whose effectiveFrom was
 * still in the future was EXPIRED by one and INACTIVE by the other.
 *
 * <p>The scheduler's order is the one kept here, for two reasons. It is what the system actually did: the scheduler
 * runs every minute and overwrote the approval-time value within 60 seconds anyway. And it is the correct answer -
 * such a configuration is never going to bill, and EXPIRED (unlike INACTIVE) releases its milestones to whatever
 * configuration replaces it, see {@code BillingPaymentEntryRepository.CONFIGURATION_HOLDS_ITS_MILESTONES}.
 */
final class BillingConfigurationStatusRule {

    private BillingConfigurationStatusRule() {
    }

    /**
     * The status {@code configuration} should hold on {@code today}.
     *
     * <p>In order:
     * <ol>
     *   <li>not APPROVED, or manually deactivated -&gt; INACTIVE (neither is a calendar state; both are terminal
     *       until somebody acts);</li>
     *   <li>the project's end date has passed -&gt; EXPIRED. The project end date is the source of truth: for a
     *       Milestone Plan {@code effectiveTo} is not used at all (the schedule comes from the payment entries'
     *       billing dates), so this is the only expiry that applies to one;</li>
     *   <li>no effective-from date, or it is still in the future -&gt; INACTIVE (approved but not started);</li>
     *   <li>the configuration's own {@code effectiveTo} has passed -&gt; EXPIRED;</li>
     *   <li>otherwise ACTIVE.</li>
     * </ol>
     */
    static BillingConfigurationStatus statusOn(BillingConfiguration configuration, LocalDate today) {

        if (configuration.getApprovalStatus() != ApprovalStatus.APPROVED) {
            return BillingConfigurationStatus.INACTIVE;
        }

        if (Boolean.TRUE.equals(configuration.getManuallyDeactivated())) {
            return BillingConfigurationStatus.INACTIVE;
        }

        if (projectHasEnded(configuration, today)) {
            return BillingConfigurationStatus.EXPIRED;
        }

        if (configuration.getEffectiveFrom() == null
                || today.isBefore(configuration.getEffectiveFrom())) {
            return BillingConfigurationStatus.INACTIVE;
        }

        if (configuration.getEffectiveTo() != null
                && today.isAfter(configuration.getEffectiveTo())) {
            return BillingConfigurationStatus.EXPIRED;
        }

        return BillingConfigurationStatus.ACTIVE;
    }

    /** Whether the configuration's project has a known end date that {@code today} is past. */
    static boolean projectHasEnded(BillingConfiguration configuration, LocalDate today) {
        return configuration.getProject() != null
                && configuration.getProject().getEndDate() != null
                && today.isAfter(configuration.getProject().getEndDate());
    }
}
