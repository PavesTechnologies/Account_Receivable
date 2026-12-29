package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.dto.collections.ReminderDtos;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.collections.PaymentReminder;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceDelivery;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.collections.CommunicationChannel;
import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.EscalationStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.IneligibleReason;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderStage;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderTrigger;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceDeliveryStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseEventRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseInstallmentRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderEscalationRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderEventRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderPolicyRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderRuleRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailRepository;
import com.AccountReceivableManagement.repo.incoming_email.PaymentConfirmationRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDeliveryRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.payment.PaymentAllocationRepository;
import com.AccountReceivableManagement.repo.payment.PaymentDocumentRepository;
import com.AccountReceivableManagement.repo.payment.PaymentEventRepository;
import com.AccountReceivableManagement.repo.payment.PaymentRepository;
import com.AccountReceivableManagement.repo.payment.PaymentReversalRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.CurrencyMasterRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailViews;
import com.AccountReceivableManagement.service_Imple.payment.PaymentService;
import com.AccountReceivableManagement.service_interface.email.EmailService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Payment Reminder calendar (read only) against a real H2 (MySQL mode) database: date-range semantics, filters,
 * sorting, paging, statuses, Promise-to-Pay pause state, escalation details, and that reading changes nothing.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:payment_reminder_calendar;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PaymentReminderCalendarTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID OTHER_CUSTOMER = UUID.randomUUID();
    private static final UUID UNKNOWN_CUSTOMER = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.now();
    // Fixed month boundary for date-range semantics (rows written directly, so any date is allowed).
    private static final LocalDate JAN_31 = LocalDate.of(2027, 1, 31);
    private static final LocalDate FEB_1 = LocalDate.of(2027, 2, 1);

    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private InvoiceDeliveryRepository deliveryRepository;
    @Autowired private ReceivableRepository receivableRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentAllocationRepository allocationRepository;
    @Autowired private PaymentReversalRepository reversalRepository;
    @Autowired private PaymentEventRepository paymentEventRepository;
    @Autowired private PaymentDocumentRepository documentRepository;
    @Autowired private PaymentConfirmationRepository confirmationRepository;
    @Autowired private IncomingEmailAttachmentRepository attachmentRepository;
    @Autowired private IncomingEmailRepository incomingEmailRepository;
    @Autowired private PaymentPromiseRepository promiseRepository;
    @Autowired private PaymentPromiseInstallmentRepository installmentRepository;
    @Autowired private PaymentPromiseEventRepository promiseEventRepository;
    @Autowired private PaymentReminderPolicyRepository policyRepository;
    @Autowired private PaymentReminderRuleRepository ruleRepository;
    @Autowired private PaymentReminderRepository reminderRepository;
    @Autowired private PaymentReminderEscalationRepository escalationRepository;
    @Autowired private PaymentReminderEventRepository reminderEventRepository;

    private TransactionTemplate tx;
    private ClientRepository clients;
    private EmailService smtp;
    private PaymentService payments;
    private PaymentPromiseService promises;
    private PaymentReminderService reminders;
    private final Actor fe = new Actor(1L, "fe@example.com");

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv -> UNKNOWN_CUSTOMER.equals(inv.getArgument(0)) ? Optional.empty()
                : Optional.of(Client.builder().clientId(inv.getArgument(0)).clientName("Acme")
                .email("ap@acme.example").build()));
        FinancialActionAuthorizer authorizer = mock(FinancialActionAuthorizer.class);
        when(authorizer.currentActor()).thenReturn(fe);
        when(authorizer.requirePermission(any())).thenReturn(fe);
        smtp = mock(EmailService.class);
        when(smtp.newMessageId()).thenAnswer(inv -> "<" + UUID.randomUUID() + ".reminder@ar.example>");
        when(smtp.sendMessage(anyString(), anyString(), anyList(), anyString(), anyString()))
                .thenAnswer(inv -> inv.getArgument(0));
        CurrencyMasterRepository currencies = mock(CurrencyMasterRepository.class);
        when(currencies.findByCurrencyCodeIgnoreCase(anyString()))
                .thenAnswer(inv -> Optional.of(CurrencyMaster.builder().currencyCode(inv.getArgument(0)).build()));
        payments = new PaymentService(paymentRepository, allocationRepository, reversalRepository, paymentEventRepository,
                documentRepository, receivableRepository, confirmationRepository, invoiceRepository, clients, currencies,
                authorizer, new PaymentProperties(), new ImapProperties(),
                new IncomingEmailViews(invoiceRepository, attachmentRepository));
        promises = new PaymentPromiseService(promiseRepository, installmentRepository, promiseEventRepository,
                receivableRepository, invoiceRepository, clients, allocationRepository, incomingEmailRepository,
                authorizer, Clock.systemDefaultZone());
        reminders = new PaymentReminderService(policyRepository, ruleRepository, reminderRepository,
                escalationRepository, reminderEventRepository, receivableRepository, invoiceRepository,
                deliveryRepository, clients, promises, smtp, authorizer, transactionManager, Clock.systemDefaultZone());
    }

    @AfterEach
    void tearDown() {
        tx.executeWithoutResult(s -> {
            reminderEventRepository.deleteAll();
            escalationRepository.deleteAll();
            reminderRepository.deleteAll();
            ruleRepository.deleteAll();
            policyRepository.deleteAll();
            promiseEventRepository.deleteAll();
            installmentRepository.deleteAll();
            promiseRepository.deleteAll();
            paymentEventRepository.deleteAll();
            allocationRepository.deleteAll();
            reversalRepository.deleteAll();
            paymentRepository.deleteAll();
            receivableRepository.deleteAll();
            deliveryRepository.deleteAll();
            invoiceRepository.deleteAll();
        });
    }

    // ================================================================ fixtures

    /** A delivered (SENT + SENT delivery record) invoice with its receivable. */
    private UUID invoice(String number, String amount, LocalDate dueDate, UUID customer) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber(number).clientId(customer)
                    .clientName("Acme").email("billing@acme.example").projectId(1L)
                    .billingPeriodStart(dueDate.minusDays(60)).billingPeriodEnd(dueDate.minusDays(31))
                    .currencyCode("USD").subtotal(new BigDecimal(amount)).totalTaxAmount(BigDecimal.ZERO)
                    .grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(dueDate.minusDays(30)).dueDate(dueDate).generatedAt(LocalDateTime.now())
                    .status(InvoiceStatus.SENT).build());
            deliveryRepository.save(InvoiceDelivery.builder().invoiceId(invoice.getInvoiceId())
                    .recipientEmail("billing@acme.example").status(InvoiceDeliveryStatus.SENT)
                    .sentAt(LocalDateTime.now()).build());
            receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number).clientId(customer)
                    .clientName("Acme").projectId(1L).currencyCode("USD").invoiceDate(invoice.getInvoiceDate())
                    .dueDate(dueDate).invoiceAmount(new BigDecimal(amount))
                    .outstandingBalance(new BigDecimal(amount)).status(ReceivableStatus.OUTSTANDING).build());
            return invoice.getInvoiceId();
        });
    }

    private UUID invoice(String number, LocalDate dueDate) {
        return invoice(number, "1000.00", dueDate, CUSTOMER);
    }

    /** A persisted reminder row in any state/date, as the scheduler or earlier actions would have left it. */
    private UUID reminder(UUID invoiceId, LocalDate scheduledDate, ReminderStatus status) {
        return tx.execute(s -> {
            Receivable r = receivableRepository.findByInvoiceId(invoiceId).orElseThrow();
            return reminderRepository.saveAndFlush(PaymentReminder.builder().invoiceId(invoiceId)
                    .receivableId(r.getReceivableId()).invoiceNumber(r.getInvoiceNumber()).clientId(r.getClientId())
                    .clientName(r.getClientName()).triggerType(ReminderTrigger.AUTOMATIC).stage(ReminderStage.OVERDUE)
                    .status(status).scheduledDate(scheduledDate).dueDate(r.getDueDate()).attempts(0).createdBy("test")
                    .build()).getPaymentReminderId();
        });
    }

    private void pay(UUID invoice, String amount) {
        UUID id = inTx(() -> payments.create(new PaymentDtos.PaymentRequest(CUSTOMER, new BigDecimal(amount), "USD",
                TODAY, null, PaymentMethod.BANK_TRANSFER, null, "UTR-" + UUID.randomUUID(), null, null, null, null)))
                .payment().paymentId();
        inTx(() -> payments.post(id, new PaymentDtos.PostRequest(
                List.of(new PaymentDtos.AllocationLine(invoice, new BigDecimal(amount))), null)));
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(s -> work.get());
    }

    private List<ReminderDtos.CalendarItem> calendar(LocalDate from, LocalDate to) {
        return reminders.calendar(from, to, null, null, null, 0, 100, null).getContent();
    }

    private static Map<UUID, ReminderDtos.CalendarItem> byId(List<ReminderDtos.CalendarItem> items) {
        return items.stream().collect(Collectors.toMap(ReminderDtos.CalendarItem::reminderId, Function.identity()));
    }

    // ================================================================ date range

    @Test
    void range_isInclusive_handlesMonthBoundaries_singleDays_andEmptyRanges() {
        UUID inv = invoice("INV-C-1", JAN_31.minusDays(10));
        UUID jan1 = reminder(inv, LocalDate.of(2027, 1, 1), ReminderStatus.SENT);
        UUID jan31 = reminder(inv, JAN_31, ReminderStatus.PENDING);
        UUID feb1 = reminder(inv, FEB_1, ReminderStatus.PENDING);
        UUID dec31 = reminder(inv, LocalDate.of(2026, 12, 31), ReminderStatus.SKIPPED);

        assertThat(calendar(LocalDate.of(2027, 1, 1), JAN_31)).extracting(ReminderDtos.CalendarItem::reminderId)
                .containsExactly(jan1, jan31);
        assertThat(calendar(FEB_1, LocalDate.of(2027, 2, 28))).extracting(ReminderDtos.CalendarItem::reminderId)
                .containsExactly(feb1);
        assertThat(calendar(JAN_31, JAN_31)).extracting(ReminderDtos.CalendarItem::reminderId).containsExactly(jan31);
        assertThat(calendar(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)))
                .extracting(ReminderDtos.CalendarItem::reminderId).containsExactly(dec31);
        // A range with nothing scheduled is an empty page, not an error.
        PagedResponse<ReminderDtos.CalendarItem> empty = reminders.calendar(LocalDate.of(2027, 6, 1),
                LocalDate.of(2027, 6, 30), null, null, null, 0, 100, null);
        assertThat(empty.getContent()).isEmpty();
        assertThat(empty.getTotalElements()).isZero();
    }

    @Test
    void invalidRequests_areRejected() {
        assertThatThrownBy(() -> reminders.calendar(null, JAN_31, null, null, null, 0, 100, null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("required");
        assertThatThrownBy(() -> reminders.calendar(FEB_1, JAN_31, null, null, null, 0, 100, null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("on or before");
        assertThatThrownBy(() -> reminders.calendar(JAN_31, JAN_31.plusDays(366), null, null, null, 0, 100, null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("366");
        assertThat(reminders.calendar(JAN_31, JAN_31.plusDays(365), null, null, null, 0, 100, null)).isNotNull();
        assertThatThrownBy(() -> reminders.calendar(JAN_31, FEB_1, null, null, null, 0, 201, null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        assertThatThrownBy(() -> reminders.calendar(JAN_31, FEB_1, null, null, "DELIVERED", 0, 100, null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("PENDING");
        assertThatThrownBy(() -> reminders.calendar(JAN_31, FEB_1, null, null, null, 0, 100, "body,asc"))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("sort");
        assertThatThrownBy(() -> reminders.calendar(JAN_31, FEB_1, null, null, null, 0, 100, "scheduledAt,up"))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        assertThatThrownBy(() -> reminders.calendar(JAN_31, FEB_1, UNKNOWN_CUSTOMER, null, null, 0, 100, null))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class);
        assertThatThrownBy(() -> reminders.calendar(JAN_31, FEB_1, null, UUID.randomUUID(), null, 0, 100, null))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class);
        assertThatThrownBy(() -> reminders.calendarSummary(FEB_1, JAN_31, null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
    }

    // ================================================================ filters, sorting, paging

    @Test
    void filtersByCustomerInvoiceAndStatus() {
        UUID a = invoice("INV-C-A", JAN_31.minusDays(10));
        UUID b = invoice("INV-C-B", JAN_31.minusDays(10));
        UUID other = invoice("INV-C-O", "500.00", JAN_31.minusDays(10), OTHER_CUSTOMER);
        UUID ra = reminder(a, JAN_31, ReminderStatus.PENDING);
        UUID rb = reminder(b, JAN_31, ReminderStatus.FAILED);
        UUID ro = reminder(other, JAN_31, ReminderStatus.PENDING);

        assertThat(reminders.calendar(JAN_31, JAN_31, OTHER_CUSTOMER, null, null, 0, 100, null).getContent())
                .extracting(ReminderDtos.CalendarItem::reminderId).containsExactly(ro);
        assertThat(reminders.calendar(JAN_31, JAN_31, null, b, null, 0, 100, null).getContent())
                .extracting(ReminderDtos.CalendarItem::reminderId).containsExactly(rb);
        assertThat(reminders.calendar(JAN_31, JAN_31, CUSTOMER, null, "pending", 0, 100, null).getContent())
                .extracting(ReminderDtos.CalendarItem::reminderId).containsExactly(ra);
        assertThat(reminders.calendar(JAN_31, JAN_31, OTHER_CUSTOMER, b, null, 0, 100, null).getContent()).isEmpty();
    }

    @Test
    void sameDayReminders_areReturnedIndependently_sortedAndPaged() {
        UUID a = invoice("INV-C-A", JAN_31.minusDays(10));
        UUID b = invoice("INV-C-B", JAN_31.minusDays(10));
        UUID c = invoice("INV-C-C", JAN_31.minusDays(10));
        UUID late = reminder(a, FEB_1, ReminderStatus.PENDING);
        UUID ra = reminder(a, JAN_31, ReminderStatus.PENDING);
        UUID ra2 = reminder(a, JAN_31, ReminderStatus.CANCELLED); // same invoice, same day: still two entries
        UUID rb = reminder(b, JAN_31, ReminderStatus.PENDING);
        UUID rc = reminder(c, JAN_31, ReminderStatus.SENT);

        // Default: scheduled date ascending; every same-day reminder is its own entry.
        List<UUID> all = calendar(JAN_31, FEB_1).stream().map(ReminderDtos.CalendarItem::reminderId).toList();
        assertThat(all).hasSize(5).doesNotHaveDuplicates();
        assertThat(all.subList(0, 4)).containsExactlyInAnyOrder(ra, ra2, rb, rc);
        assertThat(all.get(4)).isEqualTo(late);
        assertThat(reminders.calendar(JAN_31, FEB_1, null, null, null, 0, 100, "scheduledAt,desc").getContent()
                .get(0).reminderId()).isEqualTo(late);
        assertThat(reminders.calendar(JAN_31, JAN_31, null, null, null, 0, 100, "invoiceNumber,desc").getContent())
                .extracting(ReminderDtos.CalendarItem::invoiceNumber)
                .containsExactly("INV-C-C", "INV-C-B", "INV-C-A", "INV-C-A");

        // Pages are stable (creation then id break ties) and together give the full ordered list.
        PagedResponse<ReminderDtos.CalendarItem> first = reminders.calendar(JAN_31, FEB_1, null, null, null, 0, 2, null);
        PagedResponse<ReminderDtos.CalendarItem> second = reminders.calendar(JAN_31, FEB_1, null, null, null, 1, 2, null);
        PagedResponse<ReminderDtos.CalendarItem> third = reminders.calendar(JAN_31, FEB_1, null, null, null, 2, 2, null);
        assertThat(first.getTotalElements()).isEqualTo(5);
        assertThat(first.getTotalPages()).isEqualTo(3);
        assertThat(java.util.stream.Stream.of(first, second, third).flatMap(p -> p.getContent().stream())
                .map(ReminderDtos.CalendarItem::reminderId).toList()).isEqualTo(all);
        assertThat(third.getContent()).extracting(ReminderDtos.CalendarItem::reminderId).containsExactly(late);
        assertThat(third.isLast()).isTrue();
    }

    // ================================================================ statuses and actions

    @Test
    void rescheduledCancelledAndFailedReminders_showTheirStateAndPermittedActions() {
        UUID inv = invoice("INV-C-S", TODAY.minusDays(5));
        ReminderDtos.ReminderView scheduled = reminders.schedule(new ReminderDtos.ScheduleRequest(inv,
                TODAY.plusDays(2), null, null, null));
        reminders.reschedule(scheduled.reminderId(), new ReminderDtos.RescheduleRequest(TODAY.plusDays(10),
                "Customer asked for next week"));
        UUID cancelled = reminder(inv, TODAY.plusDays(3), ReminderStatus.PENDING);
        reminders.cancel(cancelled, "Duplicate");
        UUID failed = reminder(inv, TODAY.plusDays(4), ReminderStatus.FAILED);
        tx.executeWithoutResult(s -> {
            PaymentReminder r = reminderRepository.findById(failed).orElseThrow();
            r.setAttempts(2);
            r.setFailureReason("The mail provider did not accept the email");
            reminderRepository.save(r);
        });

        // The rescheduled reminder moved to its new date.
        assertThat(calendar(TODAY.plusDays(2), TODAY.plusDays(2))).isEmpty();
        assertThat(calendar(TODAY.plusDays(10), TODAY.plusDays(10))).singleElement().satisfies(i -> {
            assertThat(i.reminderId()).isEqualTo(scheduled.reminderId());
            assertThat(i.status()).isEqualTo(ReminderStatus.PENDING);
            assertThat(i.trigger()).isEqualTo(ReminderTrigger.MANUAL);
            assertThat(i.canReschedule()).isTrue();
            assertThat(i.canCancel()).isTrue();
            assertThat(i.canSend()).isTrue();
            assertThat(i.sentAt()).isNull();
            assertThat(i.outstandingAmount()).isEqualByComparingTo("1000.00");
            assertThat(i.currency()).isEqualTo("USD");
            assertThat(i.maxAttempts()).isEqualTo(3); // built-in default policy
        });

        Map<UUID, ReminderDtos.CalendarItem> items = byId(calendar(TODAY, TODAY.plusDays(30)));
        assertThat(items.get(cancelled)).satisfies(i -> {
            assertThat(i.status()).isEqualTo(ReminderStatus.CANCELLED);
            assertThat(i.cancelReason()).isEqualTo("Duplicate");
            assertThat(i.cancelledAt()).isNotNull();
            assertThat(i.canReschedule()).isFalse();
            assertThat(i.canCancel()).isFalse();
            assertThat(i.canSend()).isFalse();
        });
        assertThat(items.get(failed)).satisfies(i -> {
            assertThat(i.status()).isEqualTo(ReminderStatus.FAILED);
            assertThat(i.attempts()).isEqualTo(2);
            assertThat(i.failureReason()).contains("did not accept");
            assertThat(i.deliveryStatus()).isEqualTo("UNKNOWN");
            assertThat(i.canSend()).isTrue();
        });
    }

    @Test
    void outstandingAmount_isTheReceivablesCurrentBalance() {
        UUID inv = invoice("INV-C-P", TODAY.minusDays(5));
        UUID r = reminder(inv, TODAY.plusDays(1), ReminderStatus.PENDING);
        pay(inv, "400.00");

        assertThat(byId(calendar(TODAY, TODAY.plusDays(1))).get(r).outstandingAmount()).isEqualByComparingTo("600.00");
    }

    // ================================================================ Promise-to-Pay and escalation

    @Test
    void activeCommitment_showsReminderAsPaused_andEscalationDetailsAreReturned() {
        UUID promised = invoice("INV-C-PTP", TODAY.minusDays(40));
        UUID escalated = invoice("INV-C-ESC", TODAY.minusDays(40));
        inTx(() -> promises.create(new CollectionsDtos.PromiseRequest(CUSTOMER, promised, "USD",
                List.of(new CollectionsDtos.InstallmentRequest(TODAY.plusDays(5), new BigDecimal("1000.00"))),
                CommunicationChannel.PHONE, null, null, null, null, null, null)));
        UUID paused = reminder(promised, TODAY.plusDays(1), ReminderStatus.PENDING);
        UUID overridden = reminder(promised, TODAY.plusDays(1), ReminderStatus.PENDING);
        tx.executeWithoutResult(s -> {
            PaymentReminder r = reminderRepository.findById(overridden).orElseThrow();
            r.setOverrideReason("Customer asked for a copy");
            reminderRepository.save(r);
        });
        UUID sentEarlier = reminder(promised, TODAY.plusDays(1), ReminderStatus.SENT);
        ReminderDtos.EscalationView escalation = reminders.escalateManually(new ReminderDtos.EscalateRequest(escalated,
                "40 days overdue", null, null));
        UUID onEscalated = reminder(escalated, TODAY.plusDays(1), ReminderStatus.PENDING);

        Map<UUID, ReminderDtos.CalendarItem> items = byId(calendar(TODAY, TODAY.plusDays(1)));

        assertThat(items.get(paused)).satisfies(i -> {
            assertThat(i.paused()).isTrue();
            assertThat(i.pauseReason()).isEqualTo(IneligibleReason.COMMITMENT_ACTIVE);
            assertThat(i.promiseToPayStatus()).isEqualTo(PromiseStatus.PENDING);
            assertThat(i.promiseNextDate()).isEqualTo(TODAY.plusDays(5));
            assertThat(i.sendRequiresOverride()).isTrue();
            assertThat(i.canSend()).isTrue();
        });
        assertThat(items.get(overridden).paused()).isFalse();
        assertThat(items.get(overridden).promiseToPayStatus()).isEqualTo(PromiseStatus.PENDING);
        assertThat(items.get(sentEarlier).paused()).isFalse(); // history is not "paused"
        assertThat(items.get(onEscalated)).satisfies(i -> {
            assertThat(i.escalationId()).isEqualTo(escalation.escalationId());
            assertThat(i.escalationStatus()).isEqualTo(EscalationStatus.OPEN);
            assertThat(i.promiseToPayStatus()).isNull();
            assertThat(i.paused()).isFalse();
        });

        ReminderDtos.CalendarSummary summary = reminders.calendarSummary(TODAY, TODAY.plusDays(1), null);
        assertThat(summary.paused()).isEqualTo(1);
        assertThat(summary.escalated()).isEqualTo(1);
        // Escalations raised outside the range are not counted.
        assertThat(reminders.calendarSummary(TODAY.plusDays(1), TODAY.plusDays(1), null).escalated()).isZero();
    }

    // ================================================================ summary

    @Test
    void summary_countsEachReminderOnceByPersistedStatus_withTheCalendarsRangeAndCustomerFilter() {
        UUID a = invoice("INV-C-A", JAN_31.minusDays(10));
        UUID other = invoice("INV-C-O", "500.00", JAN_31.minusDays(10), OTHER_CUSTOMER);
        reminder(a, LocalDate.of(2027, 1, 1), ReminderStatus.PENDING);
        reminder(a, JAN_31, ReminderStatus.PENDING);
        reminder(a, JAN_31, ReminderStatus.SENT);
        reminder(a, JAN_31, ReminderStatus.SIMULATED);
        reminder(a, JAN_31, ReminderStatus.FAILED);
        reminder(a, JAN_31, ReminderStatus.SKIPPED);
        reminder(a, JAN_31, ReminderStatus.CANCELLED);
        reminder(a, FEB_1, ReminderStatus.PENDING); // outside January
        reminder(other, JAN_31, ReminderStatus.SENT);

        ReminderDtos.CalendarSummary jan = reminders.calendarSummary(LocalDate.of(2027, 1, 1), JAN_31, null);
        assertThat(jan.total()).isEqualTo(8);
        assertThat(jan.scheduled()).isEqualTo(2);
        assertThat(jan.sent()).isEqualTo(2);
        assertThat(jan.simulated()).isEqualTo(1);
        assertThat(jan.failed()).isEqualTo(1);
        assertThat(jan.skipped()).isEqualTo(1);
        assertThat(jan.cancelled()).isEqualTo(1);
        assertThat(jan.paused()).isZero();
        assertThat(jan.total()).isEqualTo(reminders.calendar(LocalDate.of(2027, 1, 1), JAN_31, null, null, null, 0,
                100, null).getTotalElements());

        ReminderDtos.CalendarSummary own = reminders.calendarSummary(LocalDate.of(2027, 1, 1), JAN_31, CUSTOMER);
        assertThat(own.total()).isEqualTo(7);
        assertThat(own.sent()).isEqualTo(1);
        assertThat(own.customerId()).isEqualTo(CUSTOMER);
        assertThatThrownBy(() -> reminders.calendarSummary(JAN_31, FEB_1, UNKNOWN_CUSTOMER))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class);
    }

    // ================================================================ read only

    @Test
    void readingTheCalendar_createsAndChangesNothing() {
        // Policy on, invoices overdue at several reminder points: a scheduler run WOULD schedule and send reminders.
        ReminderDtos.PolicyView current = reminders.policy();
        reminders.updatePolicy(new ReminderDtos.PolicyRequest(true, List.of(-7, 0, 3, 7, 15), 3, 6, 3, true, true, 30,
                9L, "Finance Manager", current.upcoming(), current.dueToday(), current.overdue()));
        UUID inv = invoice("INV-C-RO", TODAY.minusDays(40));
        invoice("INV-C-RO2", TODAY.minusDays(3));
        UUID existing = reminder(inv, TODAY, ReminderStatus.PENDING);
        pay(inv, "100.00");
        long remindersBefore = reminderRepository.count();
        long eventsBefore = reminderEventRepository.count();
        long escalationsBefore = escalationRepository.count();
        long promisesBefore = promiseRepository.count();
        long allocationsBefore = allocationRepository.count();
        Map<UUID, BigDecimal> balancesBefore = receivableRepository.findAll().stream()
                .collect(Collectors.toMap(Receivable::getReceivableId, Receivable::getOutstandingBalance));
        Long versionBefore = reminderRepository.findById(existing).orElseThrow().getVersion();

        reminders.calendar(TODAY.minusDays(60), TODAY.plusDays(60), null, null, null, 0, 100, null);
        reminders.calendar(TODAY, TODAY, CUSTOMER, inv, "PENDING", 0, 100, "status,desc");
        reminders.calendarSummary(TODAY.minusDays(60), TODAY.plusDays(60), null);

        assertThat(reminderRepository.count()).isEqualTo(remindersBefore);
        assertThat(reminderEventRepository.count()).isEqualTo(eventsBefore);
        assertThat(escalationRepository.count()).isEqualTo(escalationsBefore);
        assertThat(promiseRepository.count()).isEqualTo(promisesBefore);
        assertThat(allocationRepository.count()).isEqualTo(allocationsBefore);
        assertThat(receivableRepository.findAll()).allSatisfy(r -> assertThat(r.getOutstandingBalance())
                .isEqualByComparingTo(balancesBefore.get(r.getReceivableId())));
        PaymentReminder after = reminderRepository.findById(existing).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(ReminderStatus.PENDING);
        assertThat(after.getVersion()).isEqualTo(versionBefore);
        verify(smtp, never()).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
    }
}
