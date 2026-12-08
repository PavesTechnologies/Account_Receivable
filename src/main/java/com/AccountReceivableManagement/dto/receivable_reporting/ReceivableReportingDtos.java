package com.AccountReceivableManagement.dto.receivable_reporting;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.service_Imple.receivable_reporting.ReceivableAging;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Response contracts of the customer ledger and receivables aging APIs. All money is BigDecimal (scale 2, as stored)
 * and every total is per currency - amounts in different currencies are never added together.
 */
public final class ReceivableReportingDtos {

    private ReceivableReportingDtos() {
    }

    // ------------------------------------------------------------------ aging

    /** One sent invoice on the reporting date. */
    public record AgingInvoice(UUID invoiceId, String invoiceNumber, UUID customerId, String customerName,
                               LocalDate invoiceDate, LocalDate dueDate, boolean dueDateMissing,
                               BigDecimal invoiceAmount, BigDecimal allocatedAmount, BigDecimal outstandingAmount,
                               long daysOverdue, ReceivableAging.Bucket agingBucket, String currency,
                               InvoiceStatus invoiceStatus, PaymentDtos.InvoicePaymentStatus paymentStatus,
                               LocalDate lastPaymentDate) {
        /*
         * lastPaymentDate (Phase 7, additive): the latest customer payment date among the allocations in effect on the
         * reporting date; null when nothing is applied.
         */
    }

    /** Outstanding per aging bucket for one currency. */
    public record BucketTotals(String currency, BigDecimal totalOutstanding, BigDecimal notDue,
                               BigDecimal days1To30, BigDecimal days31To60, BigDecimal days61To90,
                               BigDecimal daysAbove90, BigDecimal totalOverdue, long invoiceCount,
                               long overdueInvoiceCount) {
    }

    public record AgingSummary(LocalDate asOfDate, List<BucketTotals> totalsByCurrency) {
    }

    public record CustomerAging(UUID customerId, String customerName, String currency, BigDecimal totalOutstanding,
                                BigDecimal notDue, BigDecimal days1To30, BigDecimal days31To60,
                                BigDecimal days61To90, BigDecimal daysAbove90, BigDecimal totalOverdue,
                                long invoiceCount, long overdueInvoiceCount, LocalDate oldestOverdueDueDate,
                                long maxDaysOverdue) {
    }

    /** A page of rows plus totals over ALL matching rows (not only this page). */
    public record AgingPage<T>(LocalDate asOfDate, PagedResponse<T> page, List<BucketTotals> totalsByCurrency) {
    }

    // ------------------------------------------------------------------ ledger

    public enum LedgerTransactionType { INVOICE_GENERATED, PAYMENT_ALLOCATED, PAYMENT_UNALLOCATED, PAYMENT_REVERSED }

    /**
     * One ledger line. Sign convention: debit increases what the customer owes (invoice, undone allocation), credit
     * reduces it (allocation of a posted payment). {@code runningBalance} is the customer's receivable in this
     * currency after the line, over the full history.
     */
    public record LedgerEntry(String transactionId, UUID customerId, LocalDateTime transactionDate,
                              LedgerTransactionType transactionType, UUID invoiceId, String invoiceNumber,
                              LocalDate invoiceDate, UUID paymentId, String paymentReference, String description,
                              BigDecimal debit, BigDecimal credit, String currency, BigDecimal runningBalance,
                              String transactionStatus, String createdBy, String approvedBy,
                              String relatedTransactionId) {
    }

    /**
     * {@code openingBalanceByCurrency}: the customer's receivable before {@code fromDate} (empty without it), so a
     * filtered page still reconciles: opening + debits - credits = the last running balance.
     */
    public record LedgerPage(UUID customerId, String customerName, Map<String, BigDecimal> openingBalanceByCurrency,
                             PagedResponse<LedgerEntry> transactions) {
    }

    public record LedgerCurrencySummary(String currency, BigDecimal totalInvoiced, BigDecimal totalPostedAllocated,
                                        BigDecimal totalOutstanding, BigDecimal totalUnappliedCash,
                                        long openInvoices, long partiallyPaidInvoices, long fullyPaidInvoices,
                                        long overdueInvoices, LocalDateTime lastTransactionDate) {
    }

    /**
     * {@code customerGstin}: from the customer's most recent invoice, null when none was recorded (the client master
     * holds no GSTIN).
     */
    public record LedgerSummary(UUID customerId, String customerName, String customerGstin, String customerEmail,
                                LocalDate asOfDate, List<LedgerCurrencySummary> currencies) {
    }

    // ------------------------------------------------------------------ collection performance

    /**
     * Collection performance of one currency over [from, to] (definitions: ReceivableReportingService
     * #collectionPerformance). Ratios are null when their denominator is zero or their population empty.
     * {@code collectionRatePercent} and {@code paidByDueDatePercent} are percentages (0-100, 2 decimals).
     */
    public record CurrencyCollectionPerformance(String currency, BigDecimal openingReceivables, BigDecimal invoiced,
                                                BigDecimal cashCollected, long paymentsCollected,
                                                BigDecimal cashApplied, BigDecimal closingReceivables,
                                                BigDecimal collectionRatePercent, BigDecimal dsoDays,
                                                long invoicesSettled, BigDecimal averageDaysToPay,
                                                BigDecimal medianDaysToPay, long invoicesDue,
                                                long invoicesPaidByDueDate, BigDecimal paidByDueDatePercent) {
    }

    public record CollectionPerformance(LocalDate fromDate, LocalDate toDate, long daysInPeriod, UUID customerId,
                                        String currency, List<CurrencyCollectionPerformance> currencies) {
    }
}
