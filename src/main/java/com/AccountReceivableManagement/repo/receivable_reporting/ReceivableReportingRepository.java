package com.AccountReceivableManagement.repo.receivable_reporting;

import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only projections for the customer ledger and receivables aging. Nothing here writes. Every query returns
 * scalar projections (no entity graphs, no per-row queries); allocation totals are aggregated in the database.
 * <p>
 * "As of" semantics use the business timestamps written once by Payment Tracking: an invoice is a receivable from
 * its receivable's creation (dispatch); an allocation counts from {@code allocatedAt} until {@code unallocatedAt}
 * (set when it is unallocated or its payment reversed). For the current date this is exactly the ACTIVE allocations
 * of POSTED payments - the same rule as {@code PaymentAllocationRepository.sumPostedByReceivable}.
 */
@Repository
public class ReceivableReportingRepository {

    @PersistenceContext
    private EntityManager em;

    /**
     * Receivables that existed at {@code endExclusive}, with optional filters applied in the database.
     * {@code invoiceNumberLike} is a case-insensitive contains match.
     */
    public List<ReceivableRow> receivables(LocalDateTime endExclusive, UUID clientId, String currency,
                                           String invoiceNumberLike, LocalDate invoiceFrom, LocalDate invoiceTo,
                                           InvoiceStatus invoiceStatus, String search) {
        StringBuilder jpql = new StringBuilder("select new ").append(ReceivableRow.class.getName())
                .append("(r.receivableId, i.invoiceId, r.invoiceNumber, r.clientId, r.clientName, r.invoiceDate, ")
                .append("r.dueDate, r.invoiceAmount, r.currencyCode, i.status, r.createdAt, i.gstinOrTaxId, i.email) ")
                .append("from Receivable r join r.invoice i where r.createdAt < :end");
        Map<String, Object> params = new HashMap<>();
        params.put("end", endExclusive);
        if (clientId != null) {
            jpql.append(" and r.clientId = :clientId");
            params.put("clientId", clientId);
        }
        if (currency != null) {
            jpql.append(" and upper(r.currencyCode) = :currency");
            params.put("currency", currency.toUpperCase());
        }
        if (invoiceNumberLike != null) {
            jpql.append(" and upper(r.invoiceNumber) like :invoiceNumber");
            params.put("invoiceNumber", "%" + invoiceNumberLike.toUpperCase() + "%");
        }
        if (invoiceFrom != null) {
            jpql.append(" and r.invoiceDate >= :invoiceFrom");
            params.put("invoiceFrom", invoiceFrom);
        }
        if (invoiceTo != null) {
            jpql.append(" and r.invoiceDate <= :invoiceTo");
            params.put("invoiceTo", invoiceTo);
        }
        if (invoiceStatus != null) {
            jpql.append(" and i.status = :invoiceStatus");
            params.put("invoiceStatus", invoiceStatus);
        }
        if (search != null) {
            jpql.append(" and (upper(r.invoiceNumber) like :search or upper(r.clientName) like :search)");
            params.put("search", "%" + search.toUpperCase() + "%");
        }
        TypedQuery<ReceivableRow> query = em.createQuery(jpql.toString(), ReceivableRow.class);
        params.forEach(query::setParameter);
        return query.getResultList();
    }

    /**
     * Allocated amount per receivable as of {@code endExclusive}: allocations made before it and not undone before
     * it. One grouped query.
     */
    public Map<UUID, BigDecimal> allocatedAsOf(LocalDateTime endExclusive, UUID clientId) {
        String jpql = "select a.receivableId, sum(a.amount) from PaymentAllocation a, Receivable r "
                + "where r.receivableId = a.receivableId and a.allocatedAt < :end "
                + "and (a.unallocatedAt is null or a.unallocatedAt >= :end) "
                + (clientId != null ? "and r.clientId = :clientId " : "")
                + "group by a.receivableId";
        TypedQuery<Object[]> query = em.createQuery(jpql, Object[].class).setParameter("end", endExclusive);
        if (clientId != null) {
            query.setParameter("clientId", clientId);
        }
        Map<UUID, BigDecimal> result = new HashMap<>();
        for (Object[] row : query.getResultList()) {
            result.put((UUID) row[0], (BigDecimal) row[1]);
        }
        return result;
    }

