package com.AccountReceivableManagement.service_Imple.receivable_reporting;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos.LedgerTransactionType;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.receivable_reporting.AllocationRow;
import com.AccountReceivableManagement.repo.receivable_reporting.ReceivableReportingRepository;
import com.AccountReceivableManagement.repo.receivable_reporting.ReceivableRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Customer ledger and receivables aging - read-only reporting over the existing receivables, payments and
 * allocations. Nothing is written.
 * <p>
 * <b>Outstanding</b> of an invoice on a reporting date = its receivable's invoice amount - the allocations that were
 * in effect at the end of that day (allocated on or before it and not unallocated/reversed by then). For today that
 * is exactly the ACTIVE allocations of POSTED payments, i.e. the stored {@code Receivable.outstandingBalance} that
 * Payment Tracking maintains; unapplied cash never counts. An invoice is a receivable from its dispatch (receivable
 * creation). There is no void/cancel or credit/debit note in the system, so none is reflected.
 * <p>
 * <b>Aging</b> is by due date on the reporting date ({@link ReceivableAging}). Totals are always per currency.
 */
@Slf4j
@Service
public class ReceivableReportingService {

    private static final int MAX_PAGE_SIZE = 200;

    private final ReceivableReportingRepository repository;
    private final ClientRepository clientRepository;
    /** The business date source (server default zone, as the rest of the application). */
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public ReceivableReportingService(ReceivableReportingRepository repository, ClientRepository clientRepository) {
        this(repository, clientRepository, Clock.systemDefaultZone());
    }

    /** With an explicit clock - deterministic reporting dates in tests. */
    public ReceivableReportingService(ReceivableReportingRepository repository, ClientRepository clientRepository,
                                      Clock clock) {
        this.repository = repository;
        this.clientRepository = clientRepository;
        this.clock = clock;
    }

    /** Filters shared by the aging endpoints (already validated by {@link #filters}). */
    public record AgingFilters(LocalDate asOfDate, UUID customerId, String currency, String invoiceNumber,
                               InvoiceStatus invoiceStatus, PaymentDtos.InvoicePaymentStatus paymentStatus,
                               ReceivableAging.Bucket agingBucket, LocalDate fromDate, LocalDate toDate, String search) {
    }

    // ================================================================ validation

    public AgingFilters filters(LocalDate asOfDate, UUID customerId, String currency, String invoiceNumber,
                                String invoiceStatus, String paymentStatus, String agingBucket, LocalDate fromDate,
                                LocalDate toDate, String search) {
        LocalDate today = LocalDate.now(clock);
        LocalDate asOf = asOfDate != null ? asOfDate : today;
        if (asOf.isAfter(today)) {
            throw new GlobalExceptionHandler.ValidationException("asOfDate cannot be in the future.");
        }
        requireRange(fromDate, toDate);
        return new AgingFilters(asOf, customerId, blankToUpper(currency), blank(invoiceNumber),
                parseEnum(InvoiceStatus.class, invoiceStatus, "invoiceStatus"),
                parseEnum(PaymentDtos.InvoicePaymentStatus.class, paymentStatus, "paymentStatus"),
                ReceivableAging.Bucket.parse(agingBucket), fromDate, toDate, blank(search));
    }

    // ================================================================ core calculation

    /** Every receivable matching the filters, valued on the reporting date (settled ones included). */
    List<ReceivableReportingDtos.AgingInvoice> valued(AgingFilters f) {
        LocalDateTime end = f.asOfDate().plusDays(1).atStartOfDay();
        List<ReceivableRow> rows = repository.receivables(end, f.customerId(), f.currency(), f.invoiceNumber(),
                f.fromDate(), f.toDate(), f.invoiceStatus(), f.search());
        Map<UUID, BigDecimal> allocated = repository.allocatedAsOf(end, f.customerId());
        Map<UUID, BigDecimal> tdsSettled = repository.tdsSettledAsOf(end, f.customerId());
        Map<UUID, BigDecimal> tdsReconciled = repository.tdsReconciledAsOf(end, f.customerId());
        Map<UUID, BigDecimal> adjusted = repository.adjustmentReductionAsOf(end, f.customerId());
        Map<UUID, LocalDate> lastPaid = repository.lastPaymentDateAsOf(end, f.customerId());
        List<ReceivableReportingDtos.AgingInvoice> lines = new ArrayList<>(rows.size());
        for (ReceivableRow r : rows) {
            BigDecimal paid = allocated.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            BigDecimal tds = tdsSettled.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            // Valid customer TDS settles the invoice exactly like cash (PaymentService.recompute).
            BigDecimal adjustment = adjusted.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            // Approved credit notes / write-offs reduce, debit notes raise what is owed (PaymentService.recompute).
            BigDecimal outstanding = r.invoiceAmount().subtract(paid).subtract(tds).subtract(adjustment);
            if (outstanding.signum() < 0) {
                // Payment Tracking refuses over-allocation; reaching this means the data is inconsistent.
                log.error("[ReceivableReporting] invoice {} is over-allocated by {} on {}; reported as 0.",
                        r.invoiceNumber(), outstanding.negate(), f.asOfDate());
                outstanding = BigDecimal.ZERO;
            }
            boolean open = outstanding.signum() > 0;
            ReceivableAging.Bucket bucket = ReceivableAging.bucket(r.dueDate(), f.asOfDate());
            lines.add(new ReceivableReportingDtos.AgingInvoice(r.invoiceId(), r.invoiceNumber(), r.clientId(),
                    r.clientName(), r.invoiceDate(), r.dueDate(), r.dueDate() == null, r.invoiceAmount(), paid,
                    outstanding, open ? ReceivableAging.daysOverdue(r.dueDate(), f.asOfDate()) : 0,
                    open ? bucket : null, upper(r.currencyCode()), r.invoiceStatus(),
                    !open ? PaymentDtos.InvoicePaymentStatus.PAID
                            : paid.add(tds).add(adjustment.max(BigDecimal.ZERO)).signum() > 0
                            ? PaymentDtos.InvoicePaymentStatus.PARTIALLY_PAID
                            : PaymentDtos.InvoicePaymentStatus.OPEN,
                    lastPaid.get(r.receivableId()), tds, adjustment,
                    // accepted TDS by evidence state; never part of the (aged) cash outstanding above
                    tds.subtract(tdsReconciled.getOrDefault(r.receivableId(), BigDecimal.ZERO).min(tds)).max(BigDecimal.ZERO),
                    tdsReconciled.getOrDefault(r.receivableId(), BigDecimal.ZERO).min(tds)));
        }
        return lines;
    }

