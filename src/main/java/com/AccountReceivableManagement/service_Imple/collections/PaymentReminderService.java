package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.dto.collections.ReminderDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.collections.PaymentReminder;
import com.AccountReceivableManagement.entity.collections.PaymentReminderEscalation;
import com.AccountReceivableManagement.entity.collections.PaymentReminderEvent;
import com.AccountReceivableManagement.entity.collections.PaymentReminderPolicy;
import com.AccountReceivableManagement.entity.collections.PaymentReminderRule;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.collections.PromiseState;
import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.EscalationStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.IneligibleReason;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderEventType;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderStage;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderTrigger;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceDeliveryStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderEscalationRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderEventRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderPolicyRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderRuleRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDeliveryRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.email.EmailDeliveryException;
import com.AccountReceivableManagement.service_interface.email.EmailService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Payment Reminder Management: policy, eligibility, scheduling, sending, invoice-wise history and escalation.
 * <p>
 * <b>Eligibility</b> (re-checked immediately before every send): the invoice is SENT (it has a receivable), has a due
 * date, its outstanding balance - the one Payment Tracking maintains from the ACTIVE allocations of POSTED payments -
 * is above zero, a valid recipient exists, the policy's reminder limit is not reached, the last reminder is older than
 * the minimum interval, and no open commitment is PENDING or PARTIALLY_FULFILLED (i.e. within its agreed dates; a
 * BROKEN_PROMISE makes the invoice eligible again). The commitment status is read from Promise-to-Pay, never changed.
 * <p>
 * <b>Customer TDS claims</b>: a reminder asks for the <i>remindable</i> amount = outstanding balance - customer TDS
 * claims awaiting Finance acceptance that carry supporting evidence (the customer says it paid that part as TDS and
 * Finance is reviewing it). When nothing else is owed the invoice is not eligible ({@code TDS_CLAIM_UNDER_REVIEW}, not
 * overridable). Accepted TDS is already out of the outstanding balance; rejected claims and claims without evidence
 * are owed and reminded as before. Eligibility only: the outstanding balance, aging and escalation are unchanged.
 * <p>
 * <b>Sending</b> (manual or scheduler): a conditional UPDATE claims the reminder (one sender only), eligibility is
 * re-checked and the email rendered and recorded with its Message-ID in that transaction, the existing SMTP
 * {@link EmailService} is called outside any transaction, then SENT/SIMULATED or FAILED is recorded. SENT means the
 * provider accepted it, not that it reached the inbox.
 * <p>
 * <b>Never</b>: changes an invoice, a payment, an allocation, a balance, a ledger/aging figure, a commitment or a
 * follow-up.
 */
@Slf4j
@Service
public class PaymentReminderService {

    static final Set<ReminderStatus> SENT_STATES = EnumSet.of(ReminderStatus.SENT, ReminderStatus.SIMULATED);
    /** Approved statuses a delivered invoice can have (as in {@code ReceivableServiceImpl.validateInvoiceDispatched}). */
    static final Set<InvoiceStatus> DISPATCHABLE_STATUSES = EnumSet.of(InvoiceStatus.SENT, InvoiceStatus.READY_TO_SEND,
            InvoiceStatus.APPROVED);
    private static final Set<IneligibleReason> OVERRIDABLE = EnumSet.of(IneligibleReason.COMMITMENT_ACTIVE,
            IneligibleReason.TOO_SOON);
    private static final Set<PromiseStatus> COMMITMENT_ACTIVE = EnumSet.of(PromiseStatus.PENDING,
            PromiseStatus.PARTIALLY_FULFILLED);
    private static final Set<EscalationStatus> ESCALATION_OPEN = EnumSet.of(EscalationStatus.OPEN,
            EscalationStatus.ACKNOWLEDGED);
    /** A FAILED reminder is retried by the scheduler no sooner than this after its last attempt. */
    static final Duration RETRY_DELAY = Duration.ofMinutes(30);
    /** Without an idempotency key, a second manual reminder for the same invoice is refused this soon. */
    static final Duration MANUAL_DUPLICATE_WINDOW = Duration.ofMinutes(2);
    private static final int MAX_PAGE_SIZE = 200;
    private static final int BATCH = 200;
    static final String DELIVERY_STATUS = "UNKNOWN";
    static final List<Integer> DEFAULT_OFFSETS = List.of(-7, 0, 3, 7, 15);

    private final PaymentReminderPolicyRepository policyRepository;
    private final PaymentReminderRuleRepository ruleRepository;
    private final PaymentReminderRepository reminderRepository;
    private final PaymentReminderEscalationRepository escalationRepository;
    private final PaymentReminderEventRepository eventRepository;
    private final ReceivableRepository receivableRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceDeliveryRepository deliveryRepository;
    private final ClientRepository clientRepository;
    private final PaymentPromiseService promiseService;
    private final EmailService emailService;
    private final FinancialActionAuthorizer authorizer;
    private final TransactionTemplate tx;
    /** Read-only transactions for the calendar: a calendar read can never write. */
    private final TransactionTemplate readTx;
    private final Clock clock;
    /** Customer TDS claims under Finance review (optional: without it no claim is excluded - the earlier behaviour). */
    private com.AccountReceivableManagement.repo.tax_compliance.CustomerTdsDeductionRepository tdsClaims;

    @Autowired
    public PaymentReminderService(PaymentReminderPolicyRepository policyRepository,
                                  PaymentReminderRuleRepository ruleRepository,
                                  PaymentReminderRepository reminderRepository,
                                  PaymentReminderEscalationRepository escalationRepository,
                                  PaymentReminderEventRepository eventRepository,
                                  ReceivableRepository receivableRepository, InvoiceRepository invoiceRepository,
                                  InvoiceDeliveryRepository deliveryRepository,
                                  ClientRepository clientRepository, PaymentPromiseService promiseService,
                                  EmailService emailService, FinancialActionAuthorizer authorizer,
                                  PlatformTransactionManager transactionManager) {
        this(policyRepository, ruleRepository, reminderRepository, escalationRepository, eventRepository,
                receivableRepository, invoiceRepository, deliveryRepository, clientRepository, promiseService,
                emailService, authorizer, transactionManager, Clock.systemDefaultZone());
    }

    public PaymentReminderService(PaymentReminderPolicyRepository policyRepository,
                                  PaymentReminderRuleRepository ruleRepository,
                                  PaymentReminderRepository reminderRepository,
                                  PaymentReminderEscalationRepository escalationRepository,
                                  PaymentReminderEventRepository eventRepository,
                                  ReceivableRepository receivableRepository, InvoiceRepository invoiceRepository,
                                  InvoiceDeliveryRepository deliveryRepository,
                                  ClientRepository clientRepository, PaymentPromiseService promiseService,
                                  EmailService emailService, FinancialActionAuthorizer authorizer,
                                  PlatformTransactionManager transactionManager, Clock clock) {
        this.policyRepository = policyRepository;
        this.ruleRepository = ruleRepository;
        this.reminderRepository = reminderRepository;
        this.escalationRepository = escalationRepository;
        this.eventRepository = eventRepository;
        this.receivableRepository = receivableRepository;
        this.invoiceRepository = invoiceRepository;
        this.deliveryRepository = deliveryRepository;
        this.clientRepository = clientRepository;
        this.promiseService = promiseService;
        this.emailService = emailService;
        this.authorizer = authorizer;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.clock = clock;
    }

    @Autowired(required = false)
    public void setTdsClaims(com.AccountReceivableManagement.repo.tax_compliance.CustomerTdsDeductionRepository tdsClaims) {
        this.tdsClaims = tdsClaims;
    }

    // ================================================================ policy

    /** The policy in force and its active rules; built-in defaults (automatic OFF) until a manager saves one. */
    record Policy(PaymentReminderPolicy entity, boolean saved, List<PaymentReminderRule> rules) {
        boolean automatic() {
            return saved && Boolean.TRUE.equals(entity.getAutomaticEnabled());
        }

        boolean escalation() {
            return saved && Boolean.TRUE.equals(entity.getEscalationEnabled());
        }
    }

    Policy currentPolicy() {
        return policyRepository.findByPolicyKey(PaymentReminderPolicy.DEFAULT_KEY)
                .map(p -> new Policy(p, true,
                        ruleRepository.findByPaymentReminderPolicyIdAndActiveTrueOrderByOffsetDaysAsc(p.getPaymentReminderPolicyId())))
                .orElseGet(() -> new Policy(defaults(), false, DEFAULT_OFFSETS.stream()
                        .map(o -> PaymentReminderRule.builder().offsetDays(o).active(true).build()).toList()));
    }

    private static PaymentReminderPolicy defaults() {
        return PaymentReminderPolicy.builder().policyKey(PaymentReminderPolicy.DEFAULT_KEY).automaticEnabled(false)
                .minIntervalDays(3).maxRemindersPerInvoice(6).maxSendAttempts(3).pauseWhileCommitmentActive(true)
                .escalationEnabled(false).escalationDaysOverdue(30)
                .upcomingSubject(ReminderTemplates.UPCOMING_SUBJECT).upcomingBody(ReminderTemplates.UPCOMING_BODY)
                .dueSubject(ReminderTemplates.DUE_SUBJECT).dueBody(ReminderTemplates.DUE_BODY)
                .overdueSubject(ReminderTemplates.OVERDUE_SUBJECT).overdueBody(ReminderTemplates.OVERDUE_BODY)
                .build();
    }

