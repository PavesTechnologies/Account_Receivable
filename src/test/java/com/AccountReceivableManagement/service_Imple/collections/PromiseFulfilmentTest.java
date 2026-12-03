package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PromiseFulfilmentTest {

    private static final LocalDate DEC_10 = LocalDate.of(2026, 12, 10);
    private static final LocalDate DEC_20 = LocalDate.of(2026, 12, 20);

    private static PromiseFulfilment.Installment inst(int seq, LocalDate date, String amount) {
        return new PromiseFulfilment.Installment(seq, date, new BigDecimal(amount));
    }

    private static PromiseFulfilment.Receipt paid(LocalDate on, String amount) {
        return new PromiseFulfilment.Receipt(on, on.atTime(12, 0), new BigDecimal(amount));
    }

    @Test
    void nothingReceived_beforeTheDate_isPending() {
        PromiseFulfilment.Result r = PromiseFulfilment.evaluate(List.of(inst(1, DEC_10, "200000")), List.of(),
                LocalDate.of(2026, 12, 1));
        assertThat(r.status()).isEqualTo(PromiseStatus.PENDING);
        assertThat(r.remaining()).isEqualByComparingTo("200000");
        assertThat(r.statusSince()).isNull();
    }

    @Test
    void partlyReceived_beforeTheDate_isPartiallyFulfilled_withTheRemainder() {
        PromiseFulfilment.Result r = PromiseFulfilment.evaluate(List.of(inst(1, DEC_10, "100000")),
                List.of(paid(LocalDate.of(2026, 12, 4), "50000")), LocalDate.of(2026, 12, 5));
        assertThat(r.status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
        assertThat(r.remaining()).isEqualByComparingTo("50000");
        assertThat(r.statusSince()).isEqualTo(LocalDate.of(2026, 12, 4));
    }

    @Test
    void paidOnTime_staysFulfilled_afterTheDate() {
        PromiseFulfilment.Result r = PromiseFulfilment.evaluate(List.of(inst(1, DEC_10, "200000")),
                List.of(paid(DEC_10, "200000")), LocalDate.of(2026, 12, 15));
        assertThat(r.status()).isEqualTo(PromiseStatus.FULFILLED);
        assertThat(r.missedInstallments()).isZero();
        assertThat(r.installments().get(0).fulfilledOn()).isEqualTo(DEC_10);
    }

    @Test
    void dateDayItself_isNotYetBroken_theNextDayIs() {
        List<PromiseFulfilment.Installment> one = List.of(inst(1, DEC_10, "100000"));
        assertThat(PromiseFulfilment.evaluate(one, List.of(), DEC_10).status()).isEqualTo(PromiseStatus.PENDING);
        PromiseFulfilment.Result broken = PromiseFulfilment.evaluate(one, List.of(), DEC_10.plusDays(1));
        assertThat(broken.status()).isEqualTo(PromiseStatus.BROKEN_PROMISE);
        assertThat(broken.statusSince()).isEqualTo(DEC_10.plusDays(1));
        assertThat(PromiseFulfilment.evaluate(one, List.of(paid(DEC_10, "1")), DEC_10.plusDays(1)).status())
                .as("partly paid but past the date").isEqualTo(PromiseStatus.BROKEN_PROMISE);
    }

    @Test
    void paymentAfterABrokenDate_isFulfilledLate_andTheMissIsKept() {
        PromiseFulfilment.Result r = PromiseFulfilment.evaluate(List.of(inst(1, DEC_10, "100000")),
                List.of(paid(DEC_10, "40000"), paid(LocalDate.of(2026, 12, 14), "60000")), LocalDate.of(2026, 12, 15));

        assertThat(r.status()).isEqualTo(PromiseStatus.FULFILLED_LATE);
        assertThat(r.missedInstallments()).isEqualTo(1);
        assertThat(r.statusSince()).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(r.installments().get(0).missed()).isTrue();
        assertThat(r.installments().get(0).fulfilledOn()).isEqualTo(LocalDate.of(2026, 12, 14));
    }

    @Test
    void installments_areFulfilledInPromisedDateOrder_whateverTheirInputOrder() {
        PromiseFulfilment.Result r = PromiseFulfilment.evaluate(
                List.of(inst(2, DEC_20, "100000"), inst(1, DEC_10, "100000")),
                List.of(paid(LocalDate.of(2026, 12, 9), "100000")), LocalDate.of(2026, 12, 12));

        assertThat(r.installments().get(0).installment().promisedDate()).isEqualTo(DEC_10);
        assertThat(r.installments().get(0).status()).isEqualTo(PromiseStatus.FULFILLED);
        assertThat(r.installments().get(1).status()).isEqualTo(PromiseStatus.PENDING);
        assertThat(r.status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
        assertThat(r.remaining()).isEqualByComparingTo("100000");
    }

    @Test
    void lateFirstInstallment_onTimeSecond_scheduleShowsTheMiss() {
        List<PromiseFulfilment.Installment> two = List.of(inst(1, DEC_10, "100"), inst(2, DEC_20, "100"));
        // 100 arrives on 12 Dec (first installment late), 100 on 18 Dec (second on time).
        PromiseFulfilment.Result partial = PromiseFulfilment.evaluate(two,
                List.of(paid(LocalDate.of(2026, 12, 12), "100")), LocalDate.of(2026, 12, 13));
        assertThat(partial.status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
        assertThat(partial.missedInstallments()).as("the miss survives the late payment").isEqualTo(1);
        assertThat(partial.installments().get(0).status()).isEqualTo(PromiseStatus.FULFILLED_LATE);

        PromiseFulfilment.Result done = PromiseFulfilment.evaluate(two, List.of(paid(LocalDate.of(2026, 12, 12), "100"),
                paid(LocalDate.of(2026, 12, 18), "100")), LocalDate.of(2026, 12, 21));
        assertThat(done.status()).isEqualTo(PromiseStatus.FULFILLED_LATE);
        assertThat(done.installments().get(1).status()).isEqualTo(PromiseStatus.FULFILLED);
    }

    @Test
    void receiptsApplyInPaymentDateOrder_aSplitReceiptCompletesTheNextInstallmentOnItsOwnDate() {
        List<PromiseFulfilment.Installment> two = List.of(inst(1, DEC_10, "100"), inst(2, DEC_20, "100"));
        // Listed out of order on purpose: 150 on 9 Dec, 50 on 22 Dec.
        PromiseFulfilment.Result r = PromiseFulfilment.evaluate(two,
                List.of(paid(LocalDate.of(2026, 12, 22), "50"), paid(LocalDate.of(2026, 12, 9), "150")),
                LocalDate.of(2026, 12, 23));
        assertThat(r.installments().get(0).status()).isEqualTo(PromiseStatus.FULFILLED);
        assertThat(r.installments().get(1).fulfilledOn()).isEqualTo(LocalDate.of(2026, 12, 22));
        assertThat(r.installments().get(1).status()).isEqualTo(PromiseStatus.FULFILLED_LATE);
    }

    @Test
    void overpayment_isCappedAtThePromisedAmount() {
        PromiseFulfilment.Result r = PromiseFulfilment.evaluate(List.of(inst(1, DEC_10, "100")),
                List.of(paid(DEC_10, "250")), DEC_10);
        assertThat(r.fulfilled()).isEqualByComparingTo("100");
        assertThat(r.remaining()).isEqualByComparingTo("0");
    }
}
