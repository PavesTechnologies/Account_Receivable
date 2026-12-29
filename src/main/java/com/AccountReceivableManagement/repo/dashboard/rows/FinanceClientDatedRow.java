package com.AccountReceivableManagement.repo.dashboard.rows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** A per-client money total for one document date in one currency. */
public record FinanceClientDatedRow(
        UUID clientId,
        String clientName,
        LocalDate date,
        String currency,
        BigDecimal amount,
        long count) {
}