    public ReminderDtos.PolicyView policy() {
        return tx.execute(s -> policyView(currentPolicy()));
    }

    /** Finance Manager (enforced by the controller): replaces the policy and its reminder points. */
    public ReminderDtos.PolicyView updatePolicy(ReminderDtos.PolicyRequest request) {
        Actor actor = authorizer.currentActor();
        ReminderTemplates.validate(request.upcoming().subject(), request.upcoming().body(), "The upcoming template");
        ReminderTemplates.validate(request.dueToday().subject(), request.dueToday().body(), "The due-today template");
        ReminderTemplates.validate(request.overdue().subject(), request.overdue().body(), "The overdue template");
        List<Integer> offsets = request.reminderOffsetsDays().stream().distinct().sorted().toList();
        if (offsets.size() != request.reminderOffsetsDays().size()) {
            throw new GlobalExceptionHandler.ValidationException("Each reminder offset may appear only once.");
        }
        return tx.execute(s -> {
            PaymentReminderPolicy p = policyRepository.findByPolicyKeyForUpdate(PaymentReminderPolicy.DEFAULT_KEY)
                    .orElseGet(PaymentReminderService::defaults);
            String before = p.getPaymentReminderPolicyId() == null ? "(defaults)"
                    : "automatic " + p.getAutomaticEnabled() + ", interval " + p.getMinIntervalDays() + "d, max "
                    + p.getMaxRemindersPerInvoice() + ", escalation " + p.getEscalationEnabled() + " at "
                    + p.getEscalationDaysOverdue() + "d";
            p.setAutomaticEnabled(request.automaticEnabled());
            p.setMinIntervalDays(request.minIntervalDays());
            p.setMaxRemindersPerInvoice(request.maxRemindersPerInvoice());
            p.setMaxSendAttempts(request.maxSendAttempts());
            p.setPauseWhileCommitmentActive(request.pauseWhileCommitmentActive());
            p.setEscalationEnabled(request.escalationEnabled());
            p.setEscalationDaysOverdue(request.escalationDaysOverdue());
            p.setEscalationAssigneeUserId(request.escalationAssigneeUserId());
            p.setEscalationAssigneeName(blank(request.escalationAssigneeName()));
            p.setUpcomingSubject(request.upcoming().subject().trim());
            p.setUpcomingBody(request.upcoming().body().strip());
            p.setDueSubject(request.dueToday().subject().trim());
            p.setDueBody(request.dueToday().body().strip());
            p.setOverdueSubject(request.overdue().subject().trim());
            p.setOverdueBody(request.overdue().body().strip());
            p.setUpdatedBy(actor.label());
            PaymentReminderPolicy saved = policyRepository.saveAndFlush(p);

            Map<Integer, PaymentReminderRule> existing = new HashMap<>();
            ruleRepository.findByPaymentReminderPolicyIdOrderByOffsetDaysAsc(saved.getPaymentReminderPolicyId())
                    .forEach(r -> existing.put(r.getOffsetDays(), r));
            LocalDateTime now = LocalDateTime.now(clock);
            for (PaymentReminderRule r : existing.values()) {
                if (Boolean.TRUE.equals(r.getActive()) && !offsets.contains(r.getOffsetDays())) {
                    r.setActive(false);
                    r.setDeactivatedAt(now);
                    ruleRepository.save(r);
                }
            }
            for (Integer offset : offsets) {
                PaymentReminderRule r = existing.get(offset);
                if (r == null) {
                    ruleRepository.save(PaymentReminderRule.builder()
                            .paymentReminderPolicyId(saved.getPaymentReminderPolicyId()).offsetDays(offset)
                            .active(true).build());
                } else if (!Boolean.TRUE.equals(r.getActive())) {
                    r.setActive(true);
                    r.setDeactivatedAt(null);
                    ruleRepository.save(r);
                }
            }
            event(null, null, null, ReminderEventType.POLICY_UPDATED, "Before: " + before + ". After: automatic "
                    + saved.getAutomaticEnabled() + ", points " + offsets + ", interval " + saved.getMinIntervalDays()
                    + "d, max " + saved.getMaxRemindersPerInvoice() + ", attempts " + saved.getMaxSendAttempts()
                    + ", pause on commitment " + saved.getPauseWhileCommitmentActive() + ", escalation "
                    + saved.getEscalationEnabled() + " at " + saved.getEscalationDaysOverdue() + "d.", actor);
            return policyView(currentPolicy());
        });
    }

    private static ReminderDtos.PolicyView policyView(Policy policy) {
        PaymentReminderPolicy p = policy.entity();
        return new ReminderDtos.PolicyView(policy.saved(), policy.automatic(),
                policy.rules().stream().map(PaymentReminderRule::getOffsetDays).toList(), p.getMinIntervalDays(),
                p.getMaxRemindersPerInvoice(), p.getMaxSendAttempts(), Boolean.TRUE.equals(p.getPauseWhileCommitmentActive()),
                policy.escalation(), p.getEscalationDaysOverdue(), p.getEscalationAssigneeUserId(),
                p.getEscalationAssigneeName(), new ReminderDtos.Template(p.getUpcomingSubject(), p.getUpcomingBody()),
                new ReminderDtos.Template(p.getDueSubject(), p.getDueBody()),
                new ReminderDtos.Template(p.getOverdueSubject(), p.getOverdueBody()), ReminderTemplates.PLACEHOLDERS,
                p.getUpdatedBy(), p.getUpdatedAt());
    }

    // ================================================================ eligibility

    /** Everything known about one outstanding-candidate invoice today. */
    record Position(Receivable receivable, Invoice invoice, String recipient, LocalDate today, long daysOverdue,
                    ReminderStage stage, PaymentReminderRule currentRule, CollectionsDtos.PromiseRow commitment,
                    long sentCount, PaymentReminder lastSent, IneligibleReason reason, BigDecimal tdsClaimUnderReview) {
        boolean eligible() {
            return reason == null;
        }

        /** What an ordinary payment reminder asks for: the outstanding balance less claims under Finance review. */
        BigDecimal remindable() {
            BigDecimal outstanding = receivable.getOutstandingBalance() == null ? BigDecimal.ZERO
                    : receivable.getOutstandingBalance();
            return outstanding.subtract(tdsClaimUnderReview).max(BigDecimal.ZERO);
        }
    }