    /** Outstanding invoices matching all filters (aging bucket and payment status included). */
    private List<ReceivableReportingDtos.AgingInvoice> outstanding(AgingFilters f) {
        return valued(f).stream()
                .filter(l -> l.outstandingAmount().signum() > 0)
                .filter(l -> f.agingBucket() == null || l.agingBucket() == f.agingBucket())
                .filter(l -> f.paymentStatus() == null || l.paymentStatus() == f.paymentStatus())
                .toList();
    }

    // ================================================================ aging APIs

    @Transactional(readOnly = true)
    public ReceivableReportingDtos.AgingSummary agingSummary(AgingFilters f) {
        return new ReceivableReportingDtos.AgingSummary(f.asOfDate(), totals(outstanding(f)));
    }

    @Transactional(readOnly = true)
    public ReceivableReportingDtos.AgingPage<ReceivableReportingDtos.AgingInvoice> invoiceAging(
            AgingFilters f, int page, int size, String sortBy, String sortDirection) {
        List<ReceivableReportingDtos.AgingInvoice> lines = outstanding(f);
        return new ReceivableReportingDtos.AgingPage<>(f.asOfDate(),
                page(sorted(lines, invoiceSort(sortBy, "dueDate"), sortDirection), page, size), totals(lines));
    }

    @Transactional(readOnly = true)
    public ReceivableReportingDtos.AgingPage<ReceivableReportingDtos.AgingInvoice> overdue(
            AgingFilters f, int page, int size, String sortBy, String sortDirection) {
        List<ReceivableReportingDtos.AgingInvoice> lines = outstanding(f).stream()
                .filter(l -> l.daysOverdue() > 0).toList();
        return new ReceivableReportingDtos.AgingPage<>(f.asOfDate(),
                page(sorted(lines, invoiceSort(sortBy, "daysOverdue"), sortDirection == null ? "DESC" : sortDirection),
                        page, size), totals(lines));
    }

    @Transactional(readOnly = true)
    public ReceivableReportingDtos.AgingPage<ReceivableReportingDtos.CustomerAging> customerAging(
            AgingFilters f, int page, int size, String sortBy, String sortDirection) {
        List<ReceivableReportingDtos.AgingInvoice> lines = outstanding(f);
        Map<String, List<ReceivableReportingDtos.AgingInvoice>> groups = lines.stream().collect(Collectors.groupingBy(
                l -> l.customerId() + "|" + l.currency(), LinkedHashMap::new, Collectors.toList()));
        List<ReceivableReportingDtos.CustomerAging> customers = new ArrayList<>();
        for (List<ReceivableReportingDtos.AgingInvoice> group : groups.values()) {
            ReceivableReportingDtos.BucketTotals t = bucketTotals(group.get(0).currency(), group);
            ReceivableReportingDtos.AgingInvoice first = group.get(0);
            LocalDate oldestOverdue = group.stream().filter(l -> l.daysOverdue() > 0)
                    .map(ReceivableReportingDtos.AgingInvoice::dueDate).min(Comparator.naturalOrder()).orElse(null);
            long maxDays = group.stream().mapToLong(ReceivableReportingDtos.AgingInvoice::daysOverdue).max().orElse(0);
            customers.add(new ReceivableReportingDtos.CustomerAging(first.customerId(), first.customerName(),
                    first.currency(), t.totalOutstanding(), t.notDue(), t.days1To30(), t.days31To60(), t.days61To90(),
                    t.daysAbove90(), t.totalOverdue(), t.invoiceCount(), t.overdueInvoiceCount(), oldestOverdue, maxDays));
        }
        Comparator<ReceivableReportingDtos.CustomerAging> comparator = switch (key(sortBy, "customerName")) {
            case "CUSTOMERNAME" -> Comparator.comparing(c -> nullToEmpty(c.customerName()).toLowerCase(Locale.ROOT));
            case "TOTALOUTSTANDING" -> Comparator.comparing(ReceivableReportingDtos.CustomerAging::totalOutstanding);
            case "TOTALOVERDUE" -> Comparator.comparing(ReceivableReportingDtos.CustomerAging::totalOverdue);
            case "MAXDAYSOVERDUE" -> Comparator.comparingLong(ReceivableReportingDtos.CustomerAging::maxDaysOverdue);
            default -> throw invalidSort(sortBy, "customerName, totalOutstanding, totalOverdue, maxDaysOverdue");
        };
        return new ReceivableReportingDtos.AgingPage<>(f.asOfDate(),
                page(sorted(customers, comparator.thenComparing(ReceivableReportingDtos.CustomerAging::currency),
                        sortDirection), page, size), totals(lines));
    }

