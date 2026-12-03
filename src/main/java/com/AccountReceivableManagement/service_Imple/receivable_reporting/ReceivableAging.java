package com.AccountReceivableManagement.service_Imple.receivable_reporting;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * Due-date aging of an outstanding invoice amount on a reporting date - never by invoice date.
 * <pre>
 * daysOverdue = reportingDate - dueDate      (calendar days)
 *   <= 0      NOT_DUE        (due on or after the reporting date)
 *   1..30     DAYS_1_TO_30
 *   31..60    DAYS_31_TO_60
 *   61..90    DAYS_61_TO_90
 *   > 90      DAYS_ABOVE_90
 * </pre>
 * An invoice without a due date cannot be overdue: it is NOT_DUE and flagged by the caller.
 */
public final class ReceivableAging {

    public enum Bucket {
        NOT_DUE, DAYS_1_TO_30, DAYS_31_TO_60, DAYS_61_TO_90, DAYS_ABOVE_90;

        /** Strict parse of a request parameter. */
        public static Bucket parse(String value) {
            if (value == null || value.isBlank()) {
                return null;
            }
            try {
                return Bucket.valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler
                        .ValidationException("Invalid agingBucket '" + value + "'. Allowed: NOT_DUE, DAYS_1_TO_30, "
                        + "DAYS_31_TO_60, DAYS_61_TO_90, DAYS_ABOVE_90.");
            }
        }
    }

    private ReceivableAging() {
    }

    /** Days past due on the reporting date; 0 when not due or without a due date (never negative). */
    public static long daysOverdue(LocalDate dueDate, LocalDate reportingDate) {
        if (dueDate == null) {
            return 0;
        }
        return Math.max(0, ChronoUnit.DAYS.between(dueDate, reportingDate));
    }

    public static Bucket bucket(LocalDate dueDate, LocalDate reportingDate) {
        long days = daysOverdue(dueDate, reportingDate);
        if (days <= 0) {
            return Bucket.NOT_DUE;
        }
        if (days <= 30) {
            return Bucket.DAYS_1_TO_30;
        }
        if (days <= 60) {
            return Bucket.DAYS_31_TO_60;
        }
        if (days <= 90) {
            return Bucket.DAYS_61_TO_90;
        }
        return Bucket.DAYS_ABOVE_90;
    }
}
