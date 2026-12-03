package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUp;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUpEvent;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpDue;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpEventType;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpEventRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Customer follow-ups: planned communication tasks about receivables, optionally tied to an invoice and/or payment
 * commitment of the same customer. Due classification on the business date: OVERDUE (scheduled before today),
 * DUE_TODAY, UPCOMING - for PENDING / IN_PROGRESS only. Nothing is sent automatically and nothing is ever deleted;
 * COMPLETED and CANCELLED are final. Every change is recorded in the follow-up history.
 */
@Service
public class CustomerFollowUpService {

    private static final Set<FollowUpStatus> OPEN = EnumSet.of(FollowUpStatus.PENDING, FollowUpStatus.IN_PROGRESS);
    private static final int MAX_PAGE_SIZE = 200;

    private final CustomerFollowUpRepository repository;
    private final CustomerFollowUpEventRepository eventRepository;
    private final ClientRepository clientRepository;
    private final InvoiceRepository invoiceRepository;
    private final PaymentPromiseService promiseService;
    private final FinancialActionAuthorizer authorizer;
    private final Clock clock;

    @Autowired
    public CustomerFollowUpService(CustomerFollowUpRepository repository, CustomerFollowUpEventRepository eventRepository,
                                   ClientRepository clientRepository, InvoiceRepository invoiceRepository,
                                   PaymentPromiseService promiseService, FinancialActionAuthorizer authorizer) {
        this(repository, eventRepository, clientRepository, invoiceRepository, promiseService, authorizer,
                Clock.systemDefaultZone());
    }

    public CustomerFollowUpService(CustomerFollowUpRepository repository, CustomerFollowUpEventRepository eventRepository,
                                   ClientRepository clientRepository, InvoiceRepository invoiceRepository,
                                   PaymentPromiseService promiseService, FinancialActionAuthorizer authorizer,
                                   Clock clock) {
        this.repository = repository;
        this.eventRepository = eventRepository;
        this.clientRepository = clientRepository;
        this.invoiceRepository = invoiceRepository;
        this.promiseService = promiseService;
        this.authorizer = authorizer;
        this.clock = clock;
    }

