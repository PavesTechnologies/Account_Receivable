package com.AccountReceivableManagement.repo.dashboard.rows;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A money total for one document date in one currency.
 *
 * <p>The date is carried because an amount is converted at the approved rate
 * for the day the document is dated, so totals cannot be summed before the
 * conversion. The caller converts each row and then folds them into whatever
 * it needs - a period total, a month, a trend point.
 */
public record FinanceDatedTotalRow(LocalDate date, String currency, BigDecimal amount, long count) {
}
