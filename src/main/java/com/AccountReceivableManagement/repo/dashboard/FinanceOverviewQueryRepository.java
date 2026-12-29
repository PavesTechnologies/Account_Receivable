package com.AccountReceivableManagement.repo.dashboard;

import com.AccountReceivableManagement.entity_enums.client.RecordStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceAmountByKeyCurrencyRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceClientDatedRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceDatedTotalRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinancePendingInvoiceRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceReceivableRow;
import com.AccountReceivableManagement.repo.dashboard.rows.FinanceSettlementRow;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Aggregate queries behind the Financial Overview's AR section.
 *
 * <p>Nothing here is restricted to one currency, and nothing here converts.
 * Every money query instead carries the currency and the document date out with
 * the amount, and the caller converts each row into the reporting currency at
 * the rate approved for that date. Amounts in different currencies, or on days
 * with different rates, are therefore never summed before conversion - which is
 * exactly why the totals are grouped by date and currency rather than rolled up
 * in SQL.
 *
 * <p>Balances are never read from {@code Receivable.outstandingBalance}: that
 * field is the balance right now, and this dashboard has to answer "what was
 * outstanding on 30 September". Instead a receivable's original amount is
 * reduced by the allocations and adjustments that had been applied by the date
 * in question.
 */
@Repository
public class FinanceOverviewQueryRepository {

    private static final String ROWS = "com.AccountReceivableManagement.repo.dashboard.rows.";

    /** An invoice counts as issued once it has cleared approval. */
    public static final Set<InvoiceStatus> ISSUED_STATUSES =
            Set.of(InvoiceStatus.APPROVED, InvoiceStatus.READY_TO_SEND, InvoiceStatus.SENT);

    @PersistenceContext
    private EntityManager em;

    // ------------------------------------------------------------------ flows

