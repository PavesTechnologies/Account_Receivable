package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.collections.CommunicationChannel;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpDue;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpStatus;
import com.AccountReceivableManagement.entity_enums.collections.PromiseState;
import com.AccountReceivableManagement.entity_enums.collections.PromiseStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpEventRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseEventRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseInstallmentRepository;
import com.AccountReceivableManagement.repo.collections.PaymentPromiseRepository;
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
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailViews;
import com.AccountReceivableManagement.service_Imple.payment.PaymentService;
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
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Promise-to-Pay and follow-ups against a real (H2, MySQL mode) database with real invoices/receivables and real
 * payments recorded through Payment Tracking (draft, pending approval, posted, unapplied, reversed). Promise dates are
 * relative to today; "later" evaluations use a service with a fixed later clock.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:collections;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CollectionsWorkflowTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.now();

    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private InvoiceRepository invoiceRepository;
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
    @Autowired private CustomerFollowUpRepository followUpRepository;
    @Autowired private CustomerFollowUpEventRepository followUpEventRepository;

    private TransactionTemplate tx;
    private ClientRepository clients;
    private FinancialActionAuthorizer authorizer;
    private PaymentProperties paymentProperties;
    private PaymentService payments;
    private PaymentPromiseService promises;
    private CustomerFollowUpService followUps;
    private final Actor fe = new Actor(1L, "fe@example.com");

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            return id.equals(CUSTOMER) || id.equals(OTHER)
                    ? Optional.of(Client.builder().clientId(id).clientName(id.equals(CUSTOMER) ? "Acme" : "Other").build())
                    : Optional.empty();
        });
        authorizer = mock(FinancialActionAuthorizer.class);
        when(authorizer.currentActor()).thenReturn(fe);
        when(authorizer.requirePermission(any())).thenReturn(fe);
        CurrencyMasterRepository currencies = mock(CurrencyMasterRepository.class);
        when(currencies.findByCurrencyCodeIgnoreCase(anyString()))
                .thenAnswer(inv -> Optional.of(CurrencyMaster.builder().currencyCode(inv.getArgument(0)).build()));
        paymentProperties = new PaymentProperties();
        payments = new PaymentService(paymentRepository, allocationRepository, reversalRepository, paymentEventRepository,
                documentRepository, receivableRepository, confirmationRepository, invoiceRepository, clients, currencies,
                authorizer, paymentProperties, new ImapProperties(),
                new IncomingEmailViews(invoiceRepository, attachmentRepository));
        promises = promiseService(Clock.systemDefaultZone());
        followUps = new CustomerFollowUpService(followUpRepository, followUpEventRepository, clients, invoiceRepository,
                promises, authorizer, Clock.systemDefaultZone());
    }

    private PaymentPromiseService promiseService(Clock clock) {
        return new PaymentPromiseService(promiseRepository, installmentRepository, promiseEventRepository,
                receivableRepository, invoiceRepository, clients, allocationRepository, incomingEmailRepository,
                authorizer, clock);
    }

    private static Clock on(LocalDate date) {
        return Clock.fixed(date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
    }

    @AfterEach
    void tearDown() {
        tx.executeWithoutResult(s -> {
            followUpEventRepository.deleteAll();
            followUpRepository.deleteAll();
            promiseEventRepository.deleteAll();
            installmentRepository.deleteAll();
            promiseRepository.deleteAll();
            paymentEventRepository.deleteAll();
            allocationRepository.deleteAll();
            reversalRepository.deleteAll();
            paymentRepository.deleteAll();
            receivableRepository.deleteAll();
            invoiceRepository.deleteAll();
        });
    }

    // ================================================================ fixtures

    private UUID sentInvoice(UUID customer, String number, String amount, String currency) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber(number).clientId(customer)
                    .clientName("Acme").projectId(1L).billingPeriodStart(TODAY.minusDays(60))
                    .billingPeriodEnd(TODAY.minusDays(31)).currencyCode(currency).subtotal(new BigDecimal(amount))
                    .totalTaxAmount(BigDecimal.ZERO).grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(TODAY.minusDays(30)).dueDate(TODAY.minusDays(1)).generatedAt(LocalDateTime.now())
                    .status(InvoiceStatus.SENT).build());
            receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number).clientId(customer)
                    .clientName("Acme").projectId(1L).currencyCode(currency).invoiceDate(invoice.getInvoiceDate())
                    .dueDate(invoice.getDueDate()).invoiceAmount(new BigDecimal(amount))
                    .outstandingBalance(new BigDecimal(amount)).status(ReceivableStatus.OUTSTANDING).build());
            return invoice.getInvoiceId();
        });
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(s -> work.get());
    }

    private CollectionsDtos.PromiseRequest promise(UUID customer, UUID invoice, String currency, Object... dateAmountPairs) {
        List<CollectionsDtos.InstallmentRequest> installments = new java.util.ArrayList<>();
        for (int i = 0; i < dateAmountPairs.length; i += 2) {
            installments.add(new CollectionsDtos.InstallmentRequest((LocalDate) dateAmountPairs[i],
                    new BigDecimal((String) dateAmountPairs[i + 1])));
        }
        return new CollectionsDtos.PromiseRequest(customer, invoice, currency, installments, CommunicationChannel.PHONE,
                null, "Call with AP team", null, null, null, null);
    }

    /** Records a payment through Payment Tracking; posts and allocates it to the invoice when {@code allocate}. */
    private UUID pay(UUID invoice, String amount, boolean post, boolean allocate) {
        UUID id = inTx(() -> payments.create(new PaymentDtos.PaymentRequest(CUSTOMER, new BigDecimal(amount), "INR",
                TODAY, null, PaymentMethod.BANK_TRANSFER, null, "UTR-" + UUID.randomUUID(), null, null, null, null)))
                .payment().paymentId();
        if (post) {
            inTx(() -> payments.post(id, allocate ? new PaymentDtos.PostRequest(
                    List.of(new PaymentDtos.AllocationLine(invoice, new BigDecimal(amount))), null) : null));
        }
        return id;
    }

    private CollectionsDtos.PromiseDetail detail(UUID promiseId) {
        return inTx(() -> promises.detail(promiseId));
    }

    private BigDecimal outstanding(UUID invoice) {
        return receivableRepository.findByInvoiceId(invoice).orElseThrow().getOutstandingBalance();
    }

    // ================================================================ creation and validation

    @Test
    void validCommitment_isRecorded_withoutTouchingTheInvoiceBalance() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "200000.00", "INR");

        CollectionsDtos.PromiseDetail d = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR",
                TODAY.plusDays(9), "200000.00")));

        assertThat(d.promise().status()).isEqualTo(PromiseStatus.PENDING);
        assertThat(d.promise().state()).isEqualTo(PromiseState.OPEN);
        assertThat(d.capturedOutstanding()).isEqualByComparingTo("200000.00");
        assertThat(d.promise().assignedToName()).isEqualTo("fe@example.com");
        assertThat(d.history()).singleElement().satisfies(e -> assertThat(e.eventType()).isEqualTo("CREATED"));
        assertThat(outstanding(invoice)).isEqualByComparingTo("200000.00");
        assertThat(receivableRepository.findByInvoiceId(invoice).orElseThrow().getStatus()).isEqualTo(ReceivableStatus.OUTSTANDING);
        assertThat(paymentRepository.count()).isZero();
    }

    @Test
    void invalidCommitments_areRejected_andNothingIsWritten() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "1000.00", "INR");
        UUID foreign = sentInvoice(OTHER, "P-2", "1000.00", "INR");

        assertThatThrownBy(() -> inTx(() -> promises.create(promise(UUID.randomUUID(), invoice, "INR", TODAY, "10.00"))))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class);
        assertThatThrownBy(() -> inTx(() -> promises.create(promise(CUSTOMER, UUID.randomUUID(), "INR", TODAY, "10.00"))))
                .hasMessageContaining("Invoice not found");
        assertThatThrownBy(() -> inTx(() -> promises.create(promise(CUSTOMER, foreign, "INR", TODAY, "10.00"))))
                .hasMessageContaining("another customer");
        assertThatThrownBy(() -> inTx(() -> promises.create(promise(CUSTOMER, invoice, "USD", TODAY, "10.00"))))
                .hasMessageContaining("does not match");
        assertThatThrownBy(() -> inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY, "0.00"))))
                .hasMessageContaining("greater than zero");
        assertThatThrownBy(() -> inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY, "-5.00"))))
                .hasMessageContaining("greater than zero");
        assertThatThrownBy(() -> inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR",
                TODAY.plusDays(1), "600.00", TODAY.plusDays(2), "400.01"))))
                .hasMessageContaining("more than the outstanding balance");
        assertThatThrownBy(() -> inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.minusDays(1), "10.00"))))
                .hasMessageContaining("past");
        assertThat(promiseRepository.count()).isZero();
        assertThat(installmentRepository.count()).isZero();
    }

    @Test
    void oneActiveSchedulePerInvoice_andRepeatedRequestsAreIdempotent() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "1000.00", "INR");
        CollectionsDtos.PromiseRequest keyed = new CollectionsDtos.PromiseRequest(CUSTOMER, invoice, "INR",
                List.of(new CollectionsDtos.InstallmentRequest(TODAY.plusDays(3), new BigDecimal("500.00"))),
                CommunicationChannel.EMAIL, null, null, null, null, null, "req-1");

        UUID first = inTx(() -> promises.create(keyed)).promise().promiseId();
        assertThat(inTx(() -> promises.create(keyed)).promise().promiseId()).isEqualTo(first);
        assertThatThrownBy(() -> inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(5), "100.00"))))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class);
        assertThat(promiseRepository.count()).isEqualTo(1);
    }

    // ================================================================ fulfilment

    @Test
    void scenario1And2_onlyPostedAllocatedPaymentsFulfil() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "200000.00", "INR");
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(9), "100000.00")))
                .promise().promiseId();

        pay(invoice, "30000.00", false, false);   // DRAFT
        pay(invoice, "40000.00", true, false);    // POSTED but unapplied
        assertThat(detail(id).promise().fulfilledAmount()).isEqualByComparingTo("0");
        assertThat(detail(id).promise().status()).isEqualTo(PromiseStatus.PENDING);

        pay(invoice, "50000.00", true, true);     // POSTED and allocated
        CollectionsDtos.PromiseDetail partial = detail(id);
        assertThat(partial.promise().status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
        assertThat(partial.promise().remainingAmount()).isEqualByComparingTo("50000.00");
        assertThat(partial.currentInvoiceOutstanding()).isEqualByComparingTo("150000.00");

        pay(invoice, "50000.00", true, true);
        assertThat(detail(id).promise().status()).isEqualTo(PromiseStatus.FULFILLED);
    }

    @Test
    void pendingApprovalPayments_doNotFulfil() {
        paymentProperties.setApprovalRequired(true);
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "1000.00", "INR");
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(2), "1000.00")))
                .promise().promiseId();
        UUID payment = pay(invoice, "1000.00", false, false);
        inTx(() -> payments.submit(payment));

        assertThat(detail(id).promise().fulfilledAmount()).isEqualByComparingTo("0");
    }

    @Test
    void scenario3_installmentsAreFulfilledChronologically() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "200000.00", "INR");
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR",
                TODAY.plusDays(19), "100000.00", TODAY.plusDays(9), "100000.00"))).promise().promiseId();

        pay(invoice, "100000.00", true, true);

        List<CollectionsDtos.InstallmentView> inst = detail(id).installments();
        assertThat(inst.get(0).promisedDate()).isEqualTo(TODAY.plusDays(9));
        assertThat(inst.get(0).status()).isEqualTo(PromiseStatus.FULFILLED);
        assertThat(inst.get(1).status()).isEqualTo(PromiseStatus.PENDING);
        assertThat(detail(id).promise().status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
    }

    @Test
    void scenario4_missedDate_isBrokenPromise_andTheBalanceIsUnchanged() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "100000.00", "INR");
        LocalDate promised = TODAY.plusDays(9);
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", promised, "100000.00"))).promise().promiseId();

        PaymentPromiseService dayAfter = promiseService(on(promised.plusDays(1)));
        assertThat(inTx(() -> dayAfter.detail(id)).promise().status()).isEqualTo(PromiseStatus.BROKEN_PROMISE);
        assertThat(outstanding(invoice)).isEqualByComparingTo("100000.00");
    }

    @Test
    void scenario5_reversal_recalculatesFulfilment() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "100000.00", "INR");
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(5), "100000.00")))
                .promise().promiseId();
        UUID payment = pay(invoice, "100000.00", true, true);
        assertThat(detail(id).promise().status()).isEqualTo(PromiseStatus.FULFILLED);

        inTx(() -> payments.requestReversal(payment, "Cheque bounced"));

        assertThat(detail(id).promise().status()).isEqualTo(PromiseStatus.PENDING);
        assertThat(detail(id).promise().fulfilledAmount()).isEqualByComparingTo("0");
        assertThat(paymentEventRepository.findByPaymentIdOrderByOccurredAtAsc(payment)).isNotEmpty();
    }

    @Test
    void paymentsAlreadyAllocatedBeforeTheCommitment_doNotCount() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "1000.00", "INR");
        pay(invoice, "400.00", true, true);

        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(3), "600.00")))
                .promise().promiseId();

        CollectionsDtos.PromiseDetail d = detail(id);
        assertThat(d.capturedOutstanding()).isEqualByComparingTo("600.00");
        assertThat(d.baselineAllocated()).isEqualByComparingTo("400.00");
        assertThat(d.promise().fulfilledAmount()).isEqualByComparingTo("0");
    }

    // ================================================================ lifecycle

    @Test
    void update_supersedesInstallments_keepsHistory_andFulfilledSchedulesAreFrozen() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "1000.00", "INR");
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(3), "1000.00")))
                .promise().promiseId();

        inTx(() -> promises.update(id, new CollectionsDtos.PromiseUpdateRequest(List.of(
                new CollectionsDtos.InstallmentRequest(TODAY.plusDays(3), new BigDecimal("500.00")),
                new CollectionsDtos.InstallmentRequest(TODAY.plusDays(10), new BigDecimal("500.00"))),
                null, null, "Split into two", 7L, "Second FE")));

        CollectionsDtos.PromiseDetail d = detail(id);
        assertThat(d.installments()).hasSize(2);
        assertThat(d.promise().assignedToName()).isEqualTo("Second FE");
        assertThat(installmentRepository.count()).as("superseded installment kept").isEqualTo(3);
        assertThat(d.history()).extracting(CollectionsDtos.EventView::eventType)
                .containsExactly("CREATED", "ASSIGNED", "UPDATED");

        pay(invoice, "1000.00", true, true);
        assertThatThrownBy(() -> inTx(() -> promises.update(id, new CollectionsDtos.PromiseUpdateRequest(List.of(
                new CollectionsDtos.InstallmentRequest(TODAY.plusDays(4), new BigDecimal("10.00"))),
                null, null, null, null, null)))).hasMessageContaining("FULFILLED");
    }

    @Test
    void cancellation_freezes_andANewScheduleIsAllowed_alsoAfterABrokenOne() {
        UUID invoice = sentInvoice(CUSTOMER, "P-1", "1000.00", "INR");
        UUID first = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(3), "500.00")))
                .promise().promiseId();
        assertThatThrownBy(() -> inTx(() -> promises.cancel(first, " "))).hasMessageContaining("reason");

        inTx(() -> promises.cancel(first, "Customer withdrew the promise"));
        assertThat(detail(first).promise().status()).isEqualTo(PromiseStatus.CANCELLED);
        assertThat(detail(first).promise().state()).isEqualTo(PromiseState.CANCELLED);
        assertThatThrownBy(() -> inTx(() -> promises.cancel(first, "again"))).hasMessageContaining("CANCELLED");

        LocalDate promised = TODAY.plusDays(4);
        UUID second = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", promised, "500.00"))).promise().promiseId();

        // The second is broken a week after its date: a third schedule closes it (frozen as BROKEN_PROMISE).
        PaymentPromiseService later = promiseService(on(promised.plusDays(7)));
        UUID third = inTx(() -> later.create(promise(CUSTOMER, invoice, "INR", promised.plusDays(14), "1000.00")))
                .promise().promiseId();
        CollectionsDtos.PromiseDetail closed = inTx(() -> later.detail(second));
        assertThat(closed.promise().state()).isEqualTo(PromiseState.CLOSED);
        assertThat(closed.promise().status()).isEqualTo(PromiseStatus.BROKEN_PROMISE);
        assertThat(inTx(() -> later.detail(third)).promise().status()).isEqualTo(PromiseStatus.PENDING);
        assertThat(outstanding(invoice)).isEqualByComparingTo("1000.00");
    }

    @Test
    void listsAndSummary_filterByDerivedStatus_andKeepCurrenciesApart() {
        UUID inr = sentInvoice(CUSTOMER, "P-INR", "1000.00", "INR");
        UUID usd = sentInvoice(CUSTOMER, "P-USD", "300.00", "USD");
        inTx(() -> promises.create(promise(CUSTOMER, inr, "INR", TODAY.plusDays(3), "1000.00")));
        inTx(() -> promises.create(promise(CUSTOMER, usd, "USD", TODAY.plusDays(3), "300.00")));
        pay(inr, "400.00", true, true);

        CollectionsDtos.PromiseSummary s = inTx(() -> promises.summary(CUSTOMER, null));
        assertThat(s.activeSchedules()).isEqualTo(2);
        assertThat(s.partiallyFulfilled()).isEqualTo(1);
        assertThat(s.pending()).isEqualTo(1);
        assertThat(s.activeTotalsByCurrency()).extracting(CollectionsDtos.CurrencyTotals::currency).containsExactly("INR", "USD");
        assertThat(s.activeTotalsByCurrency().get(0).remaining()).isEqualByComparingTo("600.00");

        assertThat(inTx(() -> promises.list(CUSTOMER, null, null, "PARTIALLY_FULFILLED", null, null, 0, 20, null, null))
                .getContent()).singleElement().satisfies(r -> assertThat(r.invoiceNumber()).isEqualTo("P-INR"));
        assertThat(inTx(() -> promises.list(null, null, null, null, null, null, 0, 1, "createdAt", "ASC")).getTotalElements())
                .isEqualTo(2);
        assertThatThrownBy(() -> inTx(() -> promises.list(null, null, null, "LATE", null, null, 0, 20, null, null)))
                .hasMessageContaining("Invalid status");
    }

    // ================================================================ follow-ups

    @Test
    void followUp_lifecycle_rescheduleCompleteCancel_withHistory() {
        UUID invoice = sentInvoice(CUSTOMER, "F-1", "1000.00", "INR");
        UUID id = inTx(() -> followUps.create(new CollectionsDtos.FollowUpRequest(CUSTOMER, invoice, null, TODAY,
                CommunicationChannel.PHONE, "Chase payment", null, null, null, null))).followUp().followUpId();
        assertThat(inTx(() -> followUps.detail(id)).followUp().due()).isEqualTo(FollowUpDue.DUE_TODAY);

        inTx(() -> followUps.update(id, new CollectionsDtos.FollowUpUpdateRequest(TODAY.plusDays(2), null, null,
                "Customer asked to call back", null, null, true)));
        CollectionsDtos.FollowUpDetail rescheduled = inTx(() -> followUps.detail(id));
        assertThat(rescheduled.followUp().status()).isEqualTo(FollowUpStatus.IN_PROGRESS);
        assertThat(rescheduled.followUp().due()).isEqualTo(FollowUpDue.UPCOMING);
        assertThat(rescheduled.history()).anySatisfy(e -> {
            assertThat(e.eventType()).isEqualTo("RESCHEDULED");
            assertThat(e.note()).startsWith(TODAY.toString());
        });

        assertThatThrownBy(() -> inTx(() -> followUps.complete(id, " "))).hasMessageContaining("outcome");
        inTx(() -> followUps.complete(id, "Promised payment by Friday"));
        assertThat(inTx(() -> followUps.detail(id)).followUp().outcome()).isEqualTo("Promised payment by Friday");
        assertThatThrownBy(() -> inTx(() -> followUps.complete(id, "again"))).hasMessageContaining("COMPLETED");
        assertThatThrownBy(() -> inTx(() -> followUps.cancel(id, "late"))).hasMessageContaining("COMPLETED");

        UUID other = inTx(() -> followUps.create(new CollectionsDtos.FollowUpRequest(CUSTOMER, null, null, TODAY,
                CommunicationChannel.EMAIL, "Send statement", null, null, null, null))).followUp().followUpId();
        inTx(() -> followUps.cancel(other, "Sent by the manager"));
        assertThatThrownBy(() -> inTx(() -> followUps.update(other, new CollectionsDtos.FollowUpUpdateRequest(
                TODAY.plusDays(1), null, null, null, null, null, null)))).hasMessageContaining("CANCELLED");
        assertThat(followUpRepository.count()).as("nothing is deleted").isEqualTo(2);
    }

    @Test
    void followUp_relationshipsAreValidated() {
        UUID foreignInvoice = sentInvoice(OTHER, "F-X", "10.00", "INR");
        UUID ownInvoice = sentInvoice(CUSTOMER, "F-O", "10.00", "INR");
        UUID foreignPromise = inTx(() -> promises.create(promise(OTHER, foreignInvoice, "INR", TODAY, "10.00")))
                .promise().promiseId();

        assertThatThrownBy(() -> inTx(() -> followUps.create(new CollectionsDtos.FollowUpRequest(UUID.randomUUID(), null,
                null, TODAY, CommunicationChannel.PHONE, "x", null, null, null, null))))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class);
        assertThatThrownBy(() -> inTx(() -> followUps.create(new CollectionsDtos.FollowUpRequest(CUSTOMER, foreignInvoice,
                null, TODAY, CommunicationChannel.PHONE, "x", null, null, null, null)))).hasMessageContaining("another customer");
        assertThatThrownBy(() -> inTx(() -> followUps.create(new CollectionsDtos.FollowUpRequest(CUSTOMER, ownInvoice,
                foreignPromise, TODAY, CommunicationChannel.PHONE, "x", null, null, null, null)))).hasMessageContaining("another customer");
        assertThatThrownBy(() -> inTx(() -> followUps.create(new CollectionsDtos.FollowUpRequest(CUSTOMER, null, null,
                TODAY, CommunicationChannel.PHONE, "x", null, 9L, " ", null)))).hasMessageContaining("assigneeName");
    }

    @Test
    void followUp_dueTracking_lists_andSummary_andItSurvivesPayment() {
        UUID invoice = sentInvoice(CUSTOMER, "F-1", "1000.00", "INR");
        for (LocalDate d : List.of(TODAY.minusDays(2), TODAY, TODAY.plusDays(3))) {
            inTx(() -> followUps.create(new CollectionsDtos.FollowUpRequest(CUSTOMER, invoice, null, d,
                    CommunicationChannel.PHONE, "Chase " + d, null, 5L, "FE Five", null)));
        }

        CollectionsDtos.FollowUpSummary s = inTx(() -> followUps.summary(null, 5L));
        assertThat(s.open()).isEqualTo(3);
        assertThat(s.overdue()).isEqualTo(1);
        assertThat(s.dueToday()).isEqualTo(1);
        assertThat(s.upcoming()).isEqualTo(1);
        assertThat(inTx(() -> followUps.list(null, null, null, 5L, null, "OVERDUE", null, null, 0, 20, null, null))
                .getContent()).singleElement().satisfies(f -> assertThat(f.scheduledDate()).isEqualTo(TODAY.minusDays(2)));
        assertThat(inTx(() -> followUps.list(CUSTOMER, null, null, null, null, null, null, null, 0, 2, null, "DESC"))
                .getTotalElements()).isEqualTo(3);

        pay(invoice, "1000.00", true, true);
        assertThat(inTx(() -> followUps.list(null, invoice, null, null, null, null, null, null, 0, 20, null, null))
                .getContent()).hasSize(3);
    }

    // ================================================================ review round 1: attribution

    private UUID allocationOf(UUID payment) {
        return allocationRepository.findAll().stream().filter(a -> a.getPaymentId().equals(payment))
                .findFirst().orElseThrow().getPaymentAllocationId();
    }

    private List<String> history(UUID promiseId) {
        return detail(promiseId).history().stream().map(e -> e.eventType() + ": " + e.note()).toList();
    }

    @Test
    void reversingAPrePromiseAllocation_doesNotEraseALaterPaymentsFulfilment() {
        UUID invoice = sentInvoice(CUSTOMER, "R-1", "1000.00", "INR");
        UUID before = pay(invoice, "400.00", true, true);
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(5), "600.00")))
                .promise().promiseId();
        pay(invoice, "600.00", true, true);
        assertThat(detail(id).promise().status()).isEqualTo(PromiseStatus.FULFILLED);

        inTx(() -> payments.requestReversal(before, "Cheque bounced"));

        CollectionsDtos.PromiseDetail d = detail(id);
        assertThat(d.promise().status()).as("the 600 paid after the promise still counts").isEqualTo(PromiseStatus.FULFILLED);
        assertThat(d.promise().fulfilledAmount()).isEqualByComparingTo("600.00");
        assertThat(d.currentInvoiceOutstanding()).as("the balance itself is Payment Tracking's").isEqualByComparingTo("400.00");
    }

    @Test
    void unallocatingAPrePromiseAllocation_doesNotEraseALaterPaymentsFulfilment() {
        UUID invoice = sentInvoice(CUSTOMER, "R-2", "1000.00", "INR");
        UUID before = pay(invoice, "400.00", true, true);
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(5), "600.00")))
                .promise().promiseId();
        pay(invoice, "300.00", true, true);

        inTx(() -> payments.unallocate(before, allocationOf(before), "Applied to the wrong invoice"));

        CollectionsDtos.PromiseDetail d = detail(id);
        assertThat(d.promise().status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
        assertThat(d.promise().fulfilledAmount()).isEqualByComparingTo("300.00");
    }

    @Test
    void unallocatingAPostPromiseAllocation_removesExactlyItsContribution() {
        UUID invoice = sentInvoice(CUSTOMER, "R-3", "1000.00", "INR");
        UUID id = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR",
                TODAY.plusDays(3), "500.00", TODAY.plusDays(10), "500.00"))).promise().promiseId();
        UUID first = pay(invoice, "500.00", true, true);
        pay(invoice, "200.00", true, true);
        assertThat(detail(id).promise().fulfilledAmount()).isEqualByComparingTo("700.00");

        inTx(() -> payments.unallocate(first, allocationOf(first), "Belongs to another invoice"));

        CollectionsDtos.PromiseDetail d = detail(id);
        assertThat(d.promise().fulfilledAmount()).isEqualByComparingTo("200.00");
        assertThat(d.promise().status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
        assertThat(d.installments().get(0).fulfilledAmount()).as("re-applied chronologically").isEqualByComparingTo("200.00");
        assertThat(d.installments().get(1).fulfilledAmount()).isEqualByComparingTo("0");
    }

    @Test
    void aPaymentFulfilsOnlyTheScheduleThatWasOpenWhenItWasAllocated() {
        UUID invoice = sentInvoice(CUSTOMER, "R-4", "1000.00", "INR");
        UUID a = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(2), "500.00")))
                .promise().promiseId();
        pay(invoice, "500.00", true, true);
        UUID b = inTx(() -> promises.create(promise(CUSTOMER, invoice, "INR", TODAY.plusDays(5), "500.00")))
                .promise().promiseId();
        assertThat(detail(a).promise().state()).isEqualTo(PromiseState.CLOSED);
        assertThat(detail(b).promise().fulfilledAmount()).as("A's payment is not B's").isEqualByComparingTo("0");

        pay(invoice, "500.00", true, true);

        assertThat(detail(b).promise().status()).isEqualTo(PromiseStatus.FULFILLED);
        assertThat(detail(a).promise().fulfilledAmount()).as("B's payment is not A's").isEqualByComparingTo("500.00");
        assertThat(detail(a).promise().status()).isEqualTo(PromiseStatus.FULFILLED);
    }

    // ================================================================ review round 1: broken-promise history

    @Test
    void latePaymentAfterABrokenPromise_isFulfilledLate_withTheTransitionsInTheHistory() {
        UUID invoice = sentInvoice(CUSTOMER, "L-1", "1000.00", "INR");
        // Recorded 20 days ago for 10 days ago (service clock in the past); today the date has been missed.
        PaymentPromiseService earlier = promiseService(on(TODAY.minusDays(20)));
        UUID id = inTx(() -> earlier.create(promise(CUSTOMER, invoice, "INR", TODAY.minusDays(10), "1000.00")))
                .promise().promiseId();
        assertThat(detail(id).promise().status()).isEqualTo(PromiseStatus.BROKEN_PROMISE);
        // Unproxied service in this test: run the monitor in a transaction, as the Spring proxy does per schedule.
        tx.executeWithoutResult(s -> new PromiseStatusMonitor(promises).recordTransitions());

        pay(invoice, "1000.00", true, true);

        CollectionsDtos.PromiseDetail d = detail(id);
        assertThat(d.promise().status()).isEqualTo(PromiseStatus.FULFILLED_LATE);
        assertThat(d.promise().missedInstallments()).isEqualTo(1);
        assertThat(d.installments().get(0).missed()).isTrue();
        assertThat(d.installments().get(0).fulfilledOn()).isEqualTo(TODAY);
        assertThat(inTx(() -> promises.recordStatusChange(id))).isTrue();
        assertThat(inTx(() -> promises.recordStatusChange(id))).as("recorded once").isFalse();
        assertThat(history(id)).filteredOn(h -> h.startsWith("STATUS_CHANGED")).satisfiesExactly(
                h -> assertThat(h).contains("PENDING -> BROKEN_PROMISE since " + TODAY.minusDays(9)),
                h -> assertThat(h).contains("BROKEN_PROMISE -> FULFILLED_LATE since " + TODAY));
        assertThat(inTx(() -> promises.summary(CUSTOMER, null)).fulfilledLate()).isEqualTo(1);
        assertThat(inTx(() -> promises.list(null, null, null, "FULFILLED_LATE", null, null, 0, 20, null, null))
                .getContent()).hasSize(1);
    }

    @Test
    void multipleInstallments_partialAndLate_andPastInstallmentsCannotBeEditedAway() {
        UUID invoice = sentInvoice(CUSTOMER, "L-2", "1000.00", "INR");
        PaymentPromiseService earlier = promiseService(on(TODAY.minusDays(20)));
        UUID id = inTx(() -> earlier.create(promise(CUSTOMER, invoice, "INR",
                TODAY.minusDays(10), "300.00", TODAY.plusDays(10), "700.00"))).promise().promiseId();

        pay(invoice, "300.00", true, true);
        pay(invoice, "100.00", true, true);

        CollectionsDtos.PromiseDetail d = detail(id);
        assertThat(d.promise().status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
        assertThat(d.promise().missedInstallments()).isEqualTo(1);
        assertThat(d.installments().get(0).status()).isEqualTo(PromiseStatus.FULFILLED_LATE);
        assertThat(d.installments().get(1).status()).isEqualTo(PromiseStatus.PARTIALLY_FULFILLED);
        assertThat(d.installments().get(1).fulfilledAmount()).isEqualByComparingTo("100.00");

        assertThatThrownBy(() -> inTx(() -> promises.update(id, new CollectionsDtos.PromiseUpdateRequest(List.of(
                new CollectionsDtos.InstallmentRequest(TODAY.plusDays(15), new BigDecimal("1000.00"))),
                null, null, null, null, null)))).hasMessageContaining("history");

        inTx(() -> promises.update(id, new CollectionsDtos.PromiseUpdateRequest(List.of(
                new CollectionsDtos.InstallmentRequest(TODAY.minusDays(10), new BigDecimal("300.00")),
                new CollectionsDtos.InstallmentRequest(TODAY.plusDays(15), new BigDecimal("700.00"))),
                null, null, "Second part moved", null, null)));
        CollectionsDtos.PromiseDetail updated = detail(id);
        assertThat(updated.promise().missedInstallments()).as("the miss is still on record").isEqualTo(1);
        assertThat(updated.installments().get(1).promisedDate()).isEqualTo(TODAY.plusDays(15));
    }

    @Test
    void cancelledSchedule_keepsTheStatusOfFulfilledAndMissedInstallments() {
        UUID invoice = sentInvoice(CUSTOMER, "L-3", "1000.00", "INR");
        PaymentPromiseService earlier = promiseService(on(TODAY.minusDays(20)));
        UUID id = inTx(() -> earlier.create(promise(CUSTOMER, invoice, "INR",
                TODAY.minusDays(10), "300.00", TODAY.plusDays(10), "700.00"))).promise().promiseId();

        inTx(() -> promises.cancel(id, "Customer disputes the invoice"));

        CollectionsDtos.PromiseDetail d = detail(id);
        assertThat(d.promise().status()).isEqualTo(PromiseStatus.CANCELLED);
        assertThat(d.statusAtClose()).isEqualTo(PromiseStatus.CANCELLED);
        assertThat(d.installments()).extracting(CollectionsDtos.InstallmentView::status)
                .containsExactly(PromiseStatus.BROKEN_PROMISE, PromiseStatus.CANCELLED);
        assertThat(history(id)).anySatisfy(h -> assertThat(h).startsWith("STATUS_CHANGED: PENDING -> BROKEN_PROMISE"));
    }

    // ================================================================ review round 1: assignees

    @Test
    void assignee_mustBeAPositiveId_andSelfAssignmentUsesTheAuthenticatedName() {
        UUID invoice = sentInvoice(CUSTOMER, "A-1", "1000.00", "INR");
        CollectionsDtos.PromiseRequest negative = new CollectionsDtos.PromiseRequest(CUSTOMER, invoice, "INR",
                List.of(new CollectionsDtos.InstallmentRequest(TODAY.plusDays(3), new BigDecimal("10.00"))),
                CommunicationChannel.PHONE, null, null, null, -4L, "Somebody", null);
        assertThatThrownBy(() -> inTx(() -> promises.create(negative))).hasMessageContaining("positive");

        CollectionsDtos.PromiseRequest self = new CollectionsDtos.PromiseRequest(CUSTOMER, invoice, "INR",
                List.of(new CollectionsDtos.InstallmentRequest(TODAY.plusDays(3), new BigDecimal("10.00"))),
                CommunicationChannel.PHONE, null, null, null, 1L, null, null);
        assertThat(inTx(() -> promises.create(self)).promise().assignedToName()).isEqualTo("fe@example.com");

        assertThatThrownBy(() -> inTx(() -> followUps.create(new CollectionsDtos.FollowUpRequest(CUSTOMER, null, null,
                TODAY, CommunicationChannel.PHONE, "x", null, 0L, "Nobody", null)))).hasMessageContaining("positive");
    }
}
