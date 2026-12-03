package com.AccountReceivableManagement.repo.receivable_reporting;

import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/** One allocation with its payment reference, for the ledger. */
public record AllocationRow(UUID allocationId, UUID paymentId, UUID invoiceId, String invoiceNumber,
                            UUID receivableId, BigDecimal amount, PaymentAllocationStatus status,
                            LocalDateTime allocatedAt, String allocatedBy, LocalDateTime unallocatedAt,
                            String unallocatedBy, String unallocationReason, UUID paymentReversalId,
                            String transactionReference, String currencyCode, String paymentApprovedBy,
                            PaymentStatus paymentStatus) {
}
