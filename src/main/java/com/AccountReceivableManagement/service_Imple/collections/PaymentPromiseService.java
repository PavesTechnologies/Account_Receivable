package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.entity.collections.PaymentPromise;
import com.AccountReceivableManagement.entity.collections.PaymentPromiseEvent;
import com.AccountReceivableManagement.entity.collections.PaymentPromiseInstallment;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.collections.PromiseEventType;
import com.AccountReceivableManagement.entity_enums.collections.PromiseState;
import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseEventRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseInstallmentRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.payment.PaymentAllocationRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Promise-to-Pay: customer payment commitment schedules on sent invoices, with derived fulfilment.
 * <p>
 * <b>Accounting boundary.</b> A promise is not a payment. Nothing here writes to receivables, payments, allocations,
 * the ledger or aging; fulfilment is READ from the posted allocations Payment Tracking maintains
 * ({@link PaymentAllocationRepository#findPostedByReceivables}): ACTIVE allocations of POSTED payments only - draft,
 * pending, rejected or reversed payments and unapplied cash never count.
 * <p>
 * <b>Attribution.</b> A schedule is credited with exactly the allocations to its invoice that were <i>made while it
 * was open</i>: {@code createdAt < allocatedAt < closedAt}. Allocations that existed before the commitment never
 * count, so undoing or reversing one of them cannot erase a later payment's fulfilment; undoing or reversing an
 * allocation made after the commitment removes exactly that allocation's contribution. Creating a commitment and
 * every allocation change take the receivable's row lock, so the order of these timestamps is the order in which the
 * changes were committed. Successive schedules of one invoice have non-overlapping windows (a new one starts only once
 * the previous one is closed), so one allocation can never fulfil two schedules.
 * <p>
 * <b>Fulfilment</b> ({@link PromiseFulfilment}) applies those receipts, by the customer's payment date, to the
 * installments in promised-date order and is recomputed on every read. A missed date is kept: an installment paid
 * after its date is FULFILLED_LATE, not FULFILLED, and derived status transitions are written to the audit history
 * ({@link #recordStatusChange}) by every command on the schedule and by {@link PromiseStatusMonitor}.
 */
@Slf4j
@Service
public class PaymentPromiseService {

    private static final int MAX_PAGE_SIZE = 200;

    private final PaymentPromiseRepository promiseRepository;
    private final PaymentPromiseInstallmentRepository installmentRepository;
    private final PaymentPromiseEventRepository eventRepository;
    private final ReceivableRepository receivableRepository;
    private final InvoiceRepository invoiceRepository;
    private final ClientRepository clientRepository;
    private final PaymentAllocationRepository allocationRepository;
    private final IncomingEmailRepository incomingEmailRepository;
    private final FinancialActionAuthorizer authorizer;
    private final Clock clock;

    @Autowired
    public PaymentPromiseService(PaymentPromiseRepository promiseRepository,
                                 PaymentPromiseInstallmentRepository installmentRepository,
                                 PaymentPromiseEventRepository eventRepository, ReceivableRepository receivableRepository,
                                 InvoiceRepository invoiceRepository, ClientRepository clientRepository,
                                 PaymentAllocationRepository allocationRepository,
                                 IncomingEmailRepository incomingEmailRepository, FinancialActionAuthorizer authorizer) {
        this(promiseRepository, installmentRepository, eventRepository, receivableRepository, invoiceRepository,
                clientRepository, allocationRepository, incomingEmailRepository, authorizer, Clock.systemDefaultZone());
    }

    public PaymentPromiseService(PaymentPromiseRepository promiseRepository,
                                 PaymentPromiseInstallmentRepository installmentRepository,
                                 PaymentPromiseEventRepository eventRepository, ReceivableRepository receivableRepository,
                                 InvoiceRepository invoiceRepository, ClientRepository clientRepository,
                                 PaymentAllocationRepository allocationRepository,
                                 IncomingEmailRepository incomingEmailRepository, FinancialActionAuthorizer authorizer,
                                 Clock clock) {
        this.promiseRepository = promiseRepository;
        this.installmentRepository = installmentRepository;
        this.eventRepository = eventRepository;
        this.receivableRepository = receivableRepository;
        this.invoiceRepository = invoiceRepository;
        this.clientRepository = clientRepository;
        this.allocationRepository = allocationRepository;
        this.incomingEmailRepository = incomingEmailRepository;
        this.authorizer = authorizer;
        this.clock = clock;
    }

    // ================================================================ commands

    @Transactional
    public CollectionsDtos.PromiseDetail create(CollectionsDtos.PromiseRequest request) {
        Actor actor = authorizer.currentActor();
        String key = blank(request.idempotencyKey());
        if (key != null) {
            var existing = promiseRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                return detail(existing.get().getPaymentPromiseId());
            }
        }
        var client = clientRepository.findById(request.customerId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Customer not found."));

        // Lock the invoice's receivable: serialises the commitment with every allocation change (see class comment).
        List<Receivable> locked = receivableRepository.lockByInvoiceIds(List.of(request.invoiceId()));
        if (locked.isEmpty()) {
            if (invoiceRepository.findById(request.invoiceId()).isEmpty()) {
                throw new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found.");
            }
            throw new GlobalExceptionHandler.ValidationException(
                    "Only invoices sent to the client (with a receivable) can receive a payment commitment.");
        }
        Receivable receivable = locked.get(0);
        if (!receivable.getClientId().equals(request.customerId())) {
            throw new GlobalExceptionHandler.ValidationException("The invoice belongs to another customer.");
        }
        if (receivable.getCurrencyCode() == null || !receivable.getCurrencyCode().equalsIgnoreCase(request.currency().trim())) {
            throw new GlobalExceptionHandler.ValidationException("Currency " + request.currency()
                    + " does not match the invoice currency " + receivable.getCurrencyCode() + ".");
        }
        BigDecimal outstanding = receivable.getOutstandingBalance();
        if (outstanding == null || outstanding.signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException("Invoice " + receivable.getInvoiceNumber()
                    + " has no outstanding balance.");
        }
        LocalDate today = today();
        List<PromiseFulfilment.Installment> installments = validateInstallments(request.installments(), today, outstanding);
        validateEmail(request.incomingEmailId(), request.customerId());
        Long assigneeId = Assignees.id(request.assigneeUserId(), actor);
        String assigneeName = Assignees.name(request.assigneeUserId(), request.assigneeName(), actor);

        promiseRepository.findOpenByInvoiceForUpdate(request.invoiceId()).ifPresent(open -> {
            PromiseStatus status = observe(open).status();
            if (status == PromiseStatus.PENDING || status == PromiseStatus.PARTIALLY_FULFILLED) {
                throw new GlobalExceptionHandler.DuplicateResourceException("Invoice " + receivable.getInvoiceNumber()
                        + " already has an active commitment schedule (" + status + "); update or cancel it instead.");
            }
            freeze(open, PromiseState.CLOSED, status, "Superseded by a new commitment schedule", actor);
        });

        PaymentPromise promise;
        try {
            promise = promiseRepository.saveAndFlush(PaymentPromise.builder()
                    .clientId(request.customerId())
                    .clientName(client.getClientName())
                    .invoiceId(request.invoiceId())
                    .receivableId(receivable.getReceivableId())
                    .invoiceNumber(receivable.getInvoiceNumber())
                    .currencyCode(receivable.getCurrencyCode().toUpperCase(Locale.ROOT))
                    .capturedOutstanding(outstanding)
                    .baselineAllocated(currentAllocated(receivable.getReceivableId()))
                    .commitmentSource(request.commitmentSource())
                    .incomingEmailId(request.incomingEmailId())
                    .communicationReference(blank(request.communicationReference()))
                    .notes(blank(request.notes()))
                    .assignedToUserId(assigneeId)
                    .assignedToName(assigneeName)
                    .state(PromiseState.OPEN)
                    .lastObservedStatus(PromiseStatus.PENDING)
                    .activeKey(request.invoiceId())
                    .idempotencyKey(key)
                    .createdBy(actor.label())
                    .createdByUserId(actor.userId())
                    .updatedBy(actor.label())
                    .build());
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "An active commitment schedule for this invoice was created at the same time.");
        }
        saveInstallments(promise.getPaymentPromiseId(), installments);
        event(promise, PromiseEventType.CREATED, "Schedule " + describe(installments) + " ("
                + request.commitmentSource() + "), captured outstanding " + outstanding + " " + promise.getCurrencyCode()
                + ", assigned to " + promise.getAssignedToName(), actor);
        return detail(promise.getPaymentPromiseId());
    }

    /**
     * Replaces the installments of a PENDING or PARTIALLY_FULFILLED schedule; previous ones stay as superseded rows.
     * Installments already dated in the past must be carried over unchanged.
     */
    @Transactional
    public CollectionsDtos.PromiseDetail update(UUID promiseId, CollectionsDtos.PromiseUpdateRequest request) {
        Actor actor = authorizer.currentActor();
        PaymentPromise promise = lock(promiseId);
        requireOpen(promise);
        List<PaymentPromiseInstallment> current = installmentsOf(promiseId);
        PromiseStatus status = observe(promise).status();
        if (status != PromiseStatus.PENDING && status != PromiseStatus.PARTIALLY_FULFILLED) {
            throw new GlobalExceptionHandler.ValidationException("A " + status
                    + " schedule cannot be changed; record a new commitment schedule instead.");
        }
        // Dates: past installments must be carried over unchanged, new ones dated today or later (checked next).
        List<PromiseFulfilment.Installment> replacement = validateInstallments(request.installments(),
                LocalDate.MIN, promise.getCapturedOutstanding());
        requirePastInstallmentsKept(current, replacement);

        String before = describe(current.stream().map(PaymentPromiseService::toCalc).toList());
        LocalDateTime now = LocalDateTime.now(clock);
        current.forEach(i -> {
            i.setActive(false);
            i.setSupersededAt(now);
        });
        installmentRepository.saveAll(current);
        saveInstallments(promiseId, replacement);

        if (request.commitmentSource() != null) {
            promise.setCommitmentSource(request.commitmentSource());
        }
        if (request.communicationReference() != null) {
            promise.setCommunicationReference(blank(request.communicationReference()));
        }
        if (request.notes() != null) {
            promise.setNotes(blank(request.notes()));
        }
        promise.setUpdatedBy(actor.label());
        String previousAssignee = promise.getAssignedToName();
        if (request.assigneeUserId() != null && !request.assigneeUserId().equals(promise.getAssignedToUserId())) {
            promise.setAssignedToUserId(Assignees.id(request.assigneeUserId(), actor));
            promise.setAssignedToName(Assignees.name(request.assigneeUserId(), request.assigneeName(), actor));
            event(promise, PromiseEventType.ASSIGNED, previousAssignee + " -> " + promise.getAssignedToName(), actor);
        }
        promiseRepository.save(promise);
        event(promise, PromiseEventType.UPDATED, "Schedule " + before + " -> " + describe(replacement), actor);
        installmentRepository.flush();
        observe(promise);
        return detail(promiseId);
    }

    @Transactional
    public CollectionsDtos.PromiseDetail cancel(UUID promiseId, String reason) {
        Actor actor = authorizer.currentActor();
        String why = requireText(reason, "A cancellation reason is required.");
        PaymentPromise promise = lock(promiseId);
        requireOpen(promise);
        observe(promise);
        freeze(promise, PromiseState.CANCELLED, PromiseStatus.CANCELLED, why, actor);
        return detail(promiseId);
    }

    /** Ends an OPEN schedule: its attribution window closes now, freeing the invoice for a new schedule. */
    private void freeze(PaymentPromise promise, PromiseState state, PromiseStatus finalStatus, String reason, Actor actor) {
        PromiseFulfilment.Result result = evaluate(promise);
        promise.setFinalFulfilledAmount(result.fulfilled());
        promise.setFinalStatus(finalStatus);
        promise.setLastObservedStatus(finalStatus);
        promise.setState(state);
        promise.setActiveKey(null);
        promise.setClosedAt(LocalDateTime.now(clock));
        promise.setClosedBy(actor.label());
        promise.setCloseReason(reason);
        promise.setUpdatedBy(actor.label());
        promiseRepository.saveAndFlush(promise);
        event(promise, state == PromiseState.CANCELLED ? PromiseEventType.CANCELLED : PromiseEventType.CLOSED,
                reason + "; fulfilled " + result.fulfilled() + " of " + result.promised() + " (" + result.status() + ")",
                actor);
    }

    // ================================================================ status history

    /** Ids of the OPEN schedules, for {@link PromiseStatusMonitor}. */
    @Transactional(readOnly = true)
    public List<UUID> openPromiseIds() {
        return promiseRepository.search(null, null, null, PromiseState.OPEN).stream()
                .map(PaymentPromise::getPaymentPromiseId).toList();
    }

    /**
     * Writes a STATUS_CHANGED event when the derived status of an OPEN schedule differs from the last one recorded
     * (e.g. PENDING -> BROKEN_PROMISE the day after a missed date, BROKEN_PROMISE -> FULFILLED_LATE once paid).
     *
     * @return whether a transition was recorded
     */
    @Transactional
    public boolean recordStatusChange(UUID promiseId) {
        PaymentPromise promise = lock(promiseId);
        if (promise.getState() != PromiseState.OPEN) {
            return false;
        }
        PromiseStatus before = promise.getLastObservedStatus();
        return observe(promise).status() != before;
    }

    /** Evaluates a locked OPEN schedule and records its status transition, if any. */
    private PromiseFulfilment.Result observe(PaymentPromise promise) {
        PromiseFulfilment.Result r = evaluate(promise);
        PromiseStatus before = promise.getLastObservedStatus();
        if (r.status() != before) {
            promise.setLastObservedStatus(r.status());
            promiseRepository.save(promise);
            event(promise, PromiseEventType.STATUS_CHANGED, (before == null ? "(not recorded)" : before.name())
                    + " -> " + r.status() + (r.statusSince() != null ? " since " + r.statusSince() : "")
                    + "; fulfilled " + r.fulfilled() + " of " + r.promised()
                    + (r.missedInstallments() > 0 ? "; " + r.missedInstallments() + " installment(s) missed their date" : ""),
                    Actor.SYSTEM);
        }
        return r;
    }

    // ================================================================ queries

    @Transactional(readOnly = true)
    public CollectionsDtos.PromiseDetail detail(UUID promiseId) {
        PaymentPromise p = promiseRepository.findById(promiseId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment commitment not found."));
        PromiseFulfilment.Result result = evaluate(p);
        BigDecimal currentOutstanding = receivableRepository.findById(p.getReceivableId())
                .map(Receivable::getOutstandingBalance).orElse(null);
        return new CollectionsDtos.PromiseDetail(row(p, result), p.getCapturedOutstanding(), p.getBaselineAllocated(),
                currentOutstanding, p.getCommitmentSource(), p.getIncomingEmailId(), p.getCommunicationReference(),
                p.getNotes(), p.getCreatedBy(), p.getClosedAt(), p.getClosedBy(), p.getCloseReason(), p.getFinalStatus(),
                result.installments().stream().map(i -> new CollectionsDtos.InstallmentView(i.installment().sequence(),
                        i.installment().promisedDate(), i.installment().amount(), i.fulfilled(), i.remaining(),
                        installmentStatus(p, i), i.fulfilledOn(), i.missed())).toList(),
                eventRepository.findByPaymentPromiseIdOrderByOccurredAtAsc(promiseId).stream()
                        .map(e -> new CollectionsDtos.EventView(e.getEventType().name(), e.getNote(), e.getActorName(),
                                e.getOccurredAt())).toList());
    }

    /** Filtered, sorted page. {@code status} is the derived status; the date range matches any installment date. */
    @Transactional(readOnly = true)
    public PagedResponse<CollectionsDtos.PromiseRow> list(UUID customerId, UUID invoiceId, Long assignedTo,
                                                          String status, LocalDate promisedFrom, LocalDate promisedTo,
                                                          int page, int size, String sortBy, String sortDirection) {
        if (promisedFrom != null && promisedTo != null && promisedFrom.isAfter(promisedTo)) {
            throw new GlobalExceptionHandler.ValidationException("promisedFrom must be on or before promisedTo.");
        }
        PromiseStatus wanted = parse(PromiseStatus.class, status, "status");
        List<PaymentPromise> promises = promiseRepository.search(customerId, invoiceId, assignedTo, null);
        Map<UUID, List<PaymentPromiseInstallment>> installments = installmentsOf(promises);
        Map<UUID, List<Posted>> posted = posted(promises.stream().map(PaymentPromise::getReceivableId).toList());
        List<CollectionsDtos.PromiseRow> rows = new ArrayList<>();
        for (PaymentPromise p : promises) {
            List<PaymentPromiseInstallment> own = installments.getOrDefault(p.getPaymentPromiseId(), List.of());
            if (promisedFrom != null || promisedTo != null) {
                boolean inRange = own.stream().anyMatch(i -> (promisedFrom == null || !i.getPromisedDate().isBefore(promisedFrom))
                        && (promisedTo == null || !i.getPromisedDate().isAfter(promisedTo)));
                if (!inRange) {
                    continue;
                }
            }
            CollectionsDtos.PromiseRow row = row(p, evaluate(p, own, posted.getOrDefault(p.getReceivableId(), List.of())));
            if (wanted == null || row.status() == wanted) {
                rows.add(row);
            }
        }
        Comparator<CollectionsDtos.PromiseRow> comparator = switch ((sortBy == null || sortBy.isBlank() ? "createdAt"
                : sortBy.trim()).toUpperCase(Locale.ROOT)) {
            case "CREATEDAT" -> Comparator.comparing(CollectionsDtos.PromiseRow::createdAt);
            case "NEXTPROMISEDDATE" -> Comparator.comparing(CollectionsDtos.PromiseRow::nextPromisedDate,
                    Comparator.nullsLast(Comparator.naturalOrder()));
            case "REMAININGAMOUNT" -> Comparator.comparing(CollectionsDtos.PromiseRow::remainingAmount);
            case "CUSTOMERNAME" -> Comparator.comparing(r -> r.customerName() == null ? "" : r.customerName().toLowerCase(Locale.ROOT));
            default -> throw new GlobalExceptionHandler.ValidationException(
                    "Invalid sortBy. Allowed: createdAt, nextPromisedDate, remainingAmount, customerName.");
        };
        String direction = sortDirection == null || sortDirection.isBlank() ? "DESC" : sortDirection.trim().toUpperCase(Locale.ROOT);
        if (!direction.equals("ASC") && !direction.equals("DESC")) {
            throw new GlobalExceptionHandler.ValidationException("sortDirection must be ASC or DESC.");
        }
        rows.sort(direction.equals("DESC") ? comparator.reversed() : comparator);
        return page(rows, page, size);
    }

    /**
     * The OPEN commitment of each of these invoices, with its derived status - the same rows {@link #list} returns,
     * read in bulk (three queries whatever the number of invoices). Invoices without one are absent. Read only.
     */
    @Transactional(readOnly = true)
    public Map<UUID, CollectionsDtos.PromiseRow> openCommitments(Collection<UUID> invoiceIds) {
        if (invoiceIds == null || invoiceIds.isEmpty()) {
            return Map.of();
        }
        List<PaymentPromise> promises = promiseRepository.findByActiveKeyIn(invoiceIds.stream().distinct().toList());
        Map<UUID, List<PaymentPromiseInstallment>> installments = installmentsOf(promises);
        Map<UUID, List<Posted>> posted = posted(promises.stream().map(PaymentPromise::getReceivableId).toList());
        Map<UUID, CollectionsDtos.PromiseRow> rows = new HashMap<>();
        for (PaymentPromise p : promises) {
            if (p.getState() == PromiseState.OPEN) {
                rows.put(p.getInvoiceId(), row(p, evaluate(p, installments.getOrDefault(p.getPaymentPromiseId(),
                        List.of()), posted.getOrDefault(p.getReceivableId(), List.of()))));
            }
        }
        return rows;
    }

    @Transactional(readOnly = true)
    public CollectionsDtos.PromiseSummary summary(UUID customerId, Long assignedTo) {
        List<PaymentPromise> promises = promiseRepository.search(customerId, null, assignedTo, null);
        Map<UUID, List<PaymentPromiseInstallment>> installments = installmentsOf(promises);
        Map<UUID, List<Posted>> posted = posted(promises.stream().map(PaymentPromise::getReceivableId).toList());
        Map<PromiseStatus, Long> counts = new HashMap<>();
        long active = 0;
        Map<String, BigDecimal[]> money = new TreeMap<>();
        for (PaymentPromise p : promises) {
            PromiseFulfilment.Result r = evaluate(p, installments.getOrDefault(p.getPaymentPromiseId(), List.of()),
                    posted.getOrDefault(p.getReceivableId(), List.of()));
            PromiseStatus status = statusOf(p, r);
            counts.merge(status, 1L, Long::sum);
            if (p.getState() == PromiseState.OPEN) {
                if (status == PromiseStatus.PENDING || status == PromiseStatus.PARTIALLY_FULFILLED) {
                    active++;
                }
                BigDecimal[] t = money.computeIfAbsent(p.getCurrencyCode(),
                        c -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
                t[0] = t[0].add(r.promised());
                t[1] = t[1].add(r.fulfilled());
                t[2] = t[2].add(r.remaining());
            }
        }
        return new CollectionsDtos.PromiseSummary(today(), active, counts.getOrDefault(PromiseStatus.PENDING, 0L),
                counts.getOrDefault(PromiseStatus.PARTIALLY_FULFILLED, 0L), counts.getOrDefault(PromiseStatus.FULFILLED, 0L),
                counts.getOrDefault(PromiseStatus.FULFILLED_LATE, 0L), counts.getOrDefault(PromiseStatus.BROKEN_PROMISE, 0L),
                counts.getOrDefault(PromiseStatus.CANCELLED, 0L),
                money.entrySet().stream().map(e -> new CollectionsDtos.CurrencyTotals(e.getKey(), e.getValue()[0],
                        e.getValue()[1], e.getValue()[2])).toList());
    }

    /** For follow-up validation: the owner customer of a commitment. */
    public UUID customerOf(UUID promiseId) {
        return promiseRepository.findById(promiseId).map(PaymentPromise::getClientId)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("Payment commitment not found."));
    }

    // ================================================================ evaluation

    /** A posted allocation to the invoice: the evidence fulfilment is computed from. */
    record Posted(UUID allocationId, BigDecimal amount, LocalDateTime allocatedAt, LocalDate paymentDate) {
    }

    private PromiseFulfilment.Result evaluate(PaymentPromise p) {
        return evaluate(p, installmentsOf(p.getPaymentPromiseId()),
                posted(List.of(p.getReceivableId())).getOrDefault(p.getReceivableId(), List.of()));
    }

    /**
     * Credits the schedule with the allocations made while it was open, dated by the customer's payment date (the
     * allocation date when there is none), evaluated today - or, for a closed schedule, as of its closing date.
     */
    PromiseFulfilment.Result evaluate(PaymentPromise p, List<PaymentPromiseInstallment> installments, List<Posted> posted) {
        List<PromiseFulfilment.Installment> calc = installments.stream().map(PaymentPromiseService::toCalc).toList();
        List<PromiseFulfilment.Receipt> receipts = posted.stream().filter(a -> attributable(p, a.allocatedAt()))
                .map(a -> new PromiseFulfilment.Receipt(
                        a.paymentDate() != null ? a.paymentDate() : a.allocatedAt().toLocalDate(), a.allocatedAt(),
                        a.amount()))
                .toList();
        LocalDate asOf = p.getState() == PromiseState.OPEN || p.getClosedAt() == null ? today()
                : p.getClosedAt().toLocalDate();
        return PromiseFulfilment.evaluate(calc, receipts, asOf);
    }

    /** Allocated strictly after the commitment was recorded and, once it is closed, strictly before it closed. */
    static boolean attributable(PaymentPromise p, LocalDateTime allocatedAt) {
        return allocatedAt != null && allocatedAt.isAfter(p.getCreatedAt())
                && (p.getClosedAt() == null || allocatedAt.isBefore(p.getClosedAt()));
    }

    private static PromiseStatus statusOf(PaymentPromise p, PromiseFulfilment.Result r) {
        return p.getState() == PromiseState.CANCELLED ? PromiseStatus.CANCELLED : r.status();
    }

    /** Cancelled schedules: what was still open is CANCELLED; fulfilled and missed installments keep their status. */
    private static PromiseStatus installmentStatus(PaymentPromise p, PromiseFulfilment.InstallmentResult i) {
        boolean stillOpen = i.status() == PromiseStatus.PENDING || i.status() == PromiseStatus.PARTIALLY_FULFILLED;
        return p.getState() == PromiseState.CANCELLED && stillOpen ? PromiseStatus.CANCELLED : i.status();
    }

    private CollectionsDtos.PromiseRow row(PaymentPromise p, PromiseFulfilment.Result r) {
        LocalDate next = r.installments().stream().filter(i -> i.remaining().signum() > 0)
                .map(i -> i.installment().promisedDate()).findFirst().orElse(null);
        LocalDate since = p.getState() == PromiseState.CANCELLED && p.getClosedAt() != null
                ? p.getClosedAt().toLocalDate() : r.statusSince();
        return new CollectionsDtos.PromiseRow(p.getPaymentPromiseId(), p.getClientId(), p.getClientName(),
                p.getInvoiceId(), p.getInvoiceNumber(), p.getCurrencyCode(), r.promised(), r.fulfilled(), r.remaining(),
                statusOf(p, r), p.getState(), next, p.getAssignedToUserId(), p.getAssignedToName(), p.getCreatedAt(),
                r.missedInstallments(), since);
    }

    /** Posted allocations already on the invoice - recorded at creation for information ({@code baselineAllocated}). */
    private BigDecimal currentAllocated(UUID receivableId) {
        BigDecimal sum = allocationRepository.sumPostedByReceivable(receivableId);
        BigDecimal tds = allocationRepository.sumActiveTdsByReceivable(receivableId);
        return (sum != null ? sum : BigDecimal.ZERO).add(tds != null ? tds : BigDecimal.ZERO);
    }

    private Map<UUID, List<Posted>> posted(Collection<UUID> receivableIds) {
        List<UUID> ids = receivableIds.stream().distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<Posted>> result = new HashMap<>();
        for (Object[] row : allocationRepository.findPostedByReceivables(ids)) {
            result.computeIfAbsent((UUID) row[0], k -> new ArrayList<>()).add(new Posted((UUID) row[4],
                    (BigDecimal) row[1], (LocalDateTime) row[2], (LocalDate) row[3]));
        }
        // Customer TDS deducted from the promised amount settles it as cash does (received on the deduction date).
        List<Object[]> tds = allocationRepository.findActiveTdsByReceivables(ids);
        if (tds != null) {
            for (Object[] row : tds) {
                result.computeIfAbsent((UUID) row[0], k -> new ArrayList<>()).add(new Posted((UUID) row[4],
                        (BigDecimal) row[1], (LocalDateTime) row[2], (LocalDate) row[3]));
            }
        }
        return result;
    }

    private List<PaymentPromiseInstallment> installmentsOf(UUID promiseId) {
        return installmentRepository.findByPaymentPromiseIdAndActiveTrueOrderByPromisedDateAscSequenceNoAsc(promiseId);
    }

    private Map<UUID, List<PaymentPromiseInstallment>> installmentsOf(Collection<PaymentPromise> promises) {
        if (promises.isEmpty()) {
            return Map.of();
        }
        return installmentRepository.findByPaymentPromiseIdInAndActiveTrue(
                        promises.stream().map(PaymentPromise::getPaymentPromiseId).toList()).stream()
                .collect(Collectors.groupingBy(PaymentPromiseInstallment::getPaymentPromiseId));
    }

    private static PromiseFulfilment.Installment toCalc(PaymentPromiseInstallment i) {
        return new PromiseFulfilment.Installment(i.getSequenceNo(), i.getPromisedDate(), i.getPromisedAmount());
    }

    // ================================================================ validation and helpers

    private List<PromiseFulfilment.Installment> validateInstallments(List<CollectionsDtos.InstallmentRequest> requests,
                                                                     LocalDate earliest, BigDecimal ceiling) {
        if (requests == null || requests.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("At least one installment is required.");
        }
        List<PromiseFulfilment.Installment> result = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        int sequence = 1;
        for (CollectionsDtos.InstallmentRequest r : requests) {
            if (r.promisedDate() == null) {
                throw new GlobalExceptionHandler.ValidationException("Every installment needs a promised date.");
            }
            if (r.promisedDate().isBefore(earliest)) {
                throw new GlobalExceptionHandler.ValidationException("Promised date " + r.promisedDate()
                        + " is before " + earliest + "; a promise cannot be dated in the past.");
            }
            if (r.promisedAmount() == null || r.promisedAmount().signum() <= 0) {
                throw new GlobalExceptionHandler.ValidationException("Every installment amount must be greater than zero.");
            }
            if (r.promisedAmount().stripTrailingZeros().scale() > 2) {
                throw new GlobalExceptionHandler.ValidationException("Installment amounts can have at most 2 decimal places.");
            }
            BigDecimal amount = r.promisedAmount().setScale(2, java.math.RoundingMode.UNNECESSARY);
            total = total.add(amount);
            result.add(new PromiseFulfilment.Installment(sequence++, r.promisedDate(), amount));
        }
        if (total.compareTo(ceiling) > 0) {
            throw new GlobalExceptionHandler.ValidationException("The installments total " + total
                    + ", more than the outstanding balance " + ceiling + " captured for this commitment.");
        }
        return result;
    }

    /**
     * Installments dated before today are history: an update must carry them over unchanged and may not add new
     * ones in the past, so a missed or late date can never be edited away.
     */
    private void requirePastInstallmentsKept(List<PaymentPromiseInstallment> current,
                                             List<PromiseFulfilment.Installment> replacement) {
        LocalDate today = today();
        List<String> before = current.stream().filter(i -> i.getPromisedDate().isBefore(today))
                .map(i -> i.getPromisedDate() + " " + i.getPromisedAmount().setScale(2)).sorted().toList();
        List<String> after = replacement.stream().filter(i -> i.promisedDate().isBefore(today))
                .map(i -> i.promisedDate() + " " + i.amount().setScale(2)).sorted().toList();
        if (!before.equals(after)) {
            throw new GlobalExceptionHandler.ValidationException("Installments dated before today " + before
                    + " are part of the schedule's history: keep them unchanged and date new installments today or later.");
        }
    }

    private void validateEmail(UUID incomingEmailId, UUID customerId) {
        if (incomingEmailId == null) {
            return;
        }
        var email = incomingEmailRepository.findById(incomingEmailId)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("Referenced incoming email not found."));
        if (email.getMatchedClientId() != null && !email.getMatchedClientId().equals(customerId)) {
            throw new GlobalExceptionHandler.ValidationException("The referenced email belongs to another customer.");
        }
    }

    private void saveInstallments(UUID promiseId, List<PromiseFulfilment.Installment> installments) {
        installmentRepository.saveAll(installments.stream().map(i -> PaymentPromiseInstallment.builder()
                .paymentPromiseId(promiseId).sequenceNo(i.sequence()).promisedDate(i.promisedDate())
                .promisedAmount(i.amount()).active(true).build()).toList());
    }

    private PaymentPromise lock(UUID promiseId) {
        return promiseRepository.findByIdForUpdate(promiseId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment commitment not found."));
    }

    private static void requireOpen(PaymentPromise promise) {
        if (promise.getState() != PromiseState.OPEN) {
            throw new GlobalExceptionHandler.ValidationException("This commitment schedule is " + promise.getState() + ".");
        }
    }

    private void event(PaymentPromise promise, PromiseEventType type, String note, Actor actor) {
        eventRepository.save(PaymentPromiseEvent.builder().paymentPromiseId(promise.getPaymentPromiseId())
                .eventType(type).note(note != null && note.length() > 4000 ? note.substring(0, 4000) : note)
                .actorUserId(actor.userId()).actorName(actor.label()).build());
    }

    private static String describe(List<PromiseFulfilment.Installment> installments) {
        return installments.stream().map(i -> i.amount() + " on " + i.promisedDate())
                .collect(Collectors.joining(", ", "[", "]"));
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static <T> PagedResponse<T> page(List<T> items, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new GlobalExceptionHandler.ValidationException("page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        int from = (int) Math.min((long) page * size, items.size());
        int to = Math.min(from + size, items.size());
        return PagedResponse.of(new PageImpl<>(items.subList(from, to), PageRequest.of(page, size), items.size()),
                items.subList(from, to));
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String name) {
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

    private static String requireText(String value, String message) {
        String v = blank(value);
        if (v == null) {
            throw new GlobalExceptionHandler.ValidationException(message);
        }
        return v.length() > 1000 ? v.substring(0, 1000) : v;
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