    // ================================================================ customer ledger

    @Transactional(readOnly = true)
    public ReceivableReportingDtos.LedgerPage ledger(UUID customerId, LocalDate fromDate, LocalDate toDate,
                                                    String transactionType, String currency, String invoiceNumber,
                                                    String paymentReference, int page, int size, String sortBy,
                                                    String sortDirection) {
        requireRange(fromDate, toDate);
        if (sortBy != null && !sortBy.isBlank() && !"transactionDate".equalsIgnoreCase(sortBy.trim())) {
            throw invalidSort(sortBy, "transactionDate");
        }
        LedgerTransactionType type = parseEnum(LedgerTransactionType.class, transactionType, "transactionType");
        String customerName = requireCustomer(customerId);
        List<ReceivableReportingDtos.LedgerEntry> all = ledgerEntries(customerId);

        Map<String, BigDecimal> opening = new TreeMap<>();
        if (fromDate != null) {
            LocalDateTime start = fromDate.atStartOfDay();
            for (ReceivableReportingDtos.LedgerEntry e : all) {
                if (e.transactionDate().isBefore(start)) {
                    opening.put(e.currency(), e.runningBalance());
                }
            }
        }
        String cur = blankToUpper(currency);
        String inv = blank(invoiceNumber);
        String ref = blank(paymentReference);
        List<ReceivableReportingDtos.LedgerEntry> filtered = all.stream()
                .filter(e -> fromDate == null || !e.transactionDate().isBefore(fromDate.atStartOfDay()))
                .filter(e -> toDate == null || e.transactionDate().isBefore(toDate.plusDays(1).atStartOfDay()))
                .filter(e -> type == null || e.transactionType() == type)
                .filter(e -> cur == null || cur.equals(e.currency()))
                .filter(e -> inv == null || (e.invoiceNumber() != null
                        && e.invoiceNumber().toUpperCase(Locale.ROOT).contains(inv.toUpperCase(Locale.ROOT))))
                .filter(e -> ref == null || (e.paymentReference() != null
                        && e.paymentReference().toUpperCase(Locale.ROOT).contains(ref.toUpperCase(Locale.ROOT))))
                .toList();
        if ("DESC".equals(direction(sortDirection, "ASC"))) {
            filtered = new ArrayList<>(filtered);
            java.util.Collections.reverse(filtered);
        }
        return new ReceivableReportingDtos.LedgerPage(customerId, customerName, opening, page(filtered, page, size));
    }

    @Transactional(readOnly = true)
    public ReceivableReportingDtos.LedgerSummary ledgerSummary(UUID customerId) {
        String customerName = requireCustomer(customerId);
        LocalDate today = LocalDate.now(clock);
        List<ReceivableReportingDtos.AgingInvoice> lines = valued(new AgingFilters(today, customerId, null, null,
                null, null, null, null, null, null));
        Map<String, BigDecimal> unapplied = repository.unappliedByCurrency(customerId);
        List<ReceivableReportingDtos.LedgerEntry> entries = ledgerEntries(customerId);
        Map<String, LocalDateTime> lastByCurrency = new HashMap<>();
        entries.forEach(e -> lastByCurrency.merge(e.currency(), e.transactionDate(),
                (a, b) -> a.isAfter(b) ? a : b));

        Set<String> currencies = new java.util.TreeSet<>(unapplied.keySet());
        lines.forEach(l -> currencies.add(l.currency()));
        Map<String, BigDecimal> tdsPendingAcceptance = repository.tdsPendingAcceptanceByCurrency(customerId);
        List<ReceivableReportingDtos.LedgerCurrencySummary> summaries = new ArrayList<>();
        for (String c : currencies) {
            List<ReceivableReportingDtos.AgingInvoice> ofCurrency = lines.stream().filter(l -> c.equals(l.currency())).toList();
            summaries.add(new ReceivableReportingDtos.LedgerCurrencySummary(c,
                    sum(ofCurrency, ReceivableReportingDtos.AgingInvoice::invoiceAmount),
                    sum(ofCurrency, ReceivableReportingDtos.AgingInvoice::allocatedAmount),
                    sum(ofCurrency, ReceivableReportingDtos.AgingInvoice::outstandingAmount),
                    unapplied.getOrDefault(c, BigDecimal.ZERO).max(BigDecimal.ZERO).setScale(2),
                    count(ofCurrency, PaymentDtos.InvoicePaymentStatus.OPEN),
                    count(ofCurrency, PaymentDtos.InvoicePaymentStatus.PARTIALLY_PAID),
                    count(ofCurrency, PaymentDtos.InvoicePaymentStatus.PAID),
                    ofCurrency.stream().filter(l -> l.daysOverdue() > 0).count(),
                    lastByCurrency.get(c),
                    sum(ofCurrency, ReceivableReportingDtos.AgingInvoice::tdsSettledAmount),
                    sum(ofCurrency, ReceivableReportingDtos.AgingInvoice::adjustmentAmount),
                    sum(ofCurrency, ReceivableReportingDtos.AgingInvoice::tdsPendingVerificationAmount),
                    sum(ofCurrency, ReceivableReportingDtos.AgingInvoice::tdsReconciledAmount),
                    tdsPendingAcceptance.getOrDefault(c, BigDecimal.ZERO)));
        }
        ReceivableRow latest = repository.receivables(LocalDateTime.now(clock).plusDays(1), customerId, null, null,
                        null, null, null, null).stream()
                .max(Comparator.comparing(ReceivableRow::receivableCreatedAt)).orElse(null);
        String email = clientRepository.findById(customerId).map(Client::getEmail)
                .orElse(latest != null ? latest.invoiceEmail() : null);
        return new ReceivableReportingDtos.LedgerSummary(customerId, customerName,
                latest != null ? latest.invoiceGstin() : null, email, today, summaries);
    }

