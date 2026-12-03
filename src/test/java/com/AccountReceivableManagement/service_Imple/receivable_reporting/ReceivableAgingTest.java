package com.AccountReceivableManagement.service_Imple.receivable_reporting;

import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReceivableAgingTest {

    private static final LocalDate REPORTING = LocalDate.of(2027, 1, 15);

    @ParameterizedTest(name = "{0} days overdue -> {1}")
    @CsvSource({
            "-10, NOT_DUE",
            "0, NOT_DUE",
            "1, DAYS_1_TO_30",
            "30, DAYS_1_TO_30",
            "31, DAYS_31_TO_60",
            "60, DAYS_31_TO_60",
            "61, DAYS_61_TO_90",
            "90, DAYS_61_TO_90",
            "91, DAYS_ABOVE_90",
            "400, DAYS_ABOVE_90"
    })
    void bucketBoundaries_followTheDueDate(long daysOverdue, ReceivableAging.Bucket expected) {
        LocalDate due = REPORTING.minusDays(daysOverdue);

        assertThat(ReceivableAging.bucket(due, REPORTING)).isEqualTo(expected);
        assertThat(ReceivableAging.daysOverdue(due, REPORTING)).isEqualTo(Math.max(0, daysOverdue));
    }

    @Test
    void mandatoryExample_dueOn15December_on15January_is31DaysOverdue() {
        LocalDate due = LocalDate.of(2026, 12, 15);

        assertThat(ReceivableAging.daysOverdue(due, REPORTING)).isEqualTo(31);
        assertThat(ReceivableAging.bucket(due, REPORTING)).isEqualTo(ReceivableAging.Bucket.DAYS_31_TO_60);
    }

    @Test
    void missingDueDate_isNeverOverdue() {
        assertThat(ReceivableAging.bucket(null, REPORTING)).isEqualTo(ReceivableAging.Bucket.NOT_DUE);
        assertThat(ReceivableAging.daysOverdue(null, REPORTING)).isZero();
    }

    @Test
    void bucketParameter_isParsedStrictly() {
        assertThat(ReceivableAging.Bucket.parse("days_31_to_60")).isEqualTo(ReceivableAging.Bucket.DAYS_31_TO_60);
        assertThat(ReceivableAging.Bucket.parse(" ")).isNull();
        assertThatThrownBy(() -> ReceivableAging.Bucket.parse("OVER_9000"))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Allowed: NOT_DUE");
    }
}
