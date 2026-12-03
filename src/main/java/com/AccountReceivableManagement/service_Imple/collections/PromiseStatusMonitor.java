package com.AccountReceivableManagement.service_Imple.collections;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Writes the derived status transitions of OPEN commitment schedules to their audit history, so that a missed date
 * (PENDING -> BROKEN_PROMISE) and a later recovery (-> FULFILLED_LATE) are on record even when nobody touches the
 * schedule. Transitions caused by Payment Tracking (posting, unallocating, reversing) are picked up on the next run;
 * each event states the date the status took effect. Read-only towards accounting: it writes only
 * {@code payment_promise.last_observed_status} and {@code payment_promise_event}. Never contacts the customer.
 * Off with {@code ar.collections.promise-status.enabled=false}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "ar.collections.promise-status", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class PromiseStatusMonitor {

    private final PaymentPromiseService promiseService;

    @Scheduled(cron = "${ar.collections.promise-status.cron:0 10 * * * *}")
    public void recordTransitions() {
        int recorded = 0;
        int failed = 0;
        try {
            for (UUID id : promiseService.openPromiseIds()) {
                try {
                    recorded += promiseService.recordStatusChange(id) ? 1 : 0;
                } catch (RuntimeException ex) {
                    failed++;
                    log.warn("[PromiseStatus] schedule {} skipped: {}", id, ex.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException ex) {
            log.error("[PromiseStatus] run aborted: {}", ex.getClass().getSimpleName());
            return;
        }
        if (recorded > 0 || failed > 0) {
            log.info("[PromiseStatus] recorded {} status transition(s), {} schedule(s) skipped.", recorded, failed);
        }
    }
}
