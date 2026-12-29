package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.dto.collections.ReminderDtos;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.collections.PaymentReminder;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceDelivery;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceDeliveryStatus;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDeliveryRepository;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.collections.CommunicationChannel;
import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.EscalationStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.IneligibleReason;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderStage;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderStatus;
import com.AccountReceivableManagement.entity_enums.collections.ReminderEnums.ReminderTrigger;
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
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.payment.PaymentAllocationRepository;
import com.AccountReceivableManagement.repo.payment.PaymentDocumentRepository;
import com.AccountReceivableManagement.repo.payment.PaymentEventRepository;
import com.AccountReceivableManagement.repo.payment.PaymentRepository;
import com.AccountReceivableManagement.repo.payment.PaymentReversalRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.CurrencyMasterRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.email.EmailDeliveryException;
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
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Payment Reminder Management against a real (H2, MySQL mode) database with real invoices/receivables, payments
 * posted through Payment Tracking and commitments created through Promise-to-Pay; SMTP is mocked. "Later" days are
 * simulated with services whose clock is shifted by whole days.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:payment_reminders;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PaymentReminderWorkflowTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final String CUSTOMER_EMAIL = "ap@acme.example";
    private static final String INVOICE_EMAIL = "billing@acme.example";
    private static final LocalDate TODAY = LocalDate.now();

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
    private FinancialActionAuthorizer authorizer;
    private EmailService smtp;
    private PaymentService payments;
    private PaymentReminderService reminders;
    private final Actor fe = new Actor(1L, "fe@example.com");

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv -> Optional.of(Client.builder().clientId(inv.getArgument(0))
                .clientName("Acme").email(CUSTOMER_EMAIL).build()));
        authorizer = mock(FinancialActionAuthorizer.class);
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
        reminders = reminders(0);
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

    /** The system clock moved by whole days (time of day stays real). */
    private static Clock shifted(long days) {
        return Clock.offset(Clock.systemDefaultZone(), Duration.ofDays(days));
    }

    private PaymentPromiseService promises(long days) {
        return new PaymentPromiseService(promiseRepository, installmentRepository, promiseEventRepository,
                receivableRepository, invoiceRepository, clients, allocationRepository, incomingEmailRepository,
                authorizer, shifted(days));
    }

    private PaymentReminderService reminders(long days) {
        return new PaymentReminderService(policyRepository, ruleRepository, reminderRepository, escalationRepository,
                reminderEventRepository, receivableRepository, invoiceRepository, deliveryRepository, clients,
                promises(days), smtp, authorizer, transactionManager, shifted(days));
    }

    /** A SENT invoice with its SENT delivery record and receivable (the normal delivered invoice). */
    private UUID sentInvoice(String number, String amount, LocalDate dueDate) {
        return invoice(number, amount, dueDate, InvoiceStatus.SENT, InvoiceDeliveryStatus.SENT, true);
    }

    /**
     * An invoice in {@code status}, with a delivery record in {@code delivery} (none when null) and, when
     * {@code receivable}, its receivable - written directly, as the delivery workflow / older releases left them.
     */
    private UUID invoice(String number, String amount, LocalDate dueDate, InvoiceStatus status,
                         InvoiceDeliveryStatus delivery, boolean receivable) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber(number).clientId(CUSTOMER)
                    .clientName("Acme").email(INVOICE_EMAIL).projectId(1L).billingPeriodStart(dueDate.minusDays(60))
                    .billingPeriodEnd(dueDate.minusDays(31)).currencyCode("USD").subtotal(new BigDecimal(amount))
                    .totalTaxAmount(BigDecimal.ZERO).grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(dueDate.minusDays(30)).dueDate(dueDate).generatedAt(LocalDateTime.now())
                    .status(status).build());
            if (delivery != null) {
                deliveryRepository.save(InvoiceDelivery.builder().invoiceId(invoice.getInvoiceId())
                        .recipientEmail(INVOICE_EMAIL).status(delivery)
                        .sentAt(delivery == InvoiceDeliveryStatus.SENT ? LocalDateTime.now() : null).build());
            }
            if (receivable) {
                receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number).clientId(CUSTOMER)
                        .clientName("Acme").projectId(1L).currencyCode("USD").invoiceDate(invoice.getInvoiceDate())
                        .dueDate(dueDate).invoiceAmount(new BigDecimal(amount))
                        .outstandingBalance(new BigDecimal(amount)).status(ReceivableStatus.OUTSTANDING).build());
            }
            return invoice.getInvoiceId();
        });
    }

    /** Records, posts and allocates a payment through Payment Tracking. */
    private void pay(UUID invoice, String amount) {
        UUID id = inTx(() -> payments.create(new PaymentDtos.PaymentRequest(CUSTOMER, new BigDecimal(amount), "USD",
                TODAY, null, PaymentMethod.BANK_TRANSFER, null, "UTR-" + UUID.randomUUID(), null, null, null, null)))
                .payment().paymentId();
        inTx(() -> payments.post(id, new PaymentDtos.PostRequest(
                List.of(new PaymentDtos.AllocationLine(invoice, new BigDecimal(amount))), null)));
    }

    private static ReminderDtos.Template template(String subject, String body) {
        return new ReminderDtos.Template(subject, body);
    }

    /** Saves a policy: automatic on, points -7/0/3/7/15, the given frequency limits and escalation. */
    private void policy(int minInterval, int maxReminders, int maxAttempts, boolean escalation, int escalationDays) {
        ReminderDtos.PolicyView current = reminders.policy();
        reminders.updatePolicy(new ReminderDtos.PolicyRequest(true, List.of(-7, 0, 3, 7, 15), minInterval, maxReminders,
                maxAttempts, true, escalation, escalationDays, 9L, "Finance Manager", current.upcoming(),
                current.dueToday(), current.overdue()));
    }

    private List<PaymentReminder> remindersOf(UUID invoice) {
        return reminderRepository.findByInvoiceIdOrderByCreatedAtDesc(invoice);
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(s -> work.get());
    }

    // ================================================================ policy

    @Test
    void policy_defaultsUntilSaved_automaticOff_andTemplatesAreValidated() {
        ReminderDtos.PolicyView defaults = reminders.policy();
        assertThat(defaults.saved()).isFalse();
        assertThat(defaults.automaticEnabled()).isFalse();
        assertThat(defaults.reminderOffsetsDays()).containsExactly(-7, 0, 3, 7, 15);
        assertThat(defaults.placeholders()).contains("outstandingAmount", "daysOverdue");

        // Nothing is scheduled automatically before a manager switches it on.
        sentInvoice("INV-R-0", "100.00", TODAY.minusDays(5));
        assertThat(reminders.runOnce().scheduled()).isZero();
        verify(smtp, never()).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());

        assertThatThrownBy(() -> reminders.updatePolicy(new ReminderDtos.PolicyRequest(true, List.of(0), 1, 3, 2, true,
                false, 30, null, null, template("Pay {{invoiceNo}}", "Body"), defaults.dueToday(), defaults.overdue())))
                .hasMessageContaining("unknown placeholder").hasMessageContaining("invoiceNo");

        policy(3, 6, 3, false, 30);
        reminders.updatePolicy(new ReminderDtos.PolicyRequest(true, List.of(0, 10), 3, 6, 3, true, false, 30, null,
                null, defaults.upcoming(), defaults.dueToday(), defaults.overdue()));
        assertThat(reminders.policy().reminderOffsetsDays()).containsExactly(0, 10);
        // Removed points are deactivated, never deleted; re-adding reactivates the same row.
        assertThat(ruleRepository.count()).isEqualTo(6);
        policy(3, 6, 3, false, 30);
        assertThat(ruleRepository.count()).isEqualTo(6);
        assertThat(reminders.policy().reminderOffsetsDays()).containsExactly(-7, 0, 3, 7, 15);
    }

    // ================================================================ dispatch eligibility (delivery record + receivable)

    @Test
    void sentReadyToSendAndApproved_withASuccessfulDelivery_areEligible_andNoInvoiceIsChangedOrResent() {
        policy(3, 6, 3, false, 30);
        LocalDate due = TODAY.minusDays(4);
        UUID sent = invoice("INV-D-SENT", "1000.00", due, InvoiceStatus.SENT, InvoiceDeliveryStatus.SENT, true);
        UUID ready = invoice("INV-D-READY", "1000.00", due, InvoiceStatus.READY_TO_SEND, InvoiceDeliveryStatus.SENT, true);
        UUID approved = invoice("INV-D-APPR", "1000.00", due, InvoiceStatus.APPROVED, InvoiceDeliveryStatus.SENT, true);
        UUID simulated = invoice("INV-D-SIM", "1000.00", due, InvoiceStatus.READY_TO_SEND,
                InvoiceDeliveryStatus.SIMULATED, true);
        UUID promised = invoice("INV-D-PTP", "1000.00", due, InvoiceStatus.READY_TO_SEND, InvoiceDeliveryStatus.SENT, true);
        inTx(() -> promises(0).create(new CollectionsDtos.PromiseRequest(CUSTOMER, promised, "USD",
                List.of(new CollectionsDtos.InstallmentRequest(TODAY.plusDays(5), new BigDecimal("1000.00"))),
                CommunicationChannel.PHONE, null, null, null, null, null, null)));
        pay(ready, "400.00"); // partially paid legacy READY_TO_SEND invoice

        List<ReminderDtos.EligibleInvoice> positions = reminders.eligibleInvoices(null, null, null, 0, 50).getContent();
        assertThat(positions).filteredOn(ReminderDtos.EligibleInvoice::eligible)
                .extracting(ReminderDtos.EligibleInvoice::invoiceNumber)
                .containsExactlyInAnyOrder("INV-D-SENT", "INV-D-READY", "INV-D-APPR", "INV-D-SIM");
        // Promise-to-Pay restriction is unchanged, whatever the dispatch status.
        assertThat(positions).filteredOn(p -> p.invoiceNumber().equals("INV-D-PTP")).singleElement()
                .satisfies(p -> assertThat(p.ineligibleReason()).isEqualTo(IneligibleReason.COMMITMENT_ACTIVE));

        ReminderDtos.RunResult run = reminders.runOnce();

        assertThat(run.sent()).isEqualTo(4);
        assertThat(remindersOf(promised)).isEmpty();
        PaymentReminder partial = remindersOf(ready).get(0);
        assertThat(partial.getStatus()).isEqualTo(ReminderStatus.SENT);
        assertThat(partial.getOutstandingAtSend()).isEqualByComparingTo("600.00");
        assertThat(partial.getBody()).contains("USD 600.00").contains("received USD 400.00");
        for (UUID id : List.of(sent, approved, simulated)) {
            assertThat(remindersOf(id)).singleElement()
                    .satisfies(r -> assertThat(r.getStatus()).isEqualTo(ReminderStatus.SENT));
        }
        // Invoices are read only: statuses kept, no delivery added, the invoice email never re-sent.
        assertThat(invoiceRepository.findById(ready).orElseThrow().getStatus()).isEqualTo(InvoiceStatus.READY_TO_SEND);
        assertThat(invoiceRepository.findById(approved).orElseThrow().getStatus()).isEqualTo(InvoiceStatus.APPROVED);
        assertThat(deliveryRepository.count()).isEqualTo(5);
        verify(smtp, never()).sendEmailWithAttachment(anyString(), anyString(), anyString(), any(), anyString(),
                anyString());
    }

    @Test
    void missingOrUnsuccessfulDelivery_isNotDispatched_evenWithAReceivable() {
        policy(3, 6, 3, true, 30);
        LocalDate due = TODAY.minusDays(40);
        invoice("INV-N-READY", "100.00", due, InvoiceStatus.READY_TO_SEND, null, true);
        invoice("INV-N-FAILED", "100.00", due, InvoiceStatus.READY_TO_SEND, InvoiceDeliveryStatus.FAILED, true);
        invoice("INV-N-UNCERTAIN", "100.00", due, InvoiceStatus.SENT, InvoiceDeliveryStatus.UNCERTAIN, true);
        UUID sentNoDelivery = invoice("INV-N-SENT", "100.00", due, InvoiceStatus.SENT, null, true);
        invoice("INV-N-REJECTED", "100.00", due, InvoiceStatus.REJECTED, InvoiceDeliveryStatus.SENT, true);

        assertThat(reminders.eligibleInvoices(null, null, null, 0, 50).getContent()).hasSize(5)
                .allSatisfy(p -> {
                    assertThat(p.eligible()).isFalse();
                    assertThat(p.ineligibleReason()).isEqualTo(IneligibleReason.INVOICE_NOT_SENT);
                });
        ReminderDtos.RunResult run = reminders.runOnce();
        assertThat(run.scheduled()).isZero();
        assertThat(run.escalated()).as("never escalated either").isZero();
        assertThatThrownBy(() -> reminders.sendNow(new ReminderDtos.SendRequest(sentNoDelivery, null, null,
                "override cannot lift it", null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("INV-N-SENT has not been delivered");
        assertThatThrownBy(() -> reminders.schedule(new ReminderDtos.ScheduleRequest(sentNoDelivery,
                TODAY.plusDays(1), null, null, null))).hasMessageContaining("has not been delivered");
        assertThat(reminderRepository.count()).isZero();
        verify(smtp, never()).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
    }

    @Test
    void missingReceivable_saysWhetherTheInvoiceWasNotDeliveredOrItsReceivableIsPending() {
        UUID deliveredNoReceivable = invoice("INV-M-PENDING", "100.00", TODAY.minusDays(3), InvoiceStatus.SENT,
                InvoiceDeliveryStatus.SENT, false);
        UUID notDelivered = invoice("INV-M-NEW", "100.00", TODAY.plusDays(10), InvoiceStatus.READY_TO_SEND,
                null, false);

        assertThatThrownBy(() -> reminders.sendNow(new ReminderDtos.SendRequest(deliveredNoReceivable, null, null,
                null, null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("INV-M-PENDING was delivered, but its receivable has not been created yet");
        assertThatThrownBy(() -> reminders.invoiceHistory(deliveredNoReceivable))
                .hasMessageContaining("receivable has not been created yet");
        assertThatThrownBy(() -> reminders.schedule(new ReminderDtos.ScheduleRequest(notDelivered, TODAY.plusDays(1),
                null, null, null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("INV-M-NEW has not been delivered to the customer (status READY_TO_SEND, "
                        + "no successful delivery record)");
        assertThatThrownBy(() -> reminders.invoiceHistory(UUID.randomUUID()))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class);

        // Invoices without a receivable never appear and never get one from reminders.
        assertThat(reminders.eligibleInvoices(null, null, null, 0, 50).getContent()).isEmpty();
        assertThat(receivableRepository.findByInvoiceId(deliveredNoReceivable)).isEmpty();
        assertThat(reminderRepository.count()).isZero();
    }

    // ================================================================ automatic scheduling and sending

    @Test
    void automatic_beforeDue_dueDate_andOverdue_eachGetTheTemplateOfTheirStage_once() {
        policy(3, 6, 3, false, 30);
        UUID upcoming = sentInvoice("INV-R-UP", "1000.00", TODAY.plusDays(7));
        UUID dueToday = sentInvoice("INV-R-DUE", "2000.00", TODAY);
        UUID overdue = sentInvoice("INV-R-OD", "3000.00", TODAY.minusDays(4));   // points 0 and 3 reached -> 3
        UUID notYet = sentInvoice("INV-R-LATER", "500.00", TODAY.plusDays(20));  // no point reached

        ReminderDtos.RunResult run = reminders.runOnce();

        assertThat(run.scheduled()).isEqualTo(3);
        assertThat(run.sent()).isEqualTo(3);
        assertThat(remindersOf(notYet)).isEmpty();
        PaymentReminder up = remindersOf(upcoming).get(0);
        assertThat(up.getStage()).isEqualTo(ReminderStage.BEFORE_DUE);
        assertThat(up.getOffsetDays()).isEqualTo(-7);
        assertThat(up.getSubject()).isEqualTo("Payment reminder: invoice INV-R-UP is due on " + TODAY.plusDays(7));
        assertThat(up.getRecipientEmail()).isEqualTo(INVOICE_EMAIL);
        assertThat(remindersOf(dueToday).get(0).getSubject()).isEqualTo("Payment due today: invoice INV-R-DUE");
        PaymentReminder od = remindersOf(overdue).get(0);
        assertThat(od.getOffsetDays()).isEqualTo(3);
        assertThat(od.getSubject()).contains("(4 days overdue)");
        assertThat(od.getBody()).contains("USD 3000.00").contains("now 4 days overdue");
        assertThat(od.getStatus()).isEqualTo(ReminderStatus.SENT);
        assertThat(od.getTriggerType()).isEqualTo(ReminderTrigger.AUTOMATIC);
        verify(smtp).sendMessage(eq(od.getMessageId()), eq(INVOICE_EMAIL), eq(List.of()), anyString(), anyString());

        // A second run the same day sends nothing again.
        ReminderDtos.RunResult again = reminders.runOnce();
        assertThat(again.scheduled()).isZero();
        assertThat(again.sent()).isZero();
        verify(smtp, times(3)).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());

        // Four days later the overdue invoice reaches the 7-day point (interval of 3 days respected): one more.
        ReminderDtos.RunResult later = reminders(4).runOnce();
        assertThat(remindersOf(overdue)).hasSize(2);
        assertThat(remindersOf(overdue).get(0).getOffsetDays()).isEqualTo(7);
        assertThat(later.sent()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void fullyPaidInvoicesAreExcluded_andPartiallyPaidUseTheLatestOutstanding_withoutChangingAnyBalance() {
        policy(3, 6, 3, false, 30);
        UUID paid = sentInvoice("INV-R-PAID", "1000.00", TODAY.minusDays(4));
        UUID partial = sentInvoice("INV-R-PART", "1000.00", TODAY.minusDays(4));
        pay(paid, "1000.00");
        pay(partial, "400.00");

        reminders.runOnce();

        assertThat(remindersOf(paid)).isEmpty();
        PaymentReminder r = remindersOf(partial).get(0);
        assertThat(r.getOutstandingAtSend()).isEqualByComparingTo("600.00");
        assertThat(r.getBody()).contains("USD 600.00").contains("received USD 400.00");
        assertThatThrownBy(() -> reminders.sendNow(new ReminderDtos.SendRequest(paid, null, null, "please", null)))
                .hasMessageContaining("fully paid");
        assertThat(reminders.eligibleInvoices(null, null, null, 0, 50).getContent())
                .extracting(ReminderDtos.EligibleInvoice::invoiceNumber).doesNotContain("INV-R-PAID");
        // Reminders never touch balances or payments.
        assertThat(receivableRepository.findByInvoiceId(partial).orElseThrow().getOutstandingBalance())
                .isEqualByComparingTo("600.00");
        assertThat(paymentRepository.count()).isEqualTo(2);

        // A reminder scheduled earlier is skipped (not sent) if the invoice is paid before its date.
        UUID later = sentInvoice("INV-R-LATE", "300.00", TODAY.plusDays(30));
        UUID scheduled = reminders.schedule(new ReminderDtos.ScheduleRequest(later, TODAY.plusDays(2), null, null, null))
                .reminderId();
        pay(later, "300.00");
        reminders(2).runOnce();
        PaymentReminder skipped = reminderRepository.findById(scheduled).orElseThrow();
        assertThat(skipped.getStatus()).isEqualTo(ReminderStatus.SKIPPED);
        assertThat(skipped.getSkipReason()).isEqualTo(IneligibleReason.FULLY_PAID);
    }

    // ================================================================ Promise-to-Pay

    @Test
    void activeCommitment_suppressesReminders_overrideIsRecorded_andAMissedCommitmentResumesThem() {
        policy(3, 6, 3, false, 30);
        UUID invoice = sentInvoice("INV-R-PTP", "1000.00", TODAY.minusDays(4));
        UUID promise = inTx(() -> promises(0).create(new CollectionsDtos.PromiseRequest(CUSTOMER, invoice, "USD",
                List.of(new CollectionsDtos.InstallmentRequest(TODAY.plusDays(5), new BigDecimal("1000.00"))),
                CommunicationChannel.PHONE, null, null, null, null, null, null))).promise().promiseId();

        ReminderDtos.RunResult run = reminders.runOnce();
        assertThat(run.scheduled()).isZero();
        ReminderDtos.EligibleInvoice position = reminders.eligibleInvoices(null, null, null, 0, 50).getContent().get(0);
        assertThat(position.ineligibleReason()).isEqualTo(IneligibleReason.COMMITMENT_ACTIVE);
        assertThat(position.commitmentStatus()).isEqualTo(PromiseStatus.PENDING);
        assertThat(reminders.summary().suppressedByCommitment()).isEqualTo(1);

        assertThatThrownBy(() -> reminders.sendNow(new ReminderDtos.SendRequest(invoice, null, null, null, null)))
                .hasMessageContaining("commitment is active").hasMessageContaining("override");
        assertThatThrownBy(() -> reminders.schedule(new ReminderDtos.ScheduleRequest(invoice, TODAY.plusDays(2), null,
                null, null))).hasMessageContaining("schedule the reminder after");
        ReminderDtos.ReminderView overridden = reminders.sendNow(new ReminderDtos.SendRequest(invoice, null, null,
                "Customer asked for the invoice copy again", null));
        assertThat(overridden.status()).isEqualTo(ReminderStatus.SENT);
        assertThat(overridden.overrideReason()).contains("invoice copy");

        // Six days later the promised date (today + 5) has been missed: BROKEN_PROMISE -> eligible again.
        PaymentReminderService later = reminders(6);
        ReminderDtos.RunResult afterMiss = later.runOnce();
        assertThat(afterMiss.scheduled()).isEqualTo(1);
        assertThat(remindersOf(invoice).get(0).getStatus()).isEqualTo(ReminderStatus.SENT);
        assertThat(remindersOf(invoice).get(0).getTriggerType()).isEqualTo(ReminderTrigger.AUTOMATIC);
        // The commitment itself is never changed by reminders.
        assertThat(inTx(() -> promises(6).detail(promise)).promise().status()).isEqualTo(PromiseStatus.BROKEN_PROMISE);
        assertThat(promiseEventRepository.findByPaymentPromiseIdOrderByOccurredAtAsc(promise))
                .noneMatch(e -> e.getActorName() != null && e.getActorName().contains("Reminder"));
    }

    // ================================================================ manual, failures, limits

    @Test
    void manualSend_smtpFailure_isRecordedAndRetriedByTheScheduler_untilTheAttemptLimit() {
        ReminderDtos.PolicyView d = reminders.policy();
        reminders.updatePolicy(new ReminderDtos.PolicyRequest(false, List.of(0), 0, 6, 2, true, false, 30, null, null,
                d.upcoming(), d.dueToday(), d.overdue())); // automatic off: only the manual reminder exists
        UUID invoice = sentInvoice("INV-R-FAIL", "1000.00", TODAY.minusDays(1));
        when(smtp.sendMessage(anyString(), anyString(), anyList(), anyString(), anyString()))
                .thenThrow(new EmailDeliveryException("Failed", new RuntimeException("421")));

        ReminderDtos.ReminderView failed = reminders.sendNow(new ReminderDtos.SendRequest(invoice,
                "Reminder {{invoiceNumber}}", "Please pay {{currency}} {{outstandingAmount}}.", null, "MAN-1"));
        assertThat(failed.status()).isEqualTo(ReminderStatus.FAILED);
        assertThat(failed.failureReason()).contains("did not accept");
        assertThat(failed.sentAt()).isNull();
        assertThat(failed.subject()).isEqualTo("Reminder INV-R-FAIL");
        assertThat(failed.body()).isEqualTo("Please pay USD 1000.00.");

        // Not retried before the retry delay; retried an hour later; then the limit (2 attempts) is reached.
        assertThat(reminders.runOnce().failed()).isZero();
        Clock inAnHour = Clock.offset(Clock.systemDefaultZone(), Duration.ofHours(1));
        PaymentReminderService hourLater = new PaymentReminderService(policyRepository, ruleRepository,
                reminderRepository, escalationRepository, reminderEventRepository, receivableRepository,
                invoiceRepository, deliveryRepository, clients, promises(0), smtp, authorizer, transactionManager,
                inAnHour);
        hourLater.runOnce();
        PaymentReminder r = reminderRepository.findById(failed.reminderId()).orElseThrow();
        assertThat(r.getAttempts()).isEqualTo(2);
        assertThat(r.getStatus()).isEqualTo(ReminderStatus.FAILED);
        reminders(1).runOnce();
        assertThat(reminderRepository.findById(failed.reminderId()).orElseThrow().getAttempts()).isEqualTo(2);

        // The same idempotency key returns the first result without sending again.
        reminders.sendNow(new ReminderDtos.SendRequest(invoice, "Reminder {{invoiceNumber}}",
                "Please pay {{currency}} {{outstandingAmount}}.", null, "MAN-1"));
        verify(smtp, times(2)).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
        assertThat(remindersOf(invoice)).hasSize(1);
    }

    @Test
    void frequency_minimumInterval_maximumReminders_andManualDuplicates() {
        policy(3, 2, 3, false, 30);
        UUID invoice = sentInvoice("INV-R-FREQ", "1000.00", TODAY.minusDays(20));

        reminders.sendNow(new ReminderDtos.SendRequest(invoice, null, null, null, null));
        assertThatThrownBy(() -> reminders.sendNow(new ReminderDtos.SendRequest(invoice, null, null, null, null)))
                .hasMessageContaining("within the minimum interval");
        assertThatThrownBy(() -> reminders.sendNow(new ReminderDtos.SendRequest(invoice, null, null, "Urgent", null)))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class)
                .hasMessageContaining("less than 2 minutes");
        assertThat(reminders.runOnce().scheduled()).as("the interval also blocks the automatic point").isZero();

        // Three days later a second reminder is allowed (automatic); the maximum of 2 is then reached.
        reminders(3).runOnce();
        assertThat(remindersOf(invoice)).hasSize(2);
        assertThatThrownBy(() -> reminders(10).sendNow(new ReminderDtos.SendRequest(invoice, null, null,
                "Override does not lift the maximum", null))).hasMessageContaining("maximum");
        assertThat(reminders(10).eligibleInvoices(null, null, null, 0, 10).getContent().get(0).ineligibleReason())
                .isEqualTo(IneligibleReason.MAX_REMINDERS_REACHED);
    }

    @Test
    void schedule_reschedule_cancel_andInvoiceHistory() {
        UUID invoice = sentInvoice("INV-R-SCH", "1000.00", TODAY.plusDays(10));

        assertThatThrownBy(() -> reminders.schedule(new ReminderDtos.ScheduleRequest(invoice, TODAY.minusDays(1),
                null, null, null))).hasMessageContaining("past");
        ReminderDtos.ReminderView first = reminders.schedule(new ReminderDtos.ScheduleRequest(invoice, TODAY.plusDays(3),
                null, null, "S-1"));
        assertThat(reminders.schedule(new ReminderDtos.ScheduleRequest(invoice, TODAY.plusDays(3), null, null, "S-1"))
                .reminderId()).isEqualTo(first.reminderId());
        assertThat(first.status()).isEqualTo(ReminderStatus.PENDING);
        assertThat(reminders.runOnce().sent()).as("not due yet").isZero();

        reminders.reschedule(first.reminderId(), new ReminderDtos.RescheduleRequest(TODAY.plusDays(5), "Customer travelling"));
        ReminderDtos.ReminderView second = reminders.schedule(new ReminderDtos.ScheduleRequest(invoice, TODAY.plusDays(4),
                null, null, null));
        reminders.cancel(second.reminderId(), "Not needed");
        assertThatThrownBy(() -> reminders.cancel(second.reminderId(), "again")).hasMessageContaining("CANCELLED");

        // Manual scheduling works with automatic sending off (policy never saved): the job sends it on its date.
        reminders(5).runOnce();
        ReminderDtos.InvoiceHistory history = reminders(5).invoiceHistory(invoice);
        assertThat(history.reminders()).extracting(ReminderDtos.ReminderView::status)
                .containsExactlyInAnyOrder(ReminderStatus.SENT, ReminderStatus.CANCELLED);
        assertThat(history.current().remindersSent()).isEqualTo(1);
        assertThat(history.current().lastReminderAt()).isNotNull();
        assertThat(history.history()).extracting(ReminderDtos.EventView::eventType)
                .contains("SCHEDULED", "RESCHEDULED", "CANCELLED", "SEND_REQUESTED", "SENT");
        verify(smtp, times(1)).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
    }

    @Test
    void sendingRequiresTheCustomerCommunicationPermission() {
        UUID invoice = sentInvoice("INV-R-SEC", "100.00", TODAY.minusDays(1));
        when(authorizer.requirePermission(FinancialAction.CUSTOMER_COMMUNICATION))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("no"));
        assertThatThrownBy(() -> reminders.sendNow(new ReminderDtos.SendRequest(invoice, null, null, null, null)))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(reminderRepository.count()).isZero();
    }

    // ================================================================ escalation

    @Test
    void escalation_longOverdueInvoiceIsEscalatedOnce_managedByTheManager_andResolvedWhenPaid() {
        policy(3, 6, 3, true, 30);
        UUID longOverdue = sentInvoice("INV-R-ESC", "5000.00", TODAY.minusDays(40));
        UUID recent = sentInvoice("INV-R-NEW", "100.00", TODAY.minusDays(5));

        ReminderDtos.RunResult run = reminders.runOnce();
        assertThat(run.escalated()).isEqualTo(1);
        assertThat(reminders.runOnce().escalated()).as("never escalated twice").isZero();
        ReminderDtos.EscalationView e = reminders.escalations(null, null, null, 0, 10).getContent().get(0);
        assertThat(e.invoiceId()).isEqualTo(longOverdue);
        assertThat(e.status()).isEqualTo(EscalationStatus.OPEN);
        assertThat(e.automatic()).isTrue();
        assertThat(e.daysOverdue()).isEqualTo(40);
        assertThat(e.assignedToName()).isEqualTo("Finance Manager");
        assertThat(escalationRepository.findByActiveKey(recent)).isEmpty();

        reminders.acknowledgeEscalation(e.escalationId());
        reminders.assignEscalation(e.escalationId(), new ReminderDtos.AssignRequest(12L, "Senior FM", "Handover"));
        assertThatThrownBy(() -> reminders.escalateManually(new ReminderDtos.EscalateRequest(longOverdue, "again",
                null, null))).isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class);

        // Paid in full -> resolved automatically on the next run.
        pay(longOverdue, "5000.00");
        assertThat(reminders.runOnce().escalationsResolved()).isEqualTo(1);
        PaymentReminderEscalationRepository repo = escalationRepository;
        assertThat(repo.findById(e.escalationId()).orElseThrow().getStatus()).isEqualTo(EscalationStatus.RESOLVED);
        assertThat(repo.findById(e.escalationId()).orElseThrow().getAssignedToName()).isEqualTo("Senior FM");

        // Manual escalation of a recent invoice, resolved by the manager.
        ReminderDtos.EscalationView manual = reminders.escalateManually(new ReminderDtos.EscalateRequest(recent,
                "Customer disputes the PO", null, null));
        assertThat(manual.automatic()).isFalse();
        ReminderDtos.EscalationView resolved = reminders.resolveEscalation(manual.escalationId(), "Spoke to the CFO");
        assertThat(resolved.status()).isEqualTo(EscalationStatus.RESOLVED);
        assertThat(reminders.summary().escalationsOpen()).isZero();
    }

    // ================================================================ concurrency

    @Test
    void concurrentSchedulerRuns_scheduleAndSendEachReminderExactlyOnce() throws Exception {
        policy(3, 6, 3, false, 30);
        List<UUID> invoices = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            invoices.add(sentInvoice("INV-R-C" + i, "100.00", TODAY.minusDays(4)));
        }
        PaymentReminderService a = reminders(0);
        PaymentReminderService b = reminders(0);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<ReminderDtos.RunResult>> runs = new ArrayList<>();
            for (PaymentReminderService service : List.of(a, b)) {
                runs.add(pool.submit((Callable<ReminderDtos.RunResult>) () -> {
                    start.await();
                    return service.runOnce();
                }));
            }
            start.countDown();
            int sent = 0;
            for (Future<ReminderDtos.RunResult> run : runs) {
                sent += run.get(60, TimeUnit.SECONDS).sent();
            }
            assertThat(sent).isEqualTo(6);
        } finally {
            pool.shutdownNow();
        }
        for (UUID invoice : invoices) {
            assertThat(remindersOf(invoice)).hasSize(1);
            assertThat(remindersOf(invoice).get(0).getStatus()).isEqualTo(ReminderStatus.SENT);
        }
        verify(smtp, times(6)).sendMessage(anyString(), anyString(), anyList(), anyString(), anyString());
    }
}