    /**
     * The customer's full ledger in chronological order with running balances per currency. Built from receivables
     * (debits at dispatch) and allocations (credit at allocation; the matching debit when unallocated or reversed).
     */
    List<ReceivableReportingDtos.LedgerEntry> ledgerEntries(UUID customerId) {
        List<ReceivableRow> receivables = repository.receivables(LocalDateTime.of(9999, 1, 1, 0, 0), customerId,
                null, null, null, null, null, null);
        List<AllocationRow> allocations = repository.allocationsOfClient(customerId);
        Map<UUID, String> reversalApprovers = repository.reversalApprovers(customerId);
        Map<UUID, LocalDate> invoiceDates = receivables.stream()
                .collect(Collectors.toMap(ReceivableRow::invoiceId, r -> r.invoiceDate() != null ? r.invoiceDate()
                        : LocalDate.MIN, (a, b) -> a));

        record Raw(LocalDateTime at, int order, String id, LedgerTransactionType type, UUID invoiceId,
                   String invoiceNumber, UUID paymentId, String reference, String description, BigDecimal debit,
                   BigDecimal credit, String currency, String status, String createdBy, String approvedBy,
                   String related) {
        }
        List<Raw> raw = new ArrayList<>();
        for (ReceivableRow r : receivables) {
            raw.add(new Raw(r.receivableCreatedAt(), 0, "INV-" + r.receivableId(), LedgerTransactionType.INVOICE_GENERATED,
                    r.invoiceId(), r.invoiceNumber(), null, null, "Invoice " + r.invoiceNumber() + " issued",
                    r.invoiceAmount(), BigDecimal.ZERO, upper(r.currencyCode()),
                    r.invoiceStatus() != null ? r.invoiceStatus().name() : null, null, null, null));
        }
        for (AllocationRow a : allocations) {
            String allocationId = "ALLOC-" + a.allocationId();
            raw.add(new Raw(a.allocatedAt(), 1, allocationId, LedgerTransactionType.PAYMENT_ALLOCATED, a.invoiceId(),
                    a.invoiceNumber(), a.paymentId(), a.transactionReference(),
                    "Payment applied to invoice " + a.invoiceNumber(), BigDecimal.ZERO, a.amount(),
                    upper(a.currencyCode()), a.status().name(), a.allocatedBy(), a.paymentApprovedBy(), null));
            if (a.status() == PaymentAllocationStatus.UNALLOCATED && a.unallocatedAt() != null) {
                raw.add(new Raw(a.unallocatedAt(), 2, "UNALLOC-" + a.allocationId(),
                        LedgerTransactionType.PAYMENT_UNALLOCATED, a.invoiceId(), a.invoiceNumber(), a.paymentId(),
                        a.transactionReference(), "Allocation undone: " + nullToEmpty(a.unallocationReason()),
                        a.amount(), BigDecimal.ZERO, upper(a.currencyCode()), a.status().name(), a.unallocatedBy(),
                        null, allocationId));
            } else if (a.status() == PaymentAllocationStatus.REVERSED && a.unallocatedAt() != null) {
                raw.add(new Raw(a.unallocatedAt(), 2, "REV-" + a.allocationId(), LedgerTransactionType.PAYMENT_REVERSED,
                        a.invoiceId(), a.invoiceNumber(), a.paymentId(), a.transactionReference(),
                        nullToEmpty(a.unallocationReason()), a.amount(), BigDecimal.ZERO, upper(a.currencyCode()),
                        a.status().name(), a.unallocatedBy(),
                        a.paymentReversalId() != null ? reversalApprovers.get(a.paymentReversalId()) : null, allocationId));
            }
        }
        for (com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction t : repository.tdsOfClient(customerId)) {
            if (t.getStatus() == com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.PENDING_ACCEPTANCE
                    || t.getStatus() == com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus.REJECTED) {
                continue; // a claim Finance has not accepted (or rejected) never credited the customer
            }
            String tdsId = "TDS-" + t.getTdsDeductionId();
            String reference = "TDS u/s " + t.getSectionCode() + " (TAN " + t.getCustomerTan() + ")";
            raw.add(new Raw(t.settledFrom(), 1, tdsId, LedgerTransactionType.TDS_DEDUCTED, t.getInvoiceId(),
                    t.getInvoiceNumber(), t.getPaymentId(), reference, "Customer TDS settled on invoice "
                    + t.getInvoiceNumber() + " (TDS receivable " + t.getFinancialYear() + " " + t.getQuarter() + ")",
                    BigDecimal.ZERO, t.getDeductedAmount(), upper(t.getCurrencyCode()), t.getStatus().name(),
                    t.getRecordedBy(), t.getAcceptedBy(), null));
            if (t.getReversedAt() != null) {
                raw.add(new Raw(t.getReversedAt(), 2, "TDSREV-" + t.getTdsDeductionId(), LedgerTransactionType.TDS_REVERSED,
                        t.getInvoiceId(), t.getInvoiceNumber(), t.getPaymentId(), reference,
                        "TDS reversed: " + nullToEmpty(t.getReversalReason()), t.getDeductedAmount(), BigDecimal.ZERO,
                        upper(t.getCurrencyCode()), t.getStatus().name(), t.getReversedBy(), null, tdsId));
            }
        }
        for (com.AccountReceivableManagement.entity.receivable.ReceivableAdjustment x : repository.adjustmentsOfClient(customerId)) {
            String id = "ADJ-" + x.getReceivableAdjustmentId();
            boolean debit = x.getAdjustmentType() == com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.DEBIT_NOTE;
            LedgerTransactionType type = switch (x.getAdjustmentType()) {
                case CREDIT_NOTE -> LedgerTransactionType.CREDIT_NOTE;
                case DEBIT_NOTE -> LedgerTransactionType.DEBIT_NOTE;
                case WRITE_OFF -> LedgerTransactionType.WRITE_OFF;
            };
            raw.add(new Raw(x.getApprovedAt(), 1, id, type, x.getInvoiceId(), x.getInvoiceNumber(), null,
                    x.getAdjustmentNumber(), x.getAdjustmentType() + " " + x.getAdjustmentNumber() + ": " + x.getReason(),
                    debit ? x.getTotalAmount() : BigDecimal.ZERO, debit ? BigDecimal.ZERO : x.getTotalAmount(),
                    upper(x.getCurrencyCode()), x.getStatus().name(), x.getCreatedBy(), x.getApprovedBy(), null));
            if (x.getCancelledAt() != null) {
                raw.add(new Raw(x.getCancelledAt(), 2, "ADJCAN-" + x.getReceivableAdjustmentId(),
                        LedgerTransactionType.ADJUSTMENT_CANCELLED, x.getInvoiceId(), x.getInvoiceNumber(), null,
                        x.getAdjustmentNumber(), "Cancelled: " + nullToEmpty(x.getCancellationReason()),
                        debit ? BigDecimal.ZERO : x.getTotalAmount(), debit ? x.getTotalAmount() : BigDecimal.ZERO,
                        upper(x.getCurrencyCode()), x.getStatus().name(), x.getCancelledBy(), null, id));
            }
        }
        raw.sort(Comparator.comparing(Raw::at).thenComparingInt(Raw::order).thenComparing(Raw::id));

        Map<String, BigDecimal> running = new HashMap<>();
        List<ReceivableReportingDtos.LedgerEntry> entries = new ArrayList<>(raw.size());
        for (Raw e : raw) {
            BigDecimal balance = running.getOrDefault(e.currency(), BigDecimal.ZERO).add(e.debit()).subtract(e.credit());
            running.put(e.currency(), balance);
            LocalDate invoiceDate = e.invoiceId() != null ? invoiceDates.get(e.invoiceId()) : null;
            entries.add(new ReceivableReportingDtos.LedgerEntry(e.id(), customerId, e.at(), e.type(), e.invoiceId(),
                    e.invoiceNumber(), invoiceDate == LocalDate.MIN ? null : invoiceDate, e.paymentId(), e.reference(),
                    e.description(), e.debit(), e.credit(), e.currency(), balance, e.status(), e.createdBy(),
                    e.approvedBy(), e.related()));
        }
        return entries;
    }

