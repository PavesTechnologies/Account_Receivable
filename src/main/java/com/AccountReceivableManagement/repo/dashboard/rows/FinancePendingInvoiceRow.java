package com.AccountReceivableManagement.repo.dashboard.rows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * An invoice waiting for approval. It has no receivable yet: a receivable row
 * is only created once the invoice has been sent.
 */
public record FinancePendingInvoiceRow(
        UUID invoiceId,
        String invoiceNumber,
        UUID clientId,
        String clientName,
        String projectName,
        LocalDate invoiceDate,
        LocalDate dueDate,
        String currency,
        BigDecimal grandTotal) {
}