    /**
     * Issued invoices dated within [from, to], split by date and currency.
     *
     * <p>No currency filter: the caller converts each row at the rate approved
     * for its date, so a figure covers every currency billed. The split is what
     * makes that possible - amounts in different currencies, or on days with
     * different rates, cannot be added together before conversion.
     */
    public List<FinanceDatedTotalRow> sumInvoicedDated(LocalDate from, LocalDate to, UUID clientId) {
        TypedQuery<FinanceDatedTotalRow> query = em.createQuery("""
                select new %sFinanceDatedTotalRow(
                    i.invoiceDate, i.currencyCode, coalesce(sum(i.grandTotal), 0), count(i))
                from Invoice i
                where i.status in :issued
                  and i.invoiceDate between :from and :to
                  and (:clientId is null or i.clientId = :clientId)
                group by i.invoiceDate, i.currencyCode
                """.formatted(ROWS), FinanceDatedTotalRow.class);
        return query.setParameter("issued", ISSUED_STATUSES)
                .setParameter("from", from)
                .setParameter("to", to)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    /** Posted customer payments received within [from, to], split by date and currency. */
    public List<FinanceDatedTotalRow> sumCollectedDated(LocalDate from, LocalDate to, UUID clientId) {
        TypedQuery<FinanceDatedTotalRow> query = em.createQuery("""
                select new %sFinanceDatedTotalRow(
                    p.paymentDate, p.currencyCode, coalesce(sum(p.amount), 0), count(p))
                from Payment p
                where p.status = :posted
                  and p.paymentDate between :from and :to
                  and (:clientId is null or p.clientId = :clientId)
                group by p.paymentDate, p.currencyCode
                """.formatted(ROWS), FinanceDatedTotalRow.class);
        return query.setParameter("posted", PaymentStatus.POSTED)
                .setParameter("from", from)
                .setParameter("to", to)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    /** Issued invoices per client within [from, to], split by date and currency. */
    public List<FinanceClientDatedRow> sumInvoicedByClientDated(LocalDate from, LocalDate to, UUID clientId) {
        TypedQuery<FinanceClientDatedRow> query = em.createQuery("""
                select new %sFinanceClientDatedRow(
                    i.clientId, min(i.clientName), i.invoiceDate, i.currencyCode,
                    coalesce(sum(i.grandTotal), 0), count(i))
                from Invoice i
                where i.status in :issued
                  and i.invoiceDate between :from and :to
                  and (:clientId is null or i.clientId = :clientId)
                group by i.clientId, i.invoiceDate, i.currencyCode
                """.formatted(ROWS), FinanceClientDatedRow.class);
        return query.setParameter("issued", ISSUED_STATUSES)
                .setParameter("from", from)
                .setParameter("to", to)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    /** Posted payments per client within [from, to], split by date and currency. */
    public List<FinanceClientDatedRow> sumCollectedByClientDated(LocalDate from, LocalDate to, UUID clientId) {
        TypedQuery<FinanceClientDatedRow> query = em.createQuery("""
                select new %sFinanceClientDatedRow(
                    p.clientId, min(p.clientName), p.paymentDate, p.currencyCode,
                    coalesce(sum(p.amount), 0), count(p))
                from Payment p
                where p.status = :posted
                  and p.paymentDate between :from and :to
                  and (:clientId is null or p.clientId = :clientId)
                group by p.clientId, p.paymentDate, p.currencyCode
                """.formatted(ROWS), FinanceClientDatedRow.class);
        return query.setParameter("posted", PaymentStatus.POSTED)
                .setParameter("from", from)
                .setParameter("to", to)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    // --------------------------------------------------------------- balances

    /**
     * Every receivable raised on or before {@code asOf}, as originally billed.
     * The caller subtracts {@link #sumAllocatedByReceivable} and
     * {@link #sumAdjustedByReceivable} for the same date to get the balance.
     */
    public List<FinanceReceivableRow> findReceivablesRaisedBy(LocalDate asOf, UUID clientId) {
        TypedQuery<FinanceReceivableRow> query = em.createQuery("""
                select new %sFinanceReceivableRow(
                    r.receivableId, r.invoice.invoiceId, r.invoiceNumber, r.clientId, r.clientName,
                    r.projectName, r.invoiceDate, r.dueDate, r.currencyCode, r.invoiceAmount)
                from Receivable r
                where r.invoiceDate <= :asOf
                  and (:clientId is null or r.clientId = :clientId)
                """.formatted(ROWS), FinanceReceivableRow.class);
        return query.setParameter("asOf", asOf)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    /** Payment allocated against each receivable by {@code asOf}, counting posted payments only. */
    public List<FinanceAmountByKeyCurrencyRow> sumAllocatedByReceivable(LocalDate asOf, UUID clientId) {
        TypedQuery<FinanceAmountByKeyCurrencyRow> query = em.createQuery("""
                select new %sFinanceAmountByKeyCurrencyRow(
                    pa.receivableId, p.currencyCode, coalesce(sum(pa.amount), 0))
                from PaymentAllocation pa, Payment p
                where p.paymentId = pa.paymentId
                  and pa.status = :active
                  and p.status = :posted
                  and p.paymentDate <= :asOf
                  and (:clientId is null or p.clientId = :clientId)
                group by pa.receivableId, p.currencyCode
                """.formatted(ROWS), FinanceAmountByKeyCurrencyRow.class);
        return query.setParameter("active", PaymentAllocationStatus.ACTIVE)
                .setParameter("posted", PaymentStatus.POSTED)
                .setParameter("asOf", asOf)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    /**
     * Approved credit notes and write-offs less debit notes against each
     * receivable by {@code asOf}, as a reduction of the balance.
     */
    public List<FinanceAmountByKeyCurrencyRow> sumAdjustedByReceivable(LocalDate asOf, UUID clientId) {
        TypedQuery<FinanceAmountByKeyCurrencyRow> query = em.createQuery("""
                select new %sFinanceAmountByKeyCurrencyRow(
                    a.receivableId, a.currencyCode,
                    coalesce(sum(case when a.adjustmentType = :debitNote
                                      then -a.totalAmount else a.totalAmount end), 0))
                from ReceivableAdjustment a
                where a.status = :approved
                  and a.documentDate <= :asOf
                  and a.receivableId is not null
                  and (:clientId is null or a.clientId = :clientId)
                group by a.receivableId, a.currencyCode
                """.formatted(ROWS), FinanceAmountByKeyCurrencyRow.class);
        return query.setParameter("debitNote", ReceivableAdjustmentType.DEBIT_NOTE)
                .setParameter("approved", ReceivableAdjustmentStatus.APPROVED)
                .setParameter("asOf", asOf)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    // ----------------------------------------------------------------- queues

    /** Invoices sitting in the approval queue right now. */
    public List<FinanceDatedTotalRow> sumPendingApproval(UUID clientId) {
        TypedQuery<FinanceDatedTotalRow> query = em.createQuery("""
                select new %sFinanceDatedTotalRow(
                    i.invoiceDate, i.currencyCode, coalesce(sum(i.grandTotal), 0), count(i))
                from Invoice i
                where i.status = :pending
                  and (:clientId is null or i.clientId = :clientId)
                group by i.invoiceDate, i.currencyCode
                """.formatted(ROWS), FinanceDatedTotalRow.class);
        return query.setParameter("pending", InvoiceStatus.PENDING_APPROVAL)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    /** Invoices in the approval queue right now, oldest first, for the attention list. */
    public List<FinancePendingInvoiceRow> findPendingApprovalInvoices(UUID clientId, int limit) {
        TypedQuery<FinancePendingInvoiceRow> query = em.createQuery("""
                select new %sFinancePendingInvoiceRow(
                    i.invoiceId, i.invoiceNumber, i.clientId, i.clientName,
                    i.projectName, i.invoiceDate, i.dueDate, i.currencyCode, i.grandTotal)
                from Invoice i
                where i.status = :pending
                  and (:clientId is null or i.clientId = :clientId)
                order by i.invoiceDate asc
                """.formatted(ROWS), FinancePendingInvoiceRow.class);
        return query.setParameter("pending", InvoiceStatus.PENDING_APPROVAL)
                .setParameter("clientId", clientId)
                .setMaxResults(limit)
                .getResultList();
    }

    // ------------------------------------------------------------ days to pay

    /** Settled receivables and when their last posted payment landed. */
    public List<FinanceSettlementRow> findSettlements(UUID clientId) {
        TypedQuery<FinanceSettlementRow> query = em.createQuery("""
                select new %sFinanceSettlementRow(r.clientId, r.invoiceDate, max(p.paymentDate))
                from Receivable r, PaymentAllocation pa, Payment p
                where pa.receivableId = r.receivableId
                  and p.paymentId = pa.paymentId
                  and pa.status = :active
                  and p.status = :posted
                  and r.status = :settled
                  and (:clientId is null or r.clientId = :clientId)
                group by r.receivableId, r.clientId, r.invoiceDate
                """.formatted(ROWS), FinanceSettlementRow.class);
        return query.setParameter("active", PaymentAllocationStatus.ACTIVE)
                .setParameter("posted", PaymentStatus.POSTED)
                .setParameter("settled", ReceivableStatus.SETTLED)
                .setParameter("clientId", clientId)
                .getResultList();
    }

    // ----------------------------------------------------------- filter lists

    /**
     * Active clients that have AR activity - the customer filter's options.
     *
     * <p>Driven off the client master, not off the invoice, for three reasons.
     * {@code Invoice.clientName} is a snapshot copied when the invoice was
     * raised, so a renamed client would show its old name here while every
     * other screen shows the new one. Selecting from the master also gives one
     * row per client by construction: reading {@code distinct clientId,
     * clientName} off the invoice returns a renamed client twice, as two
     * dropdown entries that filter to the same customer. And only the master
     * knows whether a client is still active.
     *
     * <p>The {@code exists} clause keeps the list to clients the dashboard can
     * actually show something for: it mirrors the figures' own issued-invoice
     * test, so every option leads to a populated dashboard rather than a blank
     * one. Currency is not part of that test, because every currency is now
     * converted into the reporting currency. The cost is that a newly onboarded
     * client does not appear until their first invoice is approved.
     */
    public List<Object[]> findCustomerOptions() {
        return em.createQuery("""
                select c.clientId, c.clientName
                from Client c
                where c.status = :activeClient
                  and exists (
                      select 1 from Invoice i
                      where i.clientId = c.clientId
                        and i.status in :issued
                  )
                order by c.clientName asc
                """, Object[].class)
                .setParameter("activeClient", RecordStatus.ACTIVE)
                .setParameter("issued", ISSUED_STATUSES)
                .getResultList();
    }

    /** Zero-safe helper for callers folding an empty result. */
    public static BigDecimal zeroIfNull(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