    /**
     * Customer TDS settled per receivable as of {@code endExclusive}: deductions accepted before it and not reversed
     * before it (the {@link #allocatedAsOf} rule applied to {@code CustomerTdsDeduction}). Claims awaiting acceptance
     * and rejected claims never settled anything; rows recorded before acceptance existed settle from recorded_at.
     * One grouped query.
     */
    public Map<UUID, BigDecimal> tdsSettledAsOf(LocalDateTime endExclusive, UUID clientId) {
        String jpql = "select t.receivableId, sum(t.deductedAmount) from CustomerTdsDeduction t "
                + "where t.status in (com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE, "
                + "com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.REVERSED) "
                + "and coalesce(t.acceptedAt, t.recordedAt) < :end and (t.reversedAt is null or t.reversedAt >= :end) "
                + (clientId != null ? "and t.clientId = :clientId " : "")
                + "group by t.receivableId";
        TypedQuery<Object[]> query = em.createQuery(jpql, Object[].class).setParameter("end", endExclusive);
        if (clientId != null) {
            query.setParameter("clientId", clientId);
        }
        Map<UUID, BigDecimal> result = new HashMap<>();
        for (Object[] row : query.getResultList()) {
            result.put((UUID) row[0], (BigDecimal) row[1]);
        }
        return result;
    }

    /**
     * Net balance reduction per receivable from APPROVED credit notes and write-offs minus debit notes, as of
     * {@code endExclusive}: approved before it and not cancelled before it. Positive reduces, negative raises the
     * balance. One grouped query.
     */
    public Map<UUID, BigDecimal> adjustmentReductionAsOf(LocalDateTime endExclusive, UUID clientId) {
        String jpql = "select x.receivableId, sum(case when x.adjustmentType = :debit then -x.totalAmount "
                + "else x.totalAmount end) from ReceivableAdjustment x "
                + "where x.approvedAt is not null and x.approvedAt < :end "
                + "and (x.cancelledAt is null or x.cancelledAt >= :end) "
                + (clientId != null ? "and x.clientId = :clientId " : "")
                + "group by x.receivableId";
        TypedQuery<Object[]> query = em.createQuery(jpql, Object[].class).setParameter("end", endExclusive)
                .setParameter("debit", com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.DEBIT_NOTE);
        if (clientId != null) {
            query.setParameter("clientId", clientId);
        }
        Map<UUID, BigDecimal> result = new HashMap<>();
        for (Object[] row : query.getResultList()) {
            result.put((UUID) row[0], (BigDecimal) row[1]);
        }
        return result;
    }

    /** Every approved (possibly later cancelled) adjustment of a client, for the ledger. */
    public List<com.AccountReceivableManagement.entity.receivable.ReceivableAdjustment> adjustmentsOfClient(UUID clientId) {
        return em.createQuery("select x from ReceivableAdjustment x where x.clientId = :clientId and x.approvedAt is not null",
                        com.AccountReceivableManagement.entity.receivable.ReceivableAdjustment.class)
                .setParameter("clientId", clientId).getResultList();
    }

    /**
     * Accepted customer TDS already RECONCILED (certificate and tax credit verified) per receivable as of
     * {@code endExclusive}. The verification state is not versioned: a deduction counts when it is ACTIVE and RECONCILED
     * now and was reconciled (or, without a timestamp, accepted) before the reporting date.
     */
    public Map<UUID, BigDecimal> tdsReconciledAsOf(LocalDateTime endExclusive, UUID clientId) {
        String jpql = "select t.receivableId, sum(t.deductedAmount) from CustomerTdsDeduction t "
                + "where t.status = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE "
                + "and t.reconciliationStatus = com.AccountReceivableManagement.entity_enums.tax_compliance.TdsReconciliationStatus.RECONCILED "
                + "and coalesce(t.reconciledAt, t.acceptedAt, t.recordedAt) < :end "
                + (clientId != null ? "and t.clientId = :clientId " : "")
                + "group by t.receivableId";
        TypedQuery<Object[]> query = em.createQuery(jpql, Object[].class).setParameter("end", endExclusive);
        if (clientId != null) {
            query.setParameter("clientId", clientId);
        }
        Map<UUID, BigDecimal> result = new HashMap<>();
        for (Object[] row : query.getResultList()) {
            result.put((UUID) row[0], (BigDecimal) row[1]);
        }
        return result;
    }