    // ================================================================ collection performance

    /**
     * Collection performance over [{@code from}, {@code to}] (both inclusive, business dates in the server zone),
     * per currency - amounts in different currencies are never combined. Defaults: {@code to} = today, {@code from}
     * = the first day of {@code to}'s month. Read-only. Definitions (agreed with Finance for Phase 7):
     * <ul>
     *   <li><b>Opening / closing receivables</b>: outstanding at the start of {@code from} / end of {@code to}, by
     *       the aging rule ({@link #valued}): invoice amount minus the allocations in effect then.</li>
     *   <li><b>Invoiced</b>: invoice amount of receivables dispatched (created) in the period.</li>
     *   <li><b>Cash collected</b>: payments POSTED now with a payment date in the period (a later-reversed payment
     *       drops out, also for past periods); includes cash not yet applied.</li>
     *   <li><b>Cash applied</b>: allocations made in the period minus allocations undone (unallocated or reversed) in
     *       it - the ledger's net credit, so opening + invoiced - applied = closing.</li>
     *   <li><b>Collection rate</b> = applied / (opening + invoiced), as a percentage; null when the denominator is 0.</li>
     *   <li><b>DSO</b> (period-end) = closing / invoiced x days in the period; null when nothing was invoiced.</li>
     *   <li><b>Days to pay</b> (average, median): over invoices fully settled now whose settlement date falls in the
     *       period; settlement date = payment date of the payment whose allocation completed the invoice (allocations
     *       taken in the order they were made); days = settlement date - invoice date, at least 0. Partly paid
     *       invoices are excluded. Null when there is none.</li>
     *   <li><b>Paid by due date</b>: of the invoices due in the period, the share fully settled now with a settlement
     *       date on or before the due date; null when none was due.</li>
     * </ul>
     */
    @Transactional(readOnly = true)
    public ReceivableReportingDtos.CollectionPerformance collectionPerformance(LocalDate fromDate, LocalDate toDate,
                                                                              UUID customerId, String currencyFilter) {
        LocalDate today = LocalDate.now(clock);
        LocalDate to = toDate != null ? toDate : today;
        LocalDate from = fromDate != null ? fromDate : to.withDayOfMonth(1);
        if (to.isAfter(today)) {
            throw new GlobalExceptionHandler.ValidationException("toDate cannot be in the future.");
        }
        requireRange(from, to);
        String currency = blankToUpper(currencyFilter);
        LocalDateTime start = from.atStartOfDay();
        LocalDateTime end = to.plusDays(1).atStartOfDay();
        long days = java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1;

        List<ReceivableRow> rows = repository.receivables(end, customerId, currency, null, null, null, null, null);
        Map<UUID, BigDecimal> atStart = repository.allocatedAsOf(start, customerId);
        Map<UUID, BigDecimal> atEnd = repository.allocatedAsOf(end, customerId);
        Map<UUID, BigDecimal> tdsAtStart = repository.tdsSettledAsOf(start, customerId);
        Map<UUID, BigDecimal> tdsAtEnd = repository.tdsSettledAsOf(end, customerId);
        Map<UUID, BigDecimal> adjAtStart = repository.adjustmentReductionAsOf(start, customerId);
        Map<UUID, BigDecimal> adjAtEnd = repository.adjustmentReductionAsOf(end, customerId);
        Map<UUID, BigDecimal> adjNow = repository.adjustmentReductionAsOf(today.plusDays(1).atStartOfDay(), customerId);

        Map<String, Totals> byCurrency = new TreeMap<>();
        List<ReceivableRow> settledCandidates = new ArrayList<>();
        Map<UUID, BigDecimal> allocatedNow = new HashMap<>(repository.allocatedAsOf(today.plusDays(1).atStartOfDay(), customerId));
        repository.tdsSettledAsOf(today.plusDays(1).atStartOfDay(), customerId)
                .forEach((id, tds) -> allocatedNow.merge(id, tds, BigDecimal::add));
        for (ReceivableRow r : rows) {
            Totals t = byCurrency.computeIfAbsent(currencyKey(r), c -> new Totals());
            BigDecimal amount = r.invoiceAmount();
            BigDecimal allocatedStart = atStart.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            BigDecimal allocatedEnd = atEnd.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            BigDecimal tdsStart = tdsAtStart.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            BigDecimal tdsEnd = tdsAtEnd.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            BigDecimal adjStart = adjAtStart.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            BigDecimal adjEnd = adjAtEnd.getOrDefault(r.receivableId(), BigDecimal.ZERO);
            if (r.receivableCreatedAt().isBefore(start)) {
                t.opening = t.opening.add(amount.subtract(allocatedStart).subtract(tdsStart).subtract(adjStart)
                        .max(BigDecimal.ZERO));
            } else {
                t.invoiced = t.invoiced.add(amount);
            }
            t.closing = t.closing.add(amount.subtract(allocatedEnd).subtract(tdsEnd).subtract(adjEnd).max(BigDecimal.ZERO));
            t.adjustmentsApplied = t.adjustmentsApplied.add(adjEnd.subtract(adjStart));
            t.applied = t.applied.add(allocatedEnd.subtract(allocatedStart));
            t.tdsApplied = t.tdsApplied.add(tdsEnd.subtract(tdsStart));
            // payable after adjustments: invoice + debit notes - credit notes / write-offs (approved, in effect now)
            BigDecimal payable = amount.subtract(adjNow.getOrDefault(r.receivableId(), BigDecimal.ZERO));
            if (payable.signum() > 0 && allocatedNow.getOrDefault(r.receivableId(), BigDecimal.ZERO).compareTo(payable) >= 0) {
                settledCandidates.add(r);
            }
            if (r.dueDate() != null && !r.dueDate().isBefore(from) && !r.dueDate().isAfter(to)) {
                t.due++;
            }
        }

        Map<UUID, LocalDate> settledOn = settlementDates(settledCandidates, adjNow);
        for (ReceivableRow r : rows) {
            LocalDate settled = settledOn.get(r.receivableId());
            if (settled == null) {
                continue;
            }
            Totals t = byCurrency.get(currencyKey(r));
            if (!settled.isBefore(from) && !settled.isAfter(to) && r.invoiceDate() != null) {
                t.daysToPay.add(Math.max(0L, java.time.temporal.ChronoUnit.DAYS.between(r.invoiceDate(), settled)));
            }
            if (r.dueDate() != null && !r.dueDate().isBefore(from) && !r.dueDate().isAfter(to)
                    && !settled.isAfter(r.dueDate())) {
                t.paidByDue++;
            }
        }
        for (Object[] p : repository.postedPaymentsByCurrency(from, to, customerId, currency)) {
            Totals t = byCurrency.computeIfAbsent((String) p[0], c -> new Totals());
            t.collected = t.collected.add((BigDecimal) p[1]);
            t.payments += ((Number) p[2]).longValue();
        }

        List<ReceivableReportingDtos.CurrencyCollectionPerformance> result = new ArrayList<>();
        byCurrency.forEach((code, t) -> result.add(t.toDto(code, days)));
        return new ReceivableReportingDtos.CollectionPerformance(from, to, days, customerId, currency, result);
    }

