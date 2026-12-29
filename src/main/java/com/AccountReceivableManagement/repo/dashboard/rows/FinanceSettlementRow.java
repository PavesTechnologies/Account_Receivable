package com.AccountReceivableManagement.repo.dashboard.rows;

import java.time.LocalDate;
import java.util.UUID;

/** A settled receivable and the date its last payment landed, for days-to-pay. */
public record FinanceSettlementRow(UUID clientId, LocalDate invoiceDate, LocalDate lastPaymentDate) {
}
