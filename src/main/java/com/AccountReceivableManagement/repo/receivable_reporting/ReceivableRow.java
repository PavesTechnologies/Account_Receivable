package com.AccountReceivableManagement.repo.receivable_reporting;

import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** One receivable (sent invoice) as needed for aging and the ledger. */
public record ReceivableRow(UUID receivableId, UUID invoiceId, String invoiceNumber, UUID clientId,
                            String clientName, LocalDate invoiceDate, LocalDate dueDate, BigDecimal invoiceAmount,
                            String currencyCode, InvoiceStatus invoiceStatus, LocalDateTime receivableCreatedAt,
                            String invoiceGstin, String invoiceEmail) {
}