    private static String currencyKey(ReceivableRow r) {
        String code = upper(r.currencyCode());
        return code != null ? code : "UNSPECIFIED";
    }

    /** Settlement date of each fully paid receivable: payment date of the payment whose allocation completed it. */
    private Map<UUID, LocalDate> settlementDates(List<ReceivableRow> settled, Map<UUID, BigDecimal> adjustments) {
        Map<UUID, BigDecimal> amounts = new HashMap<>();
        settled.forEach(r -> amounts.put(r.receivableId(),
                r.invoiceAmount().subtract(adjustments.getOrDefault(r.receivableId(), BigDecimal.ZERO))));
        Map<UUID, BigDecimal> running = new HashMap<>();
        Map<UUID, LocalDate> result = new HashMap<>();
        if (amounts.isEmpty()) {
            return result;
        }
        List<Object[]> settlements = new ArrayList<>(repository.currentAllocationsWithPaymentDate(amounts.keySet()));
        settlements.addAll(repository.currentTdsWithDeductionDate(amounts.keySet()));
        settlements.sort(Comparator.comparing((Object[] a) -> (LocalDateTime) a[2]).thenComparing(a -> a[4].toString()));
        for (Object[] a : settlements) {
            UUID id = (UUID) a[0];
            if (result.containsKey(id)) {
                continue;
            }
            BigDecimal total = running.merge(id, (BigDecimal) a[1], BigDecimal::add);
            if (total.compareTo(amounts.get(id)) >= 0) {
                result.put(id, a[3] != null ? (LocalDate) a[3] : ((LocalDateTime) a[2]).toLocalDate());
            }
        }
        return result;
    }