    /** Evidenced customer TDS claims awaiting Finance acceptance on the receivable. */
    private BigDecimal tdsClaimUnderReview(Receivable r) {
        if (tdsClaims == null || r.getReceivableId() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal claimed = tdsClaims.sumEvidencedPendingByReceivable(r.getReceivableId());
        return claimed == null ? BigDecimal.ZERO : claimed;
    }

    private Position position(Receivable r, Policy policy) {
        LocalDate today = LocalDate.now(clock);
        Invoice invoice = r.getInvoice();
        LocalDate due = r.getDueDate();
        long daysOverdue = due == null ? 0 : Math.max(0, ChronoUnit.DAYS.between(due, today));
        ReminderStage stage = due == null ? null : due.isAfter(today) ? ReminderStage.BEFORE_DUE
                : due.isEqual(today) ? ReminderStage.DUE_TODAY : ReminderStage.OVERDUE;
        PaymentReminderRule rule = null;
        if (due != null) {
            for (PaymentReminderRule candidate : policy.rules()) {
                if (!due.plusDays(candidate.getOffsetDays()).isAfter(today)) {
                    rule = candidate; // rules are ordered by offset: the last one reached wins
                }
            }
        }
        CollectionsDtos.PromiseRow commitment = openCommitment(invoice.getInvoiceId());
        long sent = reminderRepository.countByInvoiceIdAndStatusIn(invoice.getInvoiceId(), SENT_STATES);
        PaymentReminder last = reminderRepository.findFirstByInvoiceIdAndStatusInOrderBySentAtDesc(
                invoice.getInvoiceId(), SENT_STATES).orElse(null);
        String recipient = recipient(invoice, r.getClientId());
        PaymentReminderPolicy p = policy.entity();

        BigDecimal underReview = tdsClaimUnderReview(r);
        IneligibleReason reason = null;
        if (!isDispatched(invoice)) {
            reason = IneligibleReason.INVOICE_NOT_SENT;
        } else if (due == null) {
            reason = IneligibleReason.NO_DUE_DATE;
        } else if (r.getOutstandingBalance() == null || r.getOutstandingBalance().signum() <= 0) {
            reason = IneligibleReason.FULLY_PAID;
        } else if (underReview.signum() > 0 && r.getOutstandingBalance().compareTo(underReview) <= 0) {
            reason = IneligibleReason.TDS_CLAIM_UNDER_REVIEW;
        } else if (recipient == null) {
            reason = IneligibleReason.NO_RECIPIENT;
        } else if (sent >= p.getMaxRemindersPerInvoice()) {
            reason = IneligibleReason.MAX_REMINDERS_REACHED;
        } else if (Boolean.TRUE.equals(p.getPauseWhileCommitmentActive()) && commitment != null
                && COMMITMENT_ACTIVE.contains(commitment.status())) {
            reason = IneligibleReason.COMMITMENT_ACTIVE;
        } else if (last != null && last.getSentAt() != null
                && last.getSentAt().toLocalDate().plusDays(p.getMinIntervalDays()).isAfter(today)) {
            reason = IneligibleReason.TOO_SOON;
        }
        return new Position(r, invoice, recipient, today, daysOverdue, stage, rule, commitment, sent, last, reason,
                underReview);
    }

    /**
     * Whether the invoice was delivered to the customer - the same rule as
     * {@code ReceivableServiceImpl.validateInvoiceDispatched}, which decides whether a receivable may exist: an
     * approved status ({@link #DISPATCHABLE_STATUSES}; READY_TO_SEND and APPROVED cover invoices delivered before
     * the SENT status existed) AND at least one SENT (or local-demo SIMULATED) delivery record. A status alone is
     * never enough. Read only: neither the invoice nor its deliveries are changed.
     */
    boolean isDispatched(Invoice invoice) {
        return invoice != null && DISPATCHABLE_STATUSES.contains(invoice.getStatus())
                && hasSuccessfulDelivery(invoice.getInvoiceId());
    }

    private boolean hasSuccessfulDelivery(UUID invoiceId) {
        return deliveryRepository.existsByInvoiceIdAndStatus(invoiceId, InvoiceDeliveryStatus.SENT)
                || deliveryRepository.existsByInvoiceIdAndStatus(invoiceId, InvoiceDeliveryStatus.SIMULATED);
    }

    /** The invoice's OPEN commitment schedule with its derived status (read from Promise-to-Pay, never changed). */
    private CollectionsDtos.PromiseRow openCommitment(UUID invoiceId) {
        return promiseService.list(null, invoiceId, null, null, null, null, 0, 50, null, null).getContent().stream()
                .filter(row -> row.state() == PromiseState.OPEN).findFirst().orElse(null);
    }

    /** The invoice's billing email (where the invoice was sent), else the customer's registered email. */
    private String recipient(Invoice invoice, UUID clientId) {
        String address = FollowUpEmailService.validAddress(invoice.getEmail());
        if (address == null) {
            address = clientRepository.findById(clientId).map(Client::getEmail)
                    .map(FollowUpEmailService::validAddress).orElse(null);
        }
        return address;
    }

    /** Eligible-invoice list: outstanding sent invoices with their reminder position (filters optional). */
    public PagedResponse<ReminderDtos.EligibleInvoice> eligibleInvoices(UUID customerId, String stage,
                                                                         Boolean eligibleOnly, int page, int size) {
        checkPage(page, size);
        ReminderStage wantedStage = parse(ReminderStage.class, stage, "stage");
        return tx.execute(s -> {
            Policy policy = currentPolicy();
            List<ReminderDtos.EligibleInvoice> rows = new ArrayList<>();
            for (Receivable r : receivableRepository.findOutstanding(customerId, null, null)) {
                ReminderDtos.EligibleInvoice row = eligibleView(position(r, policy), policy);
                if ((wantedStage == null || row.stage() == wantedStage)
                        && (!Boolean.TRUE.equals(eligibleOnly) || row.eligible())) {
                    rows.add(row);
                }
            }
            rows.sort(Comparator.comparing(ReminderDtos.EligibleInvoice::daysOverdue).reversed()
                    .thenComparing(ReminderDtos.EligibleInvoice::dueDate, Comparator.nullsLast(Comparator.naturalOrder())));
            return page(rows, page, size);
        });
    }

    private ReminderDtos.EligibleInvoice eligibleView(Position p, Policy policy) {
        Receivable r = p.receivable();
        UUID invoiceId = p.invoice().getInvoiceId();
        LocalDate next = reminderRepository.findByInvoiceIdAndStatusIn(invoiceId, EnumSet.of(ReminderStatus.PENDING))
                .stream().map(PaymentReminder::getScheduledDate).min(Comparator.naturalOrder()).orElse(null);
        if (next == null && policy.automatic() && r.getDueDate() != null && p.reason() != IneligibleReason.FULLY_PAID) {
            next = policy.rules().stream().map(rule -> r.getDueDate().plusDays(rule.getOffsetDays()))
                    .filter(d -> d.isAfter(p.today())).min(Comparator.naturalOrder()).orElse(null);
        }
        BigDecimal outstanding = r.getOutstandingBalance();
        String paymentStatus = outstanding == null || outstanding.signum() <= 0 ? "PAID"
                : outstanding.compareTo(r.getInvoiceAmount()) < 0 ? "PARTIALLY_PAID" : "OPEN";
        EscalationStatus escalation = escalationRepository.findByActiveKey(invoiceId)
                .map(PaymentReminderEscalation::getStatus).orElse(null);
        return new ReminderDtos.EligibleInvoice(invoiceId, r.getInvoiceNumber(), r.getClientId(), r.getClientName(),
                p.recipient(), r.getCurrencyCode(), r.getInvoiceAmount(), outstanding, paymentStatus,
                r.getInvoiceDate(), r.getDueDate(), p.daysOverdue(), p.stage(),
                p.currentRule() != null ? p.currentRule().getOffsetDays() : null, p.eligible(), p.reason(),
                p.sentCount(), p.lastSent() != null ? p.lastSent().getSentAt() : null, next,
                p.commitment() != null ? p.commitment().status() : null,
                p.commitment() != null ? p.commitment().nextPromisedDate() : null, escalation,
                p.tdsClaimUnderReview(), p.remindable());
    }

    // ================================================================ manual scheduling

    /** Schedules a reminder for a date (today or later); the scheduler sends it then, after re-checking eligibility. */
    public ReminderDtos.ReminderView schedule(ReminderDtos.ScheduleRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION);
        String key = blank(request.idempotencyKey());
        validateCustom(request.subject(), request.body());
        return tx.execute(s -> {
            if (key != null) {
                Optional<PaymentReminder> existing = reminderRepository.findByIdempotencyKey(key);
                if (existing.isPresent()) {
                    return view(sameInvoice(existing.get(), request.invoiceId()));
                }
            }
            LocalDate today = LocalDate.now(clock);
            if (request.scheduledDate().isBefore(today)) {
                throw new GlobalExceptionHandler.ValidationException("The reminder date cannot be in the past.");
            }
            Policy policy = currentPolicy();
            Position p = position(receivableOf(request.invoiceId()), policy);
            requireSchedulable(p);
            if (p.reason() == IneligibleReason.COMMITMENT_ACTIVE && p.commitment().nextPromisedDate() != null
                    && !request.scheduledDate().isAfter(p.commitment().nextPromisedDate())) {
                throw new GlobalExceptionHandler.ValidationException("A payment commitment is active until "
                        + p.commitment().nextPromisedDate() + "; schedule the reminder after that date.");
            }
            PaymentReminder saved = saveUnique(newReminder(p, ReminderTrigger.MANUAL, null, request.scheduledDate(),
                    request.subject(), request.body(), null, key, actor));
            event(saved, ReminderEventType.SCHEDULED, "Manual reminder scheduled for " + saved.getScheduledDate()
                    + " (" + saved.getStage() + ").", actor);
            return view(saved);
        });
    }