    /** Customer TDS claims awaiting Finance acceptance now, per currency (they settle nothing yet). */
    public Map<String, BigDecimal> tdsPendingAcceptanceByCurrency(UUID clientId) {
        Map<String, BigDecimal> result = new HashMap<>();
        for (Object[] row : em.createQuery("select upper(t.currencyCode), sum(t.deductedAmount) from CustomerTdsDeduction t "
                        + "where t.clientId = :clientId and t.status = "
                        + "com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.PENDING_ACCEPTANCE "
                        + "group by upper(t.currencyCode)", Object[].class)
                .setParameter("clientId", clientId).getResultList()) {
            result.put((String) row[0], (BigDecimal) row[1]);
        }
        return result;
    }

    /** Every customer TDS deduction (any status) of a client, for the ledger. */
    public List<com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction> tdsOfClient(UUID clientId) {
        return em.createQuery("select t from CustomerTdsDeduction t where t.clientId = :clientId",
                        com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction.class)
                .setParameter("clientId", clientId).getResultList();
    }

    /**
     * The ACTIVE customer TDS deductions of the given receivables in the {@link #currentAllocationsWithPaymentDate}
     * row shape: [receivableId, amount, recordedAt, deductionDate, tdsDeductionId].
     */
    public List<Object[]> currentTdsWithDeductionDate(java.util.Collection<UUID> receivableIds) {
        List<Object[]> rows = new java.util.ArrayList<>();
        List<UUID> ids = List.copyOf(receivableIds);
        for (int from = 0; from < ids.size(); from += 500) {
            rows.addAll(em.createQuery("select t.receivableId, t.deductedAmount, coalesce(t.acceptedAt, t.recordedAt), t.deductionDate, "
                            + "t.tdsDeductionId from CustomerTdsDeduction t where t.receivableId in :ids "
                            + "and t.status = :active", Object[].class)
                    .setParameter("ids", ids.subList(from, Math.min(from + 500, ids.size())))
                    .setParameter("active", com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.ACTIVE)
                    .getResultList());
        }
        return rows;
    }

    /**
     * Latest customer payment date per receivable among the allocations in effect at {@code endExclusive} (the
     * {@link #allocatedAsOf} rule). One grouped query.
     */
    public Map<UUID, LocalDate> lastPaymentDateAsOf(LocalDateTime endExclusive, UUID clientId) {
        String jpql = "select a.receivableId, max(p.paymentDate) from PaymentAllocation a, Payment p, Receivable r "
                + "where p.paymentId = a.paymentId and r.receivableId = a.receivableId and a.allocatedAt < :end "
                + "and (a.unallocatedAt is null or a.unallocatedAt >= :end) "
                + (clientId != null ? "and r.clientId = :clientId " : "")
                + "group by a.receivableId";
        TypedQuery<Object[]> query = em.createQuery(jpql, Object[].class).setParameter("end", endExclusive);
        if (clientId != null) {
            query.setParameter("clientId", clientId);
        }
        Map<UUID, LocalDate> result = new HashMap<>();
        for (Object[] row : query.getResultList()) {
            result.put((UUID) row[0], (LocalDate) row[1]);
        }
        return result;
    }

    /** Every allocation (any status) on the client's receivables, with its payment reference. */
    public List<AllocationRow> allocationsOfClient(UUID clientId) {
        return em.createQuery("select new " + AllocationRow.class.getName()
                        + "(a.paymentAllocationId, a.paymentId, a.invoiceId, a.invoiceNumber, a.receivableId, a.amount, "
                        + "a.status, a.allocatedAt, a.allocatedBy, a.unallocatedAt, a.unallocatedBy, a.unallocationReason, "
                        + "a.paymentReversalId, p.transactionReference, p.currencyCode, p.approvedBy, p.status) "
                        + "from PaymentAllocation a, Payment p, Receivable r "
                        + "where p.paymentId = a.paymentId and r.receivableId = a.receivableId and r.clientId = :clientId",
                AllocationRow.class).setParameter("clientId", clientId).getResultList();
    }

