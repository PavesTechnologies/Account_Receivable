package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.dto.collections.ReminderDtos;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs Payment Reminder Management on the existing Spring scheduler: schedules automatic reminders (only when a
 * Finance Manager has switched automatic sending on in the policy), sends due reminders and retries failed ones,
 * escalates long-overdue invoices, and escalates overdue Finance reviews of customer TDS claims. Safe on several
 * instances (unique keys + send claim). Infrastructure switch:
 * {@code ar.collections.reminders.enabled=false} stops the job entirely (manual sending keeps working).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "ar.collections.reminders", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class PaymentReminderScheduler {

    private final PaymentReminderService reminderService;
    private final TdsFollowUpService tdsFollowUps;

    @Scheduled(cron = "${ar.collections.reminders.cron:0 20 * * * *}")
    public void run() {
        try {
            ReminderDtos.RunResult r = reminderService.runOnce();
            if (r.scheduled() + r.sent() + r.failed() + r.skipped() + r.escalated() + r.escalationsResolved() > 0) {
                log.info("[PaymentReminder] scheduled {}, sent {}, failed {}, skipped {}, escalated {}, "
                                + "escalations resolved {}, claimed elsewhere {}.", r.scheduled(), r.sent(), r.failed(),
                        r.skipped(), r.escalated(), r.escalationsResolved(), r.notClaimed());
            }
        } catch (RuntimeException ex) {
            log.error("[PaymentReminder] run aborted: {}", ex.getClass().getSimpleName());
        }
        try {
            // overdue Finance reviews of evidenced customer TDS claims -> Finance Manager (internal; no customer email)
            int escalated = tdsFollowUps.escalateOverdueReviews();
            if (escalated > 0) {
                log.info("[TdsFollowUp] escalated {} overdue TDS acceptance review(s).", escalated);
            }
        } catch (RuntimeException ex) {
            log.error("[TdsFollowUp] review escalation aborted: {}", ex.getClass().getSimpleName());
        }
    }
}