    /** Running per-currency figures of {@link #collectionPerformance}. */
    private static final class Totals {
        BigDecimal opening = BigDecimal.ZERO;
        BigDecimal invoiced = BigDecimal.ZERO;
        BigDecimal closing = BigDecimal.ZERO;
        BigDecimal applied = BigDecimal.ZERO;
        BigDecimal tdsApplied = BigDecimal.ZERO;
        BigDecimal adjustmentsApplied = BigDecimal.ZERO;
        BigDecimal collected = BigDecimal.ZERO;
        long payments;
        long due;
        long paidByDue;
        final List<Long> daysToPay = new ArrayList<>();

        ReceivableReportingDtos.CurrencyCollectionPerformance toDto(String currency, long days) {
            BigDecimal base = opening.add(invoiced);
            BigDecimal rate = base.signum() == 0 ? null
                    : applied.multiply(BigDecimal.valueOf(100)).divide(base, 2, java.math.RoundingMode.HALF_UP);
            BigDecimal dso = invoiced.signum() == 0 ? null
                    : closing.multiply(BigDecimal.valueOf(days)).divide(invoiced, 2, java.math.RoundingMode.HALF_UP);
            List<Long> sortedDays = daysToPay.stream().sorted().toList();
            BigDecimal average = sortedDays.isEmpty() ? null
                    : BigDecimal.valueOf(sortedDays.stream().mapToLong(Long::longValue).sum())
                    .divide(BigDecimal.valueOf(sortedDays.size()), 2, java.math.RoundingMode.HALF_UP);
            BigDecimal median = null;
            if (!sortedDays.isEmpty()) {
                int n = sortedDays.size();
                median = n % 2 == 1 ? BigDecimal.valueOf(sortedDays.get(n / 2)).setScale(2)
                        : BigDecimal.valueOf(sortedDays.get(n / 2 - 1) + sortedDays.get(n / 2))
                        .divide(BigDecimal.valueOf(2), 2, java.math.RoundingMode.HALF_UP);
            }
            BigDecimal byDue = due == 0 ? null
                    : BigDecimal.valueOf(paidByDue * 100).divide(BigDecimal.valueOf(due), 2, java.math.RoundingMode.HALF_UP);
            return new ReceivableReportingDtos.CurrencyCollectionPerformance(currency, opening, invoiced, collected,
                    payments, applied, closing, rate, dso, sortedDays.size(), average, median, due, paidByDue, byDue,
                    tdsApplied, adjustmentsApplied);
        }
    }

    // ================================================================ helpers