    /** Who approved each completed reversal (by reversal id). */
    public Map<UUID, String> reversalApprovers(UUID clientId) {
        Map<UUID, String> result = new HashMap<>();
        em.createQuery("select v.paymentReversalId, v.decidedBy from PaymentReversal v, Payment p "
                                + "where p.paymentId = v.paymentId and p.clientId = :clientId", Object[].class)
                .setParameter("clientId", clientId).getResultList()
                .forEach(row -> result.put((UUID) row[0], (String) row[1]));
        return result;
    }

    /**
     * Cash collected: payments that are POSTED now (a later-reversed payment drops out) with a payment date in
     * [from, to], per currency. Rows: [upper(currency), sum(amount), count].
     */
    public List<Object[]> postedPaymentsByCurrency(LocalDate from, LocalDate to, UUID clientId, String currency) {
        String jpql = "select upper(p.currencyCode), sum(p.amount), count(p) from Payment p where p.status = :posted "
                + "and p.paymentDate >= :from and p.paymentDate <= :to "
                + (clientId != null ? "and p.clientId = :clientId " : "")
                + (currency != null ? "and upper(p.currencyCode) = :currency " : "")
                + "group by upper(p.currencyCode)";
        TypedQuery<Object[]> query = em.createQuery(jpql, Object[].class).setParameter("posted", PaymentStatus.POSTED)
                .setParameter("from", from).setParameter("to", to);
        if (clientId != null) {
            query.setParameter("clientId", clientId);
        }
        if (currency != null) {
            query.setParameter("currency", currency.toUpperCase());
        }
        return query.getResultList();
    }

    /**
     * The allocations in effect now (not undone) on the given receivables, with the customer's payment date, oldest
     * allocation first - to find the payment whose allocation completed an invoice.
     * Rows: [receivableId, amount, allocatedAt, paymentDate, paymentAllocationId].
     */
    public List<Object[]> currentAllocationsWithPaymentDate(java.util.Collection<UUID> receivableIds) {
        List<Object[]> rows = new java.util.ArrayList<>();
        List<UUID> ids = List.copyOf(receivableIds);
        for (int from = 0; from < ids.size(); from += 500) {
            rows.addAll(em.createQuery("select a.receivableId, a.amount, a.allocatedAt, p.paymentDate, "
                            + "a.paymentAllocationId from PaymentAllocation a, Payment p where p.paymentId = a.paymentId "
                            + "and a.receivableId in :ids and a.unallocatedAt is null and a.status = :active "
                            + "and p.status = :posted order by a.allocatedAt, a.paymentAllocationId", Object[].class)
                    .setParameter("ids", ids.subList(from, Math.min(from + 500, ids.size())))
                    .setParameter("active", PaymentAllocationStatus.ACTIVE)
                    .setParameter("posted", PaymentStatus.POSTED).getResultList());
        }
        return rows;
    }

    /**
     * Unapplied (on-account) cash of a client per currency: POSTED payments minus their ACTIVE allocations. Never part
     * of any invoice balance.
     */
    public Map<String, BigDecimal> unappliedByCurrency(UUID clientId) {
        Map<String, BigDecimal> result = new HashMap<>();
        em.createQuery("select upper(p.currencyCode), sum(p.amount) from Payment p where p.clientId = :clientId "
                                + "and p.status = :posted group by upper(p.currencyCode)", Object[].class)
                .setParameter("clientId", clientId).setParameter("posted", PaymentStatus.POSTED).getResultList()
                .forEach(row -> result.merge((String) row[0], (BigDecimal) row[1], BigDecimal::add));
        em.createQuery("select upper(p.currencyCode), sum(a.amount) from PaymentAllocation a, Payment p "
                                + "where p.paymentId = a.paymentId and p.clientId = :clientId and p.status = :posted "
                                + "and a.status = :active group by upper(p.currencyCode)", Object[].class)
                .setParameter("clientId", clientId).setParameter("posted", PaymentStatus.POSTED)
                .setParameter("active", PaymentAllocationStatus.ACTIVE).getResultList()
                .forEach(row -> result.merge((String) row[0], ((BigDecimal) row[1]).negate(), BigDecimal::add));
        return result;
    }
}