    /** Reschedules a PENDING (or FAILED) reminder. */
    public ReminderDtos.ReminderView reschedule(UUID reminderId, ReminderDtos.RescheduleRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION);
        return tx.execute(s -> {
            PaymentReminder r = load(reminderId);
            if (r.getStatus() != ReminderStatus.PENDING && r.getStatus() != ReminderStatus.FAILED) {
                throw new GlobalExceptionHandler.ValidationException("Only a PENDING or FAILED reminder can be "
                        + "rescheduled (this one is " + r.getStatus() + ").");
            }
            if (request.scheduledDate().isBefore(LocalDate.now(clock))) {
                throw new GlobalExceptionHandler.ValidationException("The reminder date cannot be in the past.");
            }
            LocalDate before = r.getScheduledDate();
            r.setScheduledDate(request.scheduledDate());
            r.setStatus(ReminderStatus.PENDING);
            r.setAttempts(0);
            r.setFailureReason(null);
            reminderRepository.saveAndFlush(r);
            event(r, ReminderEventType.RESCHEDULED, before + " -> " + request.scheduledDate() + ": "
                    + request.reason().trim(), actor);
            return view(r);
        });
    }

    public ReminderDtos.ReminderView cancel(UUID reminderId, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION);
        String why = required(reason, "A cancellation reason is required.", 1000);
        return tx.execute(s -> {
            PaymentReminder r = load(reminderId);
            if (r.getStatus() != ReminderStatus.PENDING && r.getStatus() != ReminderStatus.FAILED) {
                throw new GlobalExceptionHandler.ValidationException("Only a PENDING or FAILED reminder can be "
                        + "cancelled (this one is " + r.getStatus() + ").");
            }
            r.setStatus(ReminderStatus.CANCELLED);
            r.setCancelledAt(LocalDateTime.now(clock));
            r.setCancelledBy(actor.label());
            r.setCancelReason(why);
            reminderRepository.saveAndFlush(r);
            event(r, ReminderEventType.CANCELLED, why, actor);
            return view(r);
        });
    }

    // ================================================================ sending

    /** Sends a reminder for the invoice now (explicit Finance action). */
    public ReminderDtos.ReminderView sendNow(ReminderDtos.SendRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION);
        String key = blank(request.idempotencyKey());
        String override = blank(request.overrideReason());
        validateCustom(request.subject(), request.body());
        UUID reminderId = tx.execute(s -> {
            if (key != null) {
                Optional<PaymentReminder> existing = reminderRepository.findByIdempotencyKey(key);
                if (existing.isPresent()) {
                    return sameInvoice(existing.get(), request.invoiceId()).getPaymentReminderId();
                }
            }
            Position p = position(receivableOf(request.invoiceId()), currentPolicy());
            requireSchedulable(p);
            if (p.reason() != null && (override == null || !OVERRIDABLE.contains(p.reason()))) {
                throw new GlobalExceptionHandler.ValidationException(describe(p) + (OVERRIDABLE.contains(p.reason())
                        ? " Give an override reason to send anyway." : ""));
            }
            if (key == null) {
                refuseRecentManual(request.invoiceId());
            }
            PaymentReminder saved = saveUnique(newReminder(p, ReminderTrigger.MANUAL, null, p.today(),
                    request.subject(), request.body(), override, key, actor));
            event(saved, ReminderEventType.SCHEDULED, "Manual reminder requested for immediate sending"
                    + (override != null ? " (override: " + override + ")" : "") + ".", actor);
            return saved.getPaymentReminderId();
        });
        deliver(reminderId, actor, EnumSet.of(ReminderStatus.PENDING));
        return tx.execute(s -> view(load(reminderId)));
    }

    /** Sends an existing PENDING or FAILED reminder now (re-checking eligibility). */
    public ReminderDtos.ReminderView sendExisting(UUID reminderId, String overrideReason) {
        Actor actor = authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION);
        String override = blank(overrideReason);
        tx.executeWithoutResult(s -> {
            PaymentReminder r = load(reminderId);
            if (r.getStatus() != ReminderStatus.PENDING && r.getStatus() != ReminderStatus.FAILED) {
                throw new GlobalExceptionHandler.ValidationException("Only a PENDING or FAILED reminder can be sent "
                        + "(this one is " + r.getStatus() + ").");
            }
            if (override != null && !override.equals(r.getOverrideReason())) {
                r.setOverrideReason(override.length() > 500 ? override.substring(0, 500) : override);
                reminderRepository.saveAndFlush(r);
            }
        });
        Outcome outcome = deliver(reminderId, actor, EnumSet.of(ReminderStatus.PENDING, ReminderStatus.FAILED));
        if (outcome == Outcome.NOT_CLAIMED) {
            throw new GlobalExceptionHandler.DuplicateResourceException("This reminder is already being sent.");
        }
        return tx.execute(s -> view(load(reminderId)));
    }

    enum Outcome { SENT, FAILED, SKIPPED, NOT_CLAIMED }

    private record Prepared(String messageId, String recipient, String subject, String body) {
    }

    /**
     * Claim -> re-check eligibility and render (one transaction) -> SMTP (no transaction) -> outcome (one
     * transaction). Only the process whose claim succeeds sends.
     */
    Outcome deliver(UUID reminderId, Actor actor, Set<ReminderStatus> claimable) {
        LocalDateTime now = LocalDateTime.now(clock);
        Object prepared = tx.execute(s -> {
            if (reminderRepository.claim(reminderId, claimable, now) == 0) {
                return Outcome.NOT_CLAIMED;
            }
            PaymentReminder r = load(reminderId);
            Policy policy = currentPolicy();
            Position p = position(receivableRepository.findById(r.getReceivableId()).orElseThrow(), policy);
            IneligibleReason reason = p.reason();
            if (reason != null && r.getOverrideReason() != null && OVERRIDABLE.contains(reason)) {
                reason = null; // Finance chose to send anyway (recorded on the reminder)
            }
            if (reason != null) {
                r.setStatus(ReminderStatus.SKIPPED);
                r.setSkipReason(reason);
                reminderRepository.save(r);
                event(r, ReminderEventType.SKIPPED, describe(p), actor);
                return Outcome.SKIPPED;
            }
            Map<String, String> values = values(p);
            String subject = r.getCustomSubject() != null ? ReminderTemplates.render(r.getCustomSubject(), values)
                    : ReminderTemplates.render(subjectTemplate(policy, p.stage()), values);
            String bodyTemplate = r.getCustomBody() != null ? r.getCustomBody() : bodyTemplate(policy, p.stage());
            String body = ReminderTemplates.render(bodyTemplate, values);
            if (p.tdsClaimUnderReview().signum() > 0 && !bodyTemplate.contains("tdsClaimUnderReview")) {
                // the amount asked for excludes the claim: say so, so the figures in the email reconcile
                body = body + "\n\nNote: the outstanding amount above excludes your TDS deduction of "
                        + p.receivable().getCurrencyCode() + " " + money(p.tdsClaimUnderReview())
                        + ", which our Finance team is reviewing against the documents you provided.";
            }
            if (subject.length() > 255) {
                subject = subject.substring(0, 255);
            }
            if (r.getMessageId() == null) {
                r.setMessageId(emailService.newMessageId());
            }
            r.setStage(p.stage());
            r.setDueDate(p.receivable().getDueDate());
            r.setRecipientEmail(p.recipient());
            r.setSubject(subject);
            r.setBody(body);
            r.setCurrencyCode(p.receivable().getCurrencyCode());
            // the amount the reminder asks for (outstanding less TDS claims under Finance review)
            r.setOutstandingAtSend(p.remindable());
            reminderRepository.save(r);
            event(r, ReminderEventType.SEND_REQUESTED, "Attempt " + r.getAttempts() + " to " + p.recipient()
                    + ", outstanding " + r.getCurrencyCode() + " " + money(r.getOutstandingAtSend())
                    + (p.tdsClaimUnderReview().signum() > 0 ? " (excludes TDS claim under Finance review "
                    + money(p.tdsClaimUnderReview()) + "; balance " + money(p.receivable().getOutstandingBalance()) + ")"
                    : "") + ", Message-ID "
                    + r.getMessageId() + (r.getOverrideReason() != null ? ", override: " + r.getOverrideReason() : ""),
                    actor);
            return new Prepared(r.getMessageId(), p.recipient(), subject, body);
        });
        if (prepared instanceof Outcome outcome) {
            return outcome;
        }
        Prepared send = (Prepared) prepared;
        try {
            String sentId = emailService.sendMessage(send.messageId(), send.recipient(), List.of(), send.subject(),
                    send.body());
            boolean simulated = emailService.isSimulated();
            tx.executeWithoutResult(s -> {
                PaymentReminder r = load(reminderId);
                if (sentId != null && !sentId.equals(r.getMessageId())) {
                    r.setMessageId(sentId);
                }
                r.setStatus(simulated ? ReminderStatus.SIMULATED : ReminderStatus.SENT);
                r.setSentAt(LocalDateTime.now(clock));
                r.setFailureReason(null);
                reminderRepository.save(r);
                event(r, ReminderEventType.SENT, simulated ? "SIMULATED (local-demo): nothing left the machine."
                        : "Accepted by the mail provider (inbox delivery is not confirmed).", actor);
            });
            return Outcome.SENT;
        } catch (EmailDeliveryException | UnsupportedOperationException ex) {
            log.warn("[PaymentReminder] reminder {} not sent: {}", reminderId, ex.getClass().getSimpleName());
            tx.executeWithoutResult(s -> {
                PaymentReminder r = load(reminderId);
                r.setStatus(ReminderStatus.FAILED);
                r.setFailureReason("The mail provider did not accept the email (" + ex.getClass().getSimpleName()
                        + "); attempt " + r.getAttempts() + ".");
                reminderRepository.save(r);
                event(r, ReminderEventType.SEND_FAILED, r.getFailureReason(), actor);
            });
            return Outcome.FAILED;
        }
    }

    // ================================================================ scheduler

    /**
     * One scheduler run: (1) schedule automatic reminders (policy ON) for the latest reminder point each outstanding
     * invoice has reached, (2) send every due PENDING reminder and retry FAILED ones with attempts left, (3) escalate
     * long-overdue invoices and resolve escalations of invoices now fully paid. Safe to run concurrently on several
     * instances: unique keys and the send claim decide; losers simply skip.
     */
    public ReminderDtos.RunResult runOnce() {
        Policy policy = tx.execute(s -> currentPolicy());
        int scheduled = policy.automatic() ? planAutomatic() : 0;

        int sent = 0;
        int failed = 0;
        int skipped = 0;
        int notClaimed = 0;
        LocalDateTime now = LocalDateTime.now(clock);
        List<UUID> due = tx.execute(s -> reminderRepository.findDue(LocalDate.now(clock),
                policy.entity().getMaxSendAttempts(), now.minus(RETRY_DELAY), PageRequest.of(0, BATCH)));
        for (UUID id : due) {
            try {
                switch (deliver(id, Actor.SYSTEM, EnumSet.of(ReminderStatus.PENDING, ReminderStatus.FAILED))) {
                    case SENT -> sent++;
                    case FAILED -> failed++;
                    case SKIPPED -> skipped++;
                    case NOT_CLAIMED -> notClaimed++;
                }
            } catch (RuntimeException ex) {
                failed++;
                log.warn("[PaymentReminder] reminder {} could not be processed: {}", id, ex.getClass().getSimpleName());
            }
        }
        int[] escalation = policy.escalation() ? escalate() : new int[]{0, 0};
        int resolved = escalation[1] + (policy.escalation() ? 0 : resolvePaidEscalations());
        return new ReminderDtos.RunResult(scheduled, sent, failed, skipped, escalation[0], resolved, notClaimed);
    }

    private int planAutomatic() {
        List<UUID> receivableIds = tx.execute(s -> receivableRepository.findOutstanding(null, null, null).stream()
                .map(Receivable::getReceivableId).toList());
        int created = 0;
        for (UUID receivableId : receivableIds) {
            try {
                Boolean made = tx.execute(s -> {
                    Policy policy = currentPolicy();
                    Position p = position(receivableRepository.findById(receivableId).orElseThrow(), policy);
                    if (p.currentRule() == null || !p.eligible()) {
                        return false; // re-evaluated next run (e.g. once a commitment is missed)
                    }
                    String dedupe = p.invoice().getInvoiceId() + ":" + p.currentRule().getPaymentReminderRuleId();
                    if (reminderRepository.existsByDedupeKey(dedupe)) {
                        return false;
                    }
                    PaymentReminder reminder = newReminder(p, ReminderTrigger.AUTOMATIC, p.currentRule(), p.today(),
                            null, null, null, null, Actor.SYSTEM);
                    reminder.setDedupeKey(dedupe); // unique: a concurrent run inserting the same point fails here
                    PaymentReminder saved = reminderRepository.saveAndFlush(reminder);
                    event(saved, ReminderEventType.SCHEDULED, "Automatic reminder (" + offsetText(p.currentRule()
                            .getOffsetDays()) + ").", Actor.SYSTEM);
                    return true;
                });
                created += Boolean.TRUE.equals(made) ? 1 : 0;
            } catch (DataIntegrityViolationException ex) {
                // another instance scheduled the same reminder point first
            } catch (RuntimeException ex) {
                log.warn("[PaymentReminder] planning skipped receivable {}: {}", receivableId, ex.getClass().getSimpleName());
            }
        }
        return created;
    }

    /** @return {escalated, resolved} */
    private int[] escalate() {
        int resolved = resolvePaidEscalations();
        List<UUID> receivableIds = tx.execute(s -> receivableRepository.findOutstanding(null, null, null).stream()
                .map(Receivable::getReceivableId).toList());
        int escalated = 0;
        for (UUID receivableId : receivableIds) {
            try {
                Boolean made = tx.execute(s -> {
                    Policy policy = currentPolicy();
                    Receivable r = receivableRepository.findById(receivableId).orElseThrow();
                    Position p = position(r, policy);
                    if (p.reason() == IneligibleReason.INVOICE_NOT_SENT || p.reason() == IneligibleReason.FULLY_PAID
                            || p.daysOverdue() < policy.entity().getEscalationDaysOverdue()
                            || escalationRepository.findByActiveKey(p.invoice().getInvoiceId()).isPresent()) {
                        return false;
                    }
                    PaymentReminderEscalation e = createEscalation(p, policy, true, "Overdue " + p.daysOverdue()
                            + " days (policy threshold " + policy.entity().getEscalationDaysOverdue() + ")"
                            + (p.commitment() != null ? "; commitment " + p.commitment().status() : ""),
                            policy.entity().getEscalationAssigneeUserId(), policy.entity().getEscalationAssigneeName(),
                            Actor.SYSTEM);
                    return e != null;
                });
                escalated += Boolean.TRUE.equals(made) ? 1 : 0;
            } catch (DataIntegrityViolationException ex) {
                // another instance escalated it first
            } catch (RuntimeException ex) {
                log.warn("[PaymentReminder] escalation skipped receivable {}: {}", receivableId, ex.getClass().getSimpleName());
            }
        }
        return new int[]{escalated, resolved};
    }

    /** Resolves open escalations whose invoice Payment Tracking now shows fully paid. */
    private int resolvePaidEscalations() {
        List<UUID> open = tx.execute(s -> escalationRepository.findByStatusIn(ESCALATION_OPEN).stream()
                .map(PaymentReminderEscalation::getPaymentReminderEscalationId).toList());
        int resolved = 0;
        for (UUID id : open) {
            Boolean done = tx.execute(s -> {
                PaymentReminderEscalation e = escalationRepository.findByIdForUpdate(id).orElseThrow();
                BigDecimal outstanding = receivableRepository.findById(e.getReceivableId())
                        .map(Receivable::getOutstandingBalance).orElse(null);
                if (!ESCALATION_OPEN.contains(e.getStatus()) || outstanding == null || outstanding.signum() > 0) {
                    return false;
                }
                closeEscalation(e, "Invoice fully paid (Payment Tracking shows no outstanding balance).", Actor.SYSTEM);
                return true;
            });
            resolved += Boolean.TRUE.equals(done) ? 1 : 0;
        }
        return resolved;
    }

    // ================================================================ escalation (manual)

    /** Raises an escalation manually (any finance role). */
    public ReminderDtos.EscalationView escalateManually(ReminderDtos.EscalateRequest request) {
        Actor actor = authorizer.currentActor();
        try {
            return tx.execute(s -> {
                Policy policy = currentPolicy();
                Position p = position(receivableOf(request.invoiceId()), policy);
                if (p.reason() == IneligibleReason.INVOICE_NOT_SENT || p.reason() == IneligibleReason.FULLY_PAID) {
                    throw new GlobalExceptionHandler.ValidationException(describe(p));
                }
                if (escalationRepository.findByActiveKey(request.invoiceId()).isPresent()) {
                    throw new GlobalExceptionHandler.DuplicateResourceException("This invoice is already escalated.");
                }
                Long assignee = request.assigneeUserId() != null ? request.assigneeUserId()
                        : policy.entity().getEscalationAssigneeUserId();
                String name = request.assigneeUserId() != null ? blank(request.assigneeName())
                        : policy.entity().getEscalationAssigneeName();
                return escalationView(createEscalation(p, policy, false, request.reason().trim(), assignee, name, actor));
            });
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException("This invoice is already escalated.");
        }
    }

    public ReminderDtos.EscalationView assignEscalation(UUID id, ReminderDtos.AssignRequest request) {
        Actor actor = authorizer.currentActor();
        return tx.execute(s -> {
            PaymentReminderEscalation e = openEscalation(id);
            String before = e.getAssignedToName();
            e.setAssignedToUserId(request.assigneeUserId());
            e.setAssignedToName(request.assigneeName().trim());
            escalationRepository.save(e);
            event(e, ReminderEventType.ESCALATION_ASSIGNED, (before == null ? "(unassigned)" : before) + " -> "
                    + e.getAssignedToName() + (blank(request.note()) != null ? ": " + request.note().trim() : ""), actor);
            return escalationView(e);
        });
    }

    public ReminderDtos.EscalationView acknowledgeEscalation(UUID id) {
        Actor actor = authorizer.currentActor();
        return tx.execute(s -> {
            PaymentReminderEscalation e = openEscalation(id);
            if (e.getStatus() != EscalationStatus.OPEN) {
                throw new GlobalExceptionHandler.ValidationException("The escalation is already " + e.getStatus() + ".");
            }
            e.setStatus(EscalationStatus.ACKNOWLEDGED);
            e.setAcknowledgedAt(LocalDateTime.now(clock));
            e.setAcknowledgedBy(actor.label());
            escalationRepository.save(e);
            event(e, ReminderEventType.ESCALATION_ACKNOWLEDGED, null, actor);
            return escalationView(e);
        });
    }

    public ReminderDtos.EscalationView resolveEscalation(UUID id, String note) {
        Actor actor = authorizer.currentActor();
        String why = required(note, "A resolution note is required.", 2000);
        return tx.execute(s -> {
            PaymentReminderEscalation e = openEscalation(id);
            closeEscalation(e, why, actor);
            return escalationView(e);
        });
    }

    public PagedResponse<ReminderDtos.EscalationView> escalations(String status, UUID customerId, Long assignedTo,
                                                                  int page, int size) {
        checkPage(page, size);
        EscalationStatus wanted = parse(EscalationStatus.class, status, "status");
        return tx.execute(s -> {
            Page<PaymentReminderEscalation> result = escalationRepository.search(wanted, customerId, assignedTo,
                    PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "escalatedAt")));
            return PagedResponse.of(result, result.getContent().stream().map(PaymentReminderService::escalationView).toList());
        });
    }

    private PaymentReminderEscalation createEscalation(Position p, Policy policy, boolean automatic, String reason,
                                                       Long assigneeId, String assigneeName, Actor actor) {
        Receivable r = p.receivable();
        PaymentReminderEscalation e = escalationRepository.saveAndFlush(PaymentReminderEscalation.builder()
                .invoiceId(p.invoice().getInvoiceId()).receivableId(r.getReceivableId())
                .invoiceNumber(r.getInvoiceNumber()).clientId(r.getClientId()).clientName(r.getClientName())
                .status(EscalationStatus.OPEN).activeKey(p.invoice().getInvoiceId())
                .reason(reason.length() > 1000 ? reason.substring(0, 1000) : reason).automatic(automatic)
                .daysOverdue((int) p.daysOverdue()).outstandingAmount(r.getOutstandingBalance())
                .currencyCode(r.getCurrencyCode()).remindersSent((int) p.sentCount())
                .assignedToUserId(assigneeId).assignedToName(assigneeName)
                .escalatedAt(LocalDateTime.now(clock)).escalatedBy(actor.label()).build());
        event(e, ReminderEventType.ESCALATED, (automatic ? "Automatic: " : "Manual: ") + reason + "; outstanding "
                + r.getCurrencyCode() + " " + money(r.getOutstandingBalance()) + "; assigned to "
                + (assigneeName != null ? assigneeName : "(unassigned)"), actor);
        return e;
    }

    private void closeEscalation(PaymentReminderEscalation e, String note, Actor actor) {
        e.setStatus(EscalationStatus.RESOLVED);
        e.setActiveKey(null);
        e.setResolvedAt(LocalDateTime.now(clock));
        e.setResolvedBy(actor.label());
        e.setResolutionNote(note);
        escalationRepository.save(e);
        event(e, ReminderEventType.ESCALATION_RESOLVED, note, actor);
    }

    private PaymentReminderEscalation openEscalation(UUID id) {
        PaymentReminderEscalation e = escalationRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Escalation not found."));
        if (!ESCALATION_OPEN.contains(e.getStatus())) {
            throw new GlobalExceptionHandler.ValidationException("The escalation is already " + e.getStatus() + ".");
        }
        return e;
    }

    // ================================================================ history, lists, dashboard

    public ReminderDtos.InvoiceHistory invoiceHistory(UUID invoiceId) {
        return tx.execute(s -> {
            Receivable r = receivableOf(invoiceId);
            Policy policy = currentPolicy();
            return new ReminderDtos.InvoiceHistory(eligibleView(position(r, policy), policy),
                    reminderRepository.findByInvoiceIdOrderByCreatedAtDesc(invoiceId).stream()
                            .map(PaymentReminderService::view).toList(),
                    escalationRepository.findByInvoiceIdOrderByEscalatedAtDesc(invoiceId).stream()
                            .map(PaymentReminderService::escalationView).toList(),
                    eventRepository.findByInvoiceIdOrderByOccurredAtAsc(invoiceId).stream()
                            .map(e -> new ReminderDtos.EventView(e.getEventType().name(), e.getPaymentReminderId(),
                                    e.getPaymentReminderEscalationId(), e.getNote(), e.getActorName(),
                                    e.getOccurredAt())).toList());
        });
    }

    public PagedResponse<ReminderDtos.ReminderView> reminders(String status, UUID customerId, UUID invoiceId,
                                                              LocalDate fromDate, LocalDate toDate, int page, int size) {
        checkPage(page, size);
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new GlobalExceptionHandler.ValidationException("fromDate must be on or before toDate.");
        }
        ReminderStatus wanted = parse(ReminderStatus.class, status, "status");
        return tx.execute(s -> {
            Page<PaymentReminder> result = reminderRepository.search(wanted, customerId, invoiceId, fromDate, toDate,
                    PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "scheduledDate", "createdAt")));
            return PagedResponse.of(result, result.getContent().stream().map(PaymentReminderService::view).toList());
        });
    }

    public ReminderDtos.ReminderView reminder(UUID reminderId) {
        return tx.execute(s -> view(load(reminderId)));
    }

    // ================================================================ calendar (read only)

    /** Widest calendar range accepted (a year, leap day included) - the calendar never reads unbounded. */
    static final int MAX_CALENDAR_DAYS = 366;
    /** Calendar sort fields (API name -> entity property). */
    private static final Map<String, String> CALENDAR_SORT = Map.of(
            "SCHEDULEDDATE", "scheduledDate", "SCHEDULEDAT", "scheduledDate", "DUEDATE", "dueDate",
            "INVOICENUMBER", "invoiceNumber", "CUSTOMERNAME", "clientName", "STATUS", "status",
            "CREATEDAT", "createdAt", "SENTAT", "sentAt");

    /**
     * Reminders whose scheduled date falls in [{@code startDate}, {@code endDate}] (both inclusive, the application's
     * time zone), whatever their status - history included - with the invoice's current outstanding balance, open
     * escalation and open commitment. Read only: nothing is scheduled, sent, escalated or changed. Invoice, escalation
     * and commitment details are read in bulk for the page (no per-row queries).
     */
    public PagedResponse<ReminderDtos.CalendarItem> calendar(LocalDate startDate, LocalDate endDate, UUID customerId,
                                                             UUID invoiceId, String status, int page, int size,
                                                             String sort) {
        checkCalendarRange(startDate, endDate);
        checkPage(page, size);
        ReminderStatus wanted = parse(ReminderStatus.class, status, "status");
        Sort order = calendarSort(sort);
        return readTx.execute(s -> {
            checkCalendarFilters(customerId, invoiceId);
            Page<PaymentReminder> result = reminderRepository.search(wanted, customerId, invoiceId, startDate, endDate,
                    PageRequest.of(page, size, order));
            List<PaymentReminder> rows = result.getContent();
            if (rows.isEmpty()) {
                return PagedResponse.of(result, List.<ReminderDtos.CalendarItem>of());
            }
            PaymentReminderPolicy policy = currentPolicy().entity();
            Set<UUID> invoiceIds = new HashSet<>();
            Set<UUID> receivableIds = new HashSet<>();
            for (PaymentReminder r : rows) {
                invoiceIds.add(r.getInvoiceId());
                receivableIds.add(r.getReceivableId());
            }
            Map<UUID, Receivable> receivables = new HashMap<>();
            receivableRepository.findAllById(receivableIds).forEach(r -> receivables.put(r.getReceivableId(), r));
            Map<UUID, PaymentReminderEscalation> escalations = new HashMap<>();
            escalationRepository.findByActiveKeyIn(invoiceIds).forEach(e -> escalations.put(e.getInvoiceId(), e));
            Map<UUID, CollectionsDtos.PromiseRow> commitments = promiseService.openCommitments(invoiceIds);
            return PagedResponse.of(result, rows.stream().map(r -> calendarItem(r, policy,
                    receivables.get(r.getReceivableId()), escalations.get(r.getInvoiceId()),
                    commitments.get(r.getInvoiceId()))).toList());
        });
    }

    /**
     * Counts of the reminders scheduled in the same range as {@link #calendar} (optionally one customer's), each
     * counted once by its persisted status, plus the PENDING/FAILED ones held back by an active commitment and the
     * escalations raised in the range. Read only.
     */
    public ReminderDtos.CalendarSummary calendarSummary(LocalDate startDate, LocalDate endDate, UUID customerId) {
        checkCalendarRange(startDate, endDate);
        return readTx.execute(s -> {
            checkCalendarFilters(customerId, null);
            Map<ReminderStatus, Long> counts = new EnumMap<>(ReminderStatus.class);
            for (Object[] row : reminderRepository.countByStatusScheduledBetween(startDate, endDate, customerId)) {
                counts.put((ReminderStatus) row[0], ((Number) row[1]).longValue());
            }
            long paused = 0;
            if (Boolean.TRUE.equals(currentPolicy().entity().getPauseWhileCommitmentActive())) {
                List<UUID> held = reminderRepository.findNonOverriddenInvoiceIdsScheduledBetween(
                        EnumSet.of(ReminderStatus.PENDING, ReminderStatus.FAILED), startDate, endDate, customerId);
                Map<UUID, CollectionsDtos.PromiseRow> commitments = promiseService.openCommitments(new HashSet<>(held));
                paused = held.stream().filter(id -> commitmentActive(commitments.get(id))).count();
            }
            long escalated = escalationRepository.countEscalatedBetween(startDate.atStartOfDay(),
                    endDate.plusDays(1).atStartOfDay(), customerId);
            return new ReminderDtos.CalendarSummary(startDate, endDate, customerId,
                    counts.values().stream().mapToLong(Long::longValue).sum(),
                    counts.getOrDefault(ReminderStatus.PENDING, 0L), counts.getOrDefault(ReminderStatus.SENDING, 0L),
                    counts.getOrDefault(ReminderStatus.SENT, 0L), counts.getOrDefault(ReminderStatus.SIMULATED, 0L),
                    counts.getOrDefault(ReminderStatus.FAILED, 0L), counts.getOrDefault(ReminderStatus.SKIPPED, 0L),
                    counts.getOrDefault(ReminderStatus.CANCELLED, 0L), paused, escalated);
        });
    }

    private static ReminderDtos.CalendarItem calendarItem(PaymentReminder r, PaymentReminderPolicy policy,
                                                          Receivable receivable, PaymentReminderEscalation escalation,
                                                          CollectionsDtos.PromiseRow commitment) {
        // Same states the reschedule / cancel / send-existing endpoints accept.
        boolean actionable = r.getStatus() == ReminderStatus.PENDING || r.getStatus() == ReminderStatus.FAILED;
        // Held back by an active commitment, unless Finance already recorded an override on this reminder.
        boolean paused = actionable && Boolean.TRUE.equals(policy.getPauseWhileCommitmentActive())
                && commitmentActive(commitment) && r.getOverrideReason() == null;
        return new ReminderDtos.CalendarItem(r.getPaymentReminderId(), r.getInvoiceId(), r.getInvoiceNumber(),
                r.getClientId(), r.getClientName(), r.getRecipientEmail(),
                receivable != null ? receivable.getOutstandingBalance() : null, r.getOutstandingAtSend(),
                receivable != null && receivable.getCurrencyCode() != null ? receivable.getCurrencyCode()
                        : r.getCurrencyCode(),
                r.getScheduledDate(), r.getDueDate(), r.getSentAt(), r.getLastAttemptAt(), r.getStatus(),
                DELIVERY_STATUS, r.getStage(), r.getTriggerType(), r.getOffsetDays(),
                r.getAttempts() != null ? r.getAttempts() : 0, policy.getMaxSendAttempts(), r.getFailureReason(),
                r.getSkipReason(), r.getCancelledAt(), r.getCancelReason(),
                escalation != null ? escalation.getPaymentReminderEscalationId() : null,
                escalation != null ? escalation.getStatus() : null,
                commitment != null ? commitment.status() : null,
                commitment != null ? commitment.nextPromisedDate() : null,
                paused, paused ? IneligibleReason.COMMITMENT_ACTIVE : null, actionable, actionable, actionable,
                paused);
    }

    private static boolean commitmentActive(CollectionsDtos.PromiseRow commitment) {
        return commitment != null && COMMITMENT_ACTIVE.contains(commitment.status());
    }

    private static void checkCalendarRange(LocalDate startDate, LocalDate endDate) {
        if (startDate == null || endDate == null) {
            throw new GlobalExceptionHandler.ValidationException("startDate and endDate are required (yyyy-MM-dd).");
        }
        if (startDate.isAfter(endDate)) {
            throw new GlobalExceptionHandler.ValidationException("startDate must be on or before endDate.");
        }
        if (ChronoUnit.DAYS.between(startDate, endDate) >= MAX_CALENDAR_DAYS) {
            throw new GlobalExceptionHandler.ValidationException("The calendar range cannot exceed "
                    + MAX_CALENDAR_DAYS + " days.");
        }
    }

    private void checkCalendarFilters(UUID customerId, UUID invoiceId) {
        if (customerId != null && clientRepository.findById(customerId).isEmpty()) {
            throw new GlobalExceptionHandler.ResourceNotFoundException("Customer not found.");
        }
        if (invoiceId != null && !invoiceRepository.existsById(invoiceId)) {
            throw new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found.");
        }
    }

    /** {@code field[,asc|desc]}, default {@code scheduledDate,asc}; ties broken by creation, then id (stable pages). */
    static Sort calendarSort(String sort) {
        String field = "scheduledDate";
        Sort.Direction direction = Sort.Direction.ASC;
        if (sort != null && !sort.isBlank()) {
            String[] parts = sort.split(",");
            if (parts.length > 2) {
                throw new GlobalExceptionHandler.ValidationException("sort must be 'field' or 'field,asc|desc'.");
            }
            field = CALENDAR_SORT.get(parts[0].trim().toUpperCase(Locale.ROOT));
            if (field == null) {
                throw new GlobalExceptionHandler.ValidationException("Invalid sort field '" + parts[0].trim()
                        + "'. Allowed: scheduledDate (or scheduledAt), dueDate, invoiceNumber, customerName, status, "
                        + "createdAt, sentAt.");
            }
            if (parts.length == 2) {
                String dir = parts[1].trim().toUpperCase(Locale.ROOT);
                if (!dir.equals("ASC") && !dir.equals("DESC")) {
                    throw new GlobalExceptionHandler.ValidationException("Sort direction must be asc or desc.");
                }
                direction = Sort.Direction.valueOf(dir);
            }
        }
        Sort order = Sort.by(direction, field);
        if (!field.equals("createdAt")) {
            order = order.and(Sort.by(Sort.Direction.ASC, "createdAt"));
        }
        return order.and(Sort.by(Sort.Direction.ASC, "paymentReminderId"));
    }

    public ReminderDtos.Summary summary() {
        return tx.execute(s -> {
            Policy policy = currentPolicy();
            LocalDate today = LocalDate.now(clock);
            long outstanding = 0;
            long eligible = 0;
            long suppressed = 0;
            Map<String, Long> byStage = new TreeMap<>();
            for (Receivable r : receivableRepository.findOutstanding(null, null, null)) {
                Position p = position(r, policy);
                outstanding++;
                if (p.eligible()) {
                    eligible++;
                    if (p.stage() != null) {
                        byStage.merge(p.stage().name(), 1L, Long::sum);
                    }
                } else if (p.reason() == IneligibleReason.COMMITMENT_ACTIVE) {
                    suppressed++;
                }
            }
            long pendingDue = reminderRepository.countPendingDue(today);
            return new ReminderDtos.Summary(today, policy.automatic(), outstanding, eligible, suppressed, pendingDue,
                    reminderRepository.countByStatus(ReminderStatus.PENDING) - pendingDue,
                    reminderRepository.countSentSince(SENT_STATES, today.minusDays(30).atStartOfDay()),
                    reminderRepository.countByStatus(ReminderStatus.FAILED),
                    reminderRepository.countByStatus(ReminderStatus.CANCELLED),
                    reminderRepository.countByStatus(ReminderStatus.SKIPPED),
                    escalationRepository.countByStatus(EscalationStatus.OPEN),
                    escalationRepository.countByStatus(EscalationStatus.ACKNOWLEDGED), byStage);
        });
    }

    // ================================================================ helpers

    /**
     * The invoice's receivable - the only source of its outstanding balance. Without one, says precisely why: the
     * invoice does not exist, was never delivered (no successful delivery record / not approved), or was delivered
     * but its receivable has not been created yet (created after delivery, or by the 15-minute receivable
     * reconciliation / operations recovery). Never creates the receivable itself.
     */
    private Receivable receivableOf(UUID invoiceId) {
        Optional<Receivable> receivable = receivableRepository.findByInvoiceId(invoiceId);
        if (receivable.isPresent()) {
            return receivable.get();
        }
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        if (!isDispatched(invoice)) {
            throw new GlobalExceptionHandler.ValidationException("Invoice " + invoice.getInvoiceNumber()
                    + " has not been delivered to the customer (status " + invoice.getStatus()
                    + (hasSuccessfulDelivery(invoiceId) ? "" : ", no successful delivery record")
                    + "); reminders are only possible after it is sent through the invoice delivery workflow.");
        }
        throw new GlobalExceptionHandler.ValidationException("Invoice " + invoice.getInvoiceNumber()
                + " was delivered, but its receivable has not been created yet. It is created automatically by the "
                + "receivable reconciliation (or by operations recovery); reminders are possible once it exists.");
    }

    /** Hard reasons that make any reminder pointless (paid, not sent, no due date, nobody to write to, limit). */
    private static void requireSchedulable(Position p) {
        if (p.reason() != null && !OVERRIDABLE.contains(p.reason())) {
            throw new GlobalExceptionHandler.ValidationException(describe(p));
        }
    }

    private void refuseRecentManual(UUID invoiceId) {
        LocalDateTime since = LocalDateTime.now(clock).minus(MANUAL_DUPLICATE_WINDOW);
        boolean recent = reminderRepository.findByInvoiceIdAndStatusIn(invoiceId,
                        EnumSet.of(ReminderStatus.SENDING, ReminderStatus.SENT, ReminderStatus.SIMULATED)).stream()
                .anyMatch(r -> r.getTriggerType() == ReminderTrigger.MANUAL && r.getCreatedAt() != null
                        && r.getCreatedAt().isAfter(since));
        if (recent) {
            throw new GlobalExceptionHandler.DuplicateResourceException("A reminder for this invoice was sent less "
                    + "than " + MANUAL_DUPLICATE_WINDOW.toMinutes() + " minutes ago.");
        }
    }

    private PaymentReminder newReminder(Position p, ReminderTrigger trigger, PaymentReminderRule rule,
                                        LocalDate scheduledDate, String subject, String body, String override,
                                        String key, Actor actor) {
        Receivable r = p.receivable();
        return PaymentReminder.builder().invoiceId(p.invoice().getInvoiceId()).receivableId(r.getReceivableId())
                .invoiceNumber(r.getInvoiceNumber()).clientId(r.getClientId()).clientName(r.getClientName())
                .paymentReminderRuleId(rule != null ? rule.getPaymentReminderRuleId() : null)
                .offsetDays(rule != null ? rule.getOffsetDays() : null).triggerType(trigger)
                .stage(stageOn(r.getDueDate(), scheduledDate)).status(ReminderStatus.PENDING)
                .scheduledDate(scheduledDate).dueDate(r.getDueDate()).customSubject(blank(subject))
                .customBody(body == null || body.isBlank() ? null : body.strip()).overrideReason(override)
                .idempotencyKey(key).attempts(0).createdBy(actor.label()).createdByUserId(actor.userId()).build();
    }

    private PaymentReminder saveUnique(PaymentReminder reminder) {
        try {
            return reminderRepository.saveAndFlush(reminder);
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException("This reminder request was already recorded.");
        }
    }

    private static PaymentReminder sameInvoice(PaymentReminder existing, UUID invoiceId) {
        if (!existing.getInvoiceId().equals(invoiceId)) {
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "This idempotency key was already used for another invoice.");
        }
        return existing;
    }

    private PaymentReminder load(UUID id) {
        return reminderRepository.findById(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Reminder not found."));
    }

    private static ReminderStage stageOn(LocalDate due, LocalDate day) {
        return due == null || due.isAfter(day) ? ReminderStage.BEFORE_DUE
                : due.isEqual(day) ? ReminderStage.DUE_TODAY : ReminderStage.OVERDUE;
    }

    private static String subjectTemplate(Policy policy, ReminderStage stage) {
        PaymentReminderPolicy p = policy.entity();
        return switch (stage) {
            case BEFORE_DUE -> p.getUpcomingSubject();
            case DUE_TODAY -> p.getDueSubject();
            case OVERDUE -> p.getOverdueSubject();
        };
    }

    private static String bodyTemplate(Policy policy, ReminderStage stage) {
        PaymentReminderPolicy p = policy.entity();
        return switch (stage) {
            case BEFORE_DUE -> p.getUpcomingBody();
            case DUE_TODAY -> p.getDueBody();
            case OVERDUE -> p.getOverdueBody();
        };
    }

    /**
     * Template values from persisted records only; the outstanding balance is Payment Tracking's. outstandingAmount is
     * what the reminder asks for: the balance less customer TDS claims under Finance review (equal to the balance when
     * there are none); tdsClaimUnderReview shows the excluded claim.
     */
    private static Map<String, String> values(Position p) {
        Receivable r = p.receivable();
        BigDecimal balance = r.getOutstandingBalance();
        BigDecimal outstanding = p.remindable();
        Map<String, String> v = new LinkedHashMap<>();
        v.put("customerName", r.getClientName() != null ? r.getClientName() : "Customer");
        v.put("invoiceNumber", r.getInvoiceNumber());
        v.put("invoiceDate", String.valueOf(r.getInvoiceDate()));
        v.put("dueDate", String.valueOf(r.getDueDate()));
        v.put("currency", r.getCurrencyCode());
        v.put("invoiceAmount", money(r.getInvoiceAmount()));
        v.put("paidAmount", money(r.getInvoiceAmount().subtract(balance)));
        v.put("outstandingAmount", money(outstanding));
        v.put("tdsClaimUnderReview", money(p.tdsClaimUnderReview()));
        v.put("daysOverdue", String.valueOf(p.daysOverdue()));
        v.put("daysUntilDue", String.valueOf(Math.max(0, ChronoUnit.DAYS.between(p.today(), r.getDueDate()))));
        return v;
    }

    private static String describe(Position p) {
        return switch (p.reason()) {
            case INVOICE_NOT_SENT -> "Invoice " + p.invoice().getInvoiceNumber() + " has not been delivered to the "
                    + "customer (status " + p.invoice().getStatus() + " without a successful delivery record).";
            case NO_DUE_DATE -> "The invoice has no due date.";
            case FULLY_PAID -> "The invoice is fully paid; no reminder is sent.";
            case NO_RECIPIENT -> "Neither the invoice nor the customer has a valid email address.";
            case MAX_REMINDERS_REACHED -> "The maximum of " + p.sentCount() + " reminders for this invoice is reached.";
            case COMMITMENT_ACTIVE -> "A payment commitment is active (" + p.commitment().status()
                    + (p.commitment().nextPromisedDate() != null ? ", next date " + p.commitment().nextPromisedDate() : "")
                    + ").";
            case TOO_SOON -> "A reminder was sent on " + p.lastSent().getSentAt().toLocalDate()
                    + ", within the minimum interval.";
            case TDS_CLAIM_UNDER_REVIEW -> "The customer's TDS claim of " + money(p.tdsClaimUnderReview())
                    + " (with supporting evidence) covers the outstanding balance "
                    + money(p.receivable().getOutstandingBalance()) + " and awaits Finance acceptance; no payment "
                    + "reminder is sent for it until Finance accepts or rejects it.";
        };
    }

    private static String offsetText(int offset) {
        return offset < 0 ? -offset + " days before the due date" : offset == 0 ? "on the due date"
                : offset + " days overdue";
    }

    private void validateCustom(String subject, String body) {
        if (blank(subject) != null || (body != null && !body.isBlank())) {
            if (blank(subject) == null || body == null || body.isBlank()) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Give both a subject and a message, or neither (the policy template is then used).");
            }
            ReminderTemplates.validate(subject.trim(), body, "The reminder");
        }
    }

    private void event(PaymentReminder r, ReminderEventType type, String note, Actor actor) {
        event(r.getInvoiceId(), r.getPaymentReminderId(), null, type, note, actor);
    }

    private void event(PaymentReminderEscalation e, ReminderEventType type, String note, Actor actor) {
        event(e.getInvoiceId(), null, e.getPaymentReminderEscalationId(), type, note, actor);
    }

    private void event(UUID invoiceId, UUID reminderId, UUID escalationId, ReminderEventType type, String note,
                       Actor actor) {
        eventRepository.save(PaymentReminderEvent.builder().invoiceId(invoiceId).paymentReminderId(reminderId)
                .paymentReminderEscalationId(escalationId).eventType(type)
                .note(note != null && note.length() > 4000 ? note.substring(0, 4000) : note)
                .actorUserId(actor.userId()).actorName(actor.label()).occurredAt(LocalDateTime.now(clock)).build());
    }

    static ReminderDtos.ReminderView view(PaymentReminder r) {
        return new ReminderDtos.ReminderView(r.getPaymentReminderId(), r.getInvoiceId(), r.getInvoiceNumber(),
                r.getClientId(), r.getClientName(), r.getTriggerType(), r.getStage(), r.getOffsetDays(), r.getStatus(),
                r.getScheduledDate(), r.getDueDate(), r.getRecipientEmail(), r.getSubject(), r.getBody(),
                r.getCurrencyCode(), r.getOutstandingAtSend(), r.getMessageId(),
                r.getAttempts() != null ? r.getAttempts() : 0, r.getLastAttemptAt(), r.getSentAt(), DELIVERY_STATUS,
                r.getFailureReason(), r.getSkipReason(), r.getOverrideReason(), r.getCancelledAt(), r.getCancelledBy(),
                r.getCancelReason(), r.getCreatedBy(), r.getCreatedAt());
    }

    static ReminderDtos.EscalationView escalationView(PaymentReminderEscalation e) {
        return new ReminderDtos.EscalationView(e.getPaymentReminderEscalationId(), e.getInvoiceId(),
                e.getInvoiceNumber(), e.getClientId(), e.getClientName(), e.getStatus(),
                Boolean.TRUE.equals(e.getAutomatic()), e.getReason(), e.getDaysOverdue(), e.getOutstandingAmount(),
                e.getCurrencyCode(), e.getRemindersSent(), e.getAssignedToUserId(), e.getAssignedToName(),
                e.getEscalatedAt(), e.getEscalatedBy(), e.getAcknowledgedAt(), e.getAcknowledgedBy(),
                e.getResolvedAt(), e.getResolvedBy(), e.getResolutionNote());
    }

    private static String money(BigDecimal value) {
        // Amounts are stored with 2 decimals; anything finer is shown as stored, never rounded.
        return value == null ? "0.00" : value.scale() <= 2 ? value.setScale(2, RoundingMode.UNNECESSARY).toPlainString()
                : value.toPlainString();
    }

    private static void checkPage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new GlobalExceptionHandler.ValidationException("page must be >= 0 and size between 1 and "
                    + MAX_PAGE_SIZE + ".");
        }
    }

    private static <T> PagedResponse<T> page(List<T> items, int page, int size) {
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
            return Enum.valueOf(type, value.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new GlobalExceptionHandler.ValidationException("Invalid " + name + " '" + value + "'. Allowed: "
                    + java.util.Arrays.toString(type.getEnumConstants()) + ".");
        }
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
