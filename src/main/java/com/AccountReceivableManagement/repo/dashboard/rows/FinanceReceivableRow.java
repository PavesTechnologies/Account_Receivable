package com.AccountReceivableManagement.repo.dashboard.rows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One receivable as originally raised. The balance left on it at any date is
 * worked out from the payment allocations and adjustments applied by then, not
 * from the entity's current outstandingBalance.
 */
public record FinanceReceivableRow(
        UUID receivableId,
        UUID invoiceId,
        String invoiceNumber,
        UUID clientId,
        String clientName,
        String projectName,
        LocalDate invoiceDate,
        LocalDate dueDate,
        String currency,
        BigDecimal invoiceAmount) {
}