    private String requireCustomer(UUID customerId) {
        if (customerId == null) {
            throw new GlobalExceptionHandler.ValidationException("customerId is required.");
        }
        return clientRepository.findById(customerId).map(Client::getClientName).orElseGet(() ->
                repository.receivables(LocalDateTime.of(9999, 1, 1, 0, 0), customerId, null, null, null, null, null, null)
                        .stream().map(ReceivableRow::clientName).findFirst()
                        .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Customer not found.")));
    }

    private static List<ReceivableReportingDtos.BucketTotals> totals(List<ReceivableReportingDtos.AgingInvoice> lines) {
        Map<String, List<ReceivableReportingDtos.AgingInvoice>> byCurrency = lines.stream().collect(
                Collectors.groupingBy(ReceivableReportingDtos.AgingInvoice::currency, TreeMap::new, Collectors.toList()));
        List<ReceivableReportingDtos.BucketTotals> totals = new ArrayList<>();
        byCurrency.forEach((currency, group) -> totals.add(bucketTotals(currency, group)));
        return totals;
    }

    private static ReceivableReportingDtos.BucketTotals bucketTotals(String currency,
                                                                     List<ReceivableReportingDtos.AgingInvoice> lines) {
        Map<ReceivableAging.Bucket, BigDecimal> amounts = new HashMap<>();
        for (ReceivableAging.Bucket b : ReceivableAging.Bucket.values()) {
            amounts.put(b, BigDecimal.ZERO.setScale(2));
        }
        long overdue = 0;
        for (ReceivableReportingDtos.AgingInvoice l : lines) {
            amounts.merge(l.agingBucket(), l.outstandingAmount(), BigDecimal::add);
            if (l.daysOverdue() > 0) {
                overdue++;
            }
        }
        BigDecimal total = amounts.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal notDue = amounts.get(ReceivableAging.Bucket.NOT_DUE);
        return new ReceivableReportingDtos.BucketTotals(currency, total, notDue,
                amounts.get(ReceivableAging.Bucket.DAYS_1_TO_30), amounts.get(ReceivableAging.Bucket.DAYS_31_TO_60),
                amounts.get(ReceivableAging.Bucket.DAYS_61_TO_90), amounts.get(ReceivableAging.Bucket.DAYS_ABOVE_90),
                total.subtract(notDue), lines.size(), overdue);
    }

    private static Comparator<ReceivableReportingDtos.AgingInvoice> invoiceSort(String sortBy, String fallback) {
        Comparator<ReceivableReportingDtos.AgingInvoice> c = switch (key(sortBy, fallback)) {
            case "DUEDATE" -> Comparator.comparing(ReceivableReportingDtos.AgingInvoice::dueDate,
                    Comparator.nullsLast(Comparator.naturalOrder()));
            case "INVOICEDATE" -> Comparator.comparing(ReceivableReportingDtos.AgingInvoice::invoiceDate,
                    Comparator.nullsLast(Comparator.naturalOrder()));
            case "OUTSTANDINGAMOUNT" -> Comparator.comparing(ReceivableReportingDtos.AgingInvoice::outstandingAmount);
            case "DAYSOVERDUE" -> Comparator.comparingLong(ReceivableReportingDtos.AgingInvoice::daysOverdue);
            case "INVOICENUMBER" -> Comparator.comparing(ReceivableReportingDtos.AgingInvoice::invoiceNumber);
            case "CUSTOMERNAME" -> Comparator.comparing(l -> nullToEmpty(l.customerName()).toLowerCase(Locale.ROOT));
            default -> throw invalidSort(sortBy,
                    "dueDate, invoiceDate, outstandingAmount, daysOverdue, invoiceNumber, customerName");
        };
        return c.thenComparing(ReceivableReportingDtos.AgingInvoice::invoiceNumber);
    }

    private static <T> List<T> sorted(List<T> items, Comparator<T> comparator, String sortDirection) {
        List<T> copy = new ArrayList<>(items);
        copy.sort("DESC".equals(direction(sortDirection, "ASC")) ? comparator.reversed() : comparator);
        return copy;
    }

    private static <T> PagedResponse<T> page(List<T> items, int page, int size) {
        if (page < 0) {
            throw new GlobalExceptionHandler.ValidationException("page must be 0 or greater.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new GlobalExceptionHandler.ValidationException("size must be between 1 and " + MAX_PAGE_SIZE + ".");
        }
        int from = (int) Math.min((long) page * size, items.size());
        int to = Math.min(from + size, items.size());
        return PagedResponse.of(new PageImpl<>(items.subList(from, to), PageRequest.of(page, size), items.size()),
                items.subList(from, to));
    }

    private static String direction(String sortDirection, String fallback) {
        String d = sortDirection == null || sortDirection.isBlank() ? fallback : sortDirection.trim().toUpperCase(Locale.ROOT);
        if (!d.equals("ASC") && !d.equals("DESC")) {
            throw new GlobalExceptionHandler.ValidationException("sortDirection must be ASC or DESC.");
        }
        return d;
    }

    private static String key(String sortBy, String fallback) {
        return (sortBy == null || sortBy.isBlank() ? fallback : sortBy.trim()).toUpperCase(Locale.ROOT);
    }

    private static GlobalExceptionHandler.ValidationException invalidSort(String sortBy, String allowed) {
        return new GlobalExceptionHandler.ValidationException("Invalid sortBy '" + sortBy + "'. Allowed: " + allowed + ".");
    }

    private static void requireRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new GlobalExceptionHandler.ValidationException("fromDate must be on or before toDate.");
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, String name) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new GlobalExceptionHandler.ValidationException("Invalid " + name + " '" + value + "'. Allowed: "
                    + java.util.Arrays.toString(type.getEnumConstants()) + ".");
        }
    }

    private static BigDecimal sum(List<ReceivableReportingDtos.AgingInvoice> lines,
                                  Function<ReceivableReportingDtos.AgingInvoice, BigDecimal> field) {
        return lines.stream().map(field).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2);
    }

    private static long count(List<ReceivableReportingDtos.AgingInvoice> lines, PaymentDtos.InvoicePaymentStatus s) {
        return lines.stream().filter(l -> l.paymentStatus() == s).count();
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String blankToUpper(String value) {
        String v = blank(value);
        return v == null ? null : v.toUpperCase(Locale.ROOT);
    }

    private static String upper(String value) {
        return value == null ? null : value.toUpperCase(Locale.ROOT);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