    @Transactional
    public CollectionsDtos.FollowUpDetail create(CollectionsDtos.FollowUpRequest request) {
        Actor actor = authorizer.currentActor();
        String key = blank(request.idempotencyKey());
        if (key != null) {
            var existing = repository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                return detail(existing.get().getCustomerFollowUpId());
            }
        }
        var client = clientRepository.findById(request.customerId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Customer not found."));
        String invoiceNumber = null;
        if (request.invoiceId() != null) {
            Invoice invoice = invoiceRepository.findById(request.invoiceId())
                    .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("Invoice not found."));
            if (!request.customerId().equals(invoice.getClientId())) {
                throw new GlobalExceptionHandler.ValidationException("The invoice belongs to another customer.");
            }
            invoiceNumber = invoice.getInvoiceNumber();
        }
        if (request.paymentPromiseId() != null
                && !request.customerId().equals(promiseService.customerOf(request.paymentPromiseId()))) {
            throw new GlobalExceptionHandler.ValidationException("The payment commitment belongs to another customer.");
        }
        CustomerFollowUp followUp = repository.saveAndFlush(CustomerFollowUp.builder()
                .clientId(request.customerId())
                .clientName(client.getClientName())
                .invoiceId(request.invoiceId())
                .invoiceNumber(invoiceNumber)
                .paymentPromiseId(request.paymentPromiseId())
                .assignedToUserId(Assignees.id(request.assigneeUserId(), actor))
                .assignedToName(Assignees.name(request.assigneeUserId(), request.assigneeName(), actor))
                .scheduledDate(request.scheduledDate())
                .communicationChannel(request.communicationChannel())
                .subject(request.subject().trim())
                .notes(blank(request.notes()))
                .status(FollowUpStatus.PENDING)
                .idempotencyKey(key)
                .createdBy(actor.label())
                .createdByUserId(actor.userId())
                .updatedBy(actor.label())
                .build());
        event(followUp, FollowUpEventType.CREATED, request.communicationChannel() + " on " + request.scheduledDate()
                + ", assigned to " + followUp.getAssignedToName(), actor);
        return detail(followUp.getCustomerFollowUpId());
    }

    /** Edits an open follow-up; a new date is a reschedule (previous date kept in the history). */
    @Transactional
    public CollectionsDtos.FollowUpDetail update(UUID id, CollectionsDtos.FollowUpUpdateRequest request) {
        Actor actor = authorizer.currentActor();
        CustomerFollowUp f = lockOpen(id);
        if (request.scheduledDate() != null && !request.scheduledDate().equals(f.getScheduledDate())) {
            event(f, FollowUpEventType.RESCHEDULED, f.getScheduledDate() + " -> " + request.scheduledDate(), actor);
            f.setScheduledDate(request.scheduledDate());
        }
        if (request.assigneeUserId() != null && !request.assigneeUserId().equals(f.getAssignedToUserId())) {
            String previous = f.getAssignedToName();
            f.setAssignedToUserId(Assignees.id(request.assigneeUserId(), actor));
            f.setAssignedToName(Assignees.name(request.assigneeUserId(), request.assigneeName(), actor));
            event(f, FollowUpEventType.ASSIGNED, previous + " -> " + f.getAssignedToName(), actor);
        }
        StringBuilder changes = new StringBuilder();
        if (request.communicationChannel() != null && request.communicationChannel() != f.getCommunicationChannel()) {
            changes.append("channel ").append(f.getCommunicationChannel()).append(" -> ").append(request.communicationChannel()).append("; ");
            f.setCommunicationChannel(request.communicationChannel());
        }
        if (blank(request.subject()) != null && !request.subject().trim().equals(f.getSubject())) {
            changes.append("subject changed; ");
            f.setSubject(request.subject().trim());
        }
        if (request.notes() != null) {
            changes.append("notes updated; ");
            f.setNotes(blank(request.notes()));
        }
        if (changes.length() > 0) {
            event(f, FollowUpEventType.UPDATED, changes.toString().trim(), actor);
        }
        if (Boolean.TRUE.equals(request.start()) && f.getStatus() == FollowUpStatus.PENDING) {
            f.setStatus(FollowUpStatus.IN_PROGRESS);
            event(f, FollowUpEventType.STARTED, null, actor);
        }
        f.setUpdatedBy(actor.label());
        repository.save(f);
        return detail(id);
    }

    @Transactional
    public CollectionsDtos.FollowUpDetail complete(UUID id, String outcome) {
        Actor actor = authorizer.currentActor();
        String result = required(outcome, "The outcome is required to complete a follow-up.", 4000);
        CustomerFollowUp f = lockOpen(id);
        f.setStatus(FollowUpStatus.COMPLETED);
        f.setOutcome(result);
        f.setCompletedAt(LocalDateTime.now(clock));
        f.setCompletedBy(actor.label());
        f.setUpdatedBy(actor.label());
        repository.save(f);
        event(f, FollowUpEventType.COMPLETED, result, actor);
        return detail(id);
    }

    @Transactional
    public CollectionsDtos.FollowUpDetail cancel(UUID id, String reason) {
        Actor actor = authorizer.currentActor();
        String why = required(reason, "A cancellation reason is required.", 1000);
        CustomerFollowUp f = lockOpen(id);
        f.setStatus(FollowUpStatus.CANCELLED);
        f.setCancelReason(why);
        f.setCancelledAt(LocalDateTime.now(clock));
        f.setCancelledBy(actor.label());
        f.setUpdatedBy(actor.label());
        repository.save(f);
        event(f, FollowUpEventType.CANCELLED, why, actor);
        return detail(id);
    }

    // ================================================================ queries

    @Transactional(readOnly = true)
    public CollectionsDtos.FollowUpDetail detail(UUID id) {
        CustomerFollowUp f = repository.findById(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Follow-up not found."));
        return new CollectionsDtos.FollowUpDetail(view(f), eventRepository.findByCustomerFollowUpIdOrderByOccurredAtAsc(id)
                .stream().map(e -> new CollectionsDtos.EventView(e.getEventType().name(), e.getNote(), e.getActorName(),
                        e.getOccurredAt())).toList());
    }

    /**
     * Filtered page, filtered and paged in the database. {@code due} (OVERDUE / DUE_TODAY / UPCOMING) narrows to open
     * follow-ups in that date window; {@code status} to one status.
     */
    @Transactional(readOnly = true)
    public PagedResponse<CollectionsDtos.FollowUpView> list(UUID customerId, UUID invoiceId, UUID promiseId,
                                                           Long assignedTo, String status, String due,
                                                           LocalDate scheduledFrom, LocalDate scheduledTo, int page,
                                                           int size, String sortBy, String sortDirection) {
        if (scheduledFrom != null && scheduledTo != null && scheduledFrom.isAfter(scheduledTo)) {
            throw new GlobalExceptionHandler.ValidationException("scheduledFrom must be on or before scheduledTo.");
        }
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new GlobalExceptionHandler.ValidationException("page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE + ".");
        }
        FollowUpStatus wantedStatus = parse(FollowUpStatus.class, status, "status");
        FollowUpDue wantedDue = parse(FollowUpDue.class, due, "due");
        Set<FollowUpStatus> statuses = wantedStatus != null ? EnumSet.of(wantedStatus) : EnumSet.allOf(FollowUpStatus.class);
        LocalDate from = scheduledFrom;
        LocalDate to = scheduledTo;
        if (wantedDue != null) {
            statuses.retainAll(OPEN);
            LocalDate today = LocalDate.now(clock);
            switch (wantedDue) {
                case OVERDUE -> to = min(to, today.minusDays(1));
                case DUE_TODAY -> {
                    from = max(from, today);
                    to = min(to, today);
                }
                case UPCOMING -> from = max(from, today.plusDays(1));
            }
        }
        if (statuses.isEmpty() || (from != null && to != null && from.isAfter(to))) {
            return PagedResponse.of(Page.empty(PageRequest.of(page, size)), List.of());
        }
        String property = switch ((sortBy == null || sortBy.isBlank() ? "scheduledDate" : sortBy.trim()).toUpperCase(Locale.ROOT)) {
            case "SCHEDULEDDATE" -> "scheduledDate";
            case "CREATEDAT" -> "createdAt";
            case "CUSTOMERNAME" -> "clientName";
            default -> throw new GlobalExceptionHandler.ValidationException(
                    "Invalid sortBy. Allowed: scheduledDate, createdAt, customerName.");
        };
        String direction = sortDirection == null || sortDirection.isBlank() ? "ASC" : sortDirection.trim().toUpperCase(Locale.ROOT);
        if (!direction.equals("ASC") && !direction.equals("DESC")) {
            throw new GlobalExceptionHandler.ValidationException("sortDirection must be ASC or DESC.");
        }
        Page<CustomerFollowUp> result = repository.search(customerId, invoiceId, promiseId, assignedTo, statuses, from, to,
                PageRequest.of(page, size, Sort.by(Sort.Direction.valueOf(direction), property)
                        .and(Sort.by("customerFollowUpId"))));
        return PagedResponse.of(result, result.getContent().stream().map(this::view).toList());
    }

    @Transactional(readOnly = true)
    public CollectionsDtos.FollowUpSummary summary(UUID customerId, Long assignedTo) {
        LocalDate today = LocalDate.now(clock);
        return new CollectionsDtos.FollowUpSummary(today,
                repository.count(customerId, assignedTo, OPEN, null, null),
                repository.count(customerId, assignedTo, OPEN, today, today),
                repository.count(customerId, assignedTo, OPEN, null, today.minusDays(1)),
                repository.count(customerId, assignedTo, OPEN, today.plusDays(1), null),
                repository.count(customerId, assignedTo, EnumSet.of(FollowUpStatus.COMPLETED), null, null),
                repository.count(customerId, assignedTo, EnumSet.of(FollowUpStatus.CANCELLED), null, null));
    }

    // ================================================================ helpers

    private CollectionsDtos.FollowUpView view(CustomerFollowUp f) {
        return new CollectionsDtos.FollowUpView(f.getCustomerFollowUpId(), f.getClientId(), f.getClientName(),
                f.getInvoiceId(), f.getInvoiceNumber(), f.getPaymentPromiseId(), f.getAssignedToUserId(),
                f.getAssignedToName(), f.getScheduledDate(), f.getCommunicationChannel(), f.getSubject(), f.getNotes(),
                f.getOutcome(), f.getStatus(), due(f), f.getCompletedAt(), f.getCompletedBy(), f.getCancelledAt(),
                f.getCancelledBy(), f.getCancelReason(), f.getCreatedBy(), f.getCreatedAt());
    }

    FollowUpDue due(CustomerFollowUp f) {
        if (!OPEN.contains(f.getStatus())) {
            return null;
        }
        LocalDate today = LocalDate.now(clock);
        return f.getScheduledDate().isBefore(today) ? FollowUpDue.OVERDUE
                : f.getScheduledDate().isEqual(today) ? FollowUpDue.DUE_TODAY : FollowUpDue.UPCOMING;
    }

    private CustomerFollowUp lockOpen(UUID id) {
        CustomerFollowUp f = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Follow-up not found."));
        if (!OPEN.contains(f.getStatus())) {
            throw new GlobalExceptionHandler.ValidationException("This follow-up is already " + f.getStatus() + ".");
        }
        return f;
    }

    private void event(CustomerFollowUp f, FollowUpEventType type, String note, Actor actor) {
        eventRepository.save(CustomerFollowUpEvent.builder().customerFollowUpId(f.getCustomerFollowUpId())
                .eventType(type).note(note != null && note.length() > 4000 ? note.substring(0, 4000) : note)
                .actorUserId(actor.userId()).actorName(actor.label()).build());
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

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a == null ? b : (a.isBefore(b) ? a : b);
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a == null ? b : (a.isAfter(b) ? a : b);
    }

    private static String required(String value, String message, int max) {
        String v = blank(value);
        if (v == null) {
            throw new GlobalExceptionHandler.ValidationException(message);
        }
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
