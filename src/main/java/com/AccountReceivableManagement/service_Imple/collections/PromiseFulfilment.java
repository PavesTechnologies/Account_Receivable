package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure fulfilment calculation of a commitment schedule from the individual receipts attributed to it.
 * <ol>
 *   <li>Receipts (posted allocations made to the invoice while the schedule was open; see
 *       {@link PaymentPromiseService}) are taken in the order the customer paid ({@code receivedOn}, then the
 *       allocation time) and fill the installments in promised-date order.</li>
 *   <li>An installment is complete on the {@code receivedOn} date of the receipt that covered its last unit.</li>
 *   <li>Installment status on the business date: complete on or before its date = FULFILLED; complete after it =
 *       FULFILLED_LATE; not complete and its date passed = BROKEN_PROMISE; partly covered = PARTIALLY_FULFILLED;
 *       otherwise PENDING. An installment is <i>missed</i> when it is BROKEN_PROMISE or FULFILLED_LATE - that fact
 *       survives a later payment.</li>
 *   <li>Schedule status: every installment complete = FULFILLED, or FULFILLED_LATE when any was late; otherwise any
 *       BROKEN_PROMISE = BROKEN_PROMISE; anything received = PARTIALLY_FULFILLED; otherwise PENDING.</li>
 * </ol>
 * A promise date is kept on the day it falls: an installment is broken only from the following day.
 */
public final class PromiseFulfilment {

    private PromiseFulfilment() {
    }

    public record Installment(int sequence, LocalDate promisedDate, BigDecimal amount) {
    }

    /** Money received for the schedule: {@code receivedOn} is the customer's payment date. */
    public record Receipt(LocalDate receivedOn, LocalDateTime recordedAt, BigDecimal amount) {
    }

    public record InstallmentResult(Installment installment, BigDecimal fulfilled, BigDecimal remaining,
                                    PromiseStatus status, LocalDate fulfilledOn, boolean missed) {
    }

    /**
     * {@code statusSince}: when the current status began, as far as the data shows (completion date, first broken
     * day, latest receipt date); null for PENDING.
     */
    public record Result(PromiseStatus status, BigDecimal promised, BigDecimal fulfilled, BigDecimal remaining,
                         List<InstallmentResult> installments, int missedInstallments, LocalDate statusSince) {
    }

    public static Result evaluate(List<Installment> installments, List<Receipt> receipts, LocalDate today) {
        List<Installment> ordered = new ArrayList<>(installments);
        ordered.sort(Comparator.comparing(Installment::promisedDate).thenComparingInt(Installment::sequence));
        List<Receipt> paid = new ArrayList<>(receipts.stream().filter(r -> r.amount() != null && r.amount().signum() > 0).toList());
        paid.sort(Comparator.comparing(Receipt::receivedOn)
                .thenComparing(Receipt::recordedAt, Comparator.nullsFirst(Comparator.naturalOrder())));

        int n = ordered.size();
        BigDecimal[] covered = new BigDecimal[n];
        LocalDate[] completedOn = new LocalDate[n];
        java.util.Arrays.fill(covered, BigDecimal.ZERO);
        LocalDate lastApplied = null;
        int next = 0;
        for (Receipt r : paid) {
            BigDecimal left = r.amount();
            while (left.signum() > 0 && next < n) {
                BigDecimal take = left.min(ordered.get(next).amount().subtract(covered[next]));
                covered[next] = covered[next].add(take);
                left = left.subtract(take);
                lastApplied = r.receivedOn();
                if (covered[next].compareTo(ordered.get(next).amount()) == 0) {
                    completedOn[next] = r.receivedOn();
                    next++;
                }
            }
        }

        BigDecimal promised = BigDecimal.ZERO;
        BigDecimal applied = BigDecimal.ZERO;
        boolean allComplete = n > 0;
        boolean anyLate = false;
        int missed = 0;
        LocalDate firstBrokenDay = null;
        LocalDate lastCompleted = null;
        List<InstallmentResult> results = new ArrayList<>(n);
        for (int k = 0; k < n; k++) {
            Installment i = ordered.get(k);
            BigDecimal remaining = i.amount().subtract(covered[k]);
            PromiseStatus status;
            if (remaining.signum() == 0) {
                boolean late = completedOn[k].isAfter(i.promisedDate());
                status = late ? PromiseStatus.FULFILLED_LATE : PromiseStatus.FULFILLED;
                anyLate |= late;
                lastCompleted = completedOn[k];
            } else if (i.promisedDate().isBefore(today)) {
                status = PromiseStatus.BROKEN_PROMISE;
                LocalDate brokenFrom = i.promisedDate().plusDays(1);
                firstBrokenDay = firstBrokenDay == null || brokenFrom.isBefore(firstBrokenDay) ? brokenFrom : firstBrokenDay;
            } else {
                status = covered[k].signum() > 0 ? PromiseStatus.PARTIALLY_FULFILLED : PromiseStatus.PENDING;
            }
            boolean isMissed = status == PromiseStatus.BROKEN_PROMISE || status == PromiseStatus.FULFILLED_LATE;
            missed += isMissed ? 1 : 0;
            allComplete &= remaining.signum() == 0;
            promised = promised.add(i.amount());
            applied = applied.add(covered[k]);
            results.add(new InstallmentResult(i, covered[k], remaining, status, completedOn[k], isMissed));
        }

        PromiseStatus status;
        LocalDate since;
        if (allComplete) {
            status = anyLate ? PromiseStatus.FULFILLED_LATE : PromiseStatus.FULFILLED;
            since = lastCompleted;
        } else if (firstBrokenDay != null) {
            status = PromiseStatus.BROKEN_PROMISE;
            since = firstBrokenDay;
        } else if (applied.signum() > 0) {
            status = PromiseStatus.PARTIALLY_FULFILLED;
            since = lastApplied;
        } else {
            status = PromiseStatus.PENDING;
            since = null;
        }
        return new Result(status, promised, applied, promised.subtract(applied), results, missed, since);
    }
}
