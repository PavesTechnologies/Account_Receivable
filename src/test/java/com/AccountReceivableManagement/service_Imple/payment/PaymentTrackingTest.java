package com.AccountReceivableManagement.service_Imple.payment;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.incoming_email.PaymentConfirmation;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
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
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailViews;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Payment Tracking against a real (H2, MySQL mode) database with real invoices and receivables: verification of client
 * confirmations, recording, approval, posting, allocation scenarios, balance and status, unallocation, reversal,
 * duplicate and concurrency protection. Client/currency master data and the authenticated user are stubbed.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:payment_tracking;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PaymentTrackingTest {

    private static final UUID CLIENT = UUID.randomUUID();
    private static final UUID OTHER_CLIENT = UUID.randomUUID();

    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentAllocationRepository allocationRepository;
    @Autowired private PaymentReversalRepository reversalRepository;
    @Autowired private PaymentEventRepository eventRepository;
    @Autowired private PaymentDocumentRepository documentRepository;
    @Autowired private ReceivableRepository receivableRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private PaymentConfirmationRepository confirmationRepository;
    @Autowired private IncomingEmailAttachmentRepository attachmentRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    private TransactionTemplate tx;
    private PaymentProperties properties;
    private FinancialActionAuthorizer authorizer;
    private PaymentService service;

    private final Actor executive = new Actor(1L, "fe@example.com");
    private final Actor manager = new Actor(2L, "fm@example.com");
    private Actor current;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        properties = new PaymentProperties();
        current = executive;

        ClientRepository clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv -> Optional.of(Client.builder()
                .clientId(inv.getArgument(0)).clientName("Client Ltd").build()));
        CurrencyMasterRepository currencies = mock(CurrencyMasterRepository.class);
        when(currencies.findByCurrencyCodeIgnoreCase(anyString())).thenAnswer(inv ->
                List.of("INR", "USD").contains(((String) inv.getArgument(0)).toUpperCase())
                        ? Optional.of(CurrencyMaster.builder().currencyCode(inv.getArgument(0)).build()) : Optional.empty());

        authorizer = mock(FinancialActionAuthorizer.class);
        when(authorizer.currentActor()).thenAnswer(inv -> current);
        when(authorizer.requirePermission(any())).thenAnswer(inv -> {
            FinancialAction action = inv.getArgument(0);
            if (action == FinancialAction.PAYMENT_APPROVAL && current != manager) {
                throw new AccessDeniedException("Finance Manager only.");
            }
            return current;
        });
        doAnswer(inv -> {
            Long maker = inv.getArgument(0);
            Actor approver = inv.getArgument(1);
            if (maker != null && maker.equals(approver.userId())) {
                throw new AccessDeniedException("maker-checker");
            }
            return null;
        }).when(authorizer).requireDifferentFromMaker(any(), any(), anyString());

        service = new PaymentService(paymentRepository, allocationRepository, reversalRepository, eventRepository,
                documentRepository, receivableRepository, confirmationRepository, invoiceRepository, clients,
                currencies, authorizer, properties, new ImapProperties(),
                new IncomingEmailViews(invoiceRepository, attachmentRepository));
    }

    @AfterEach
    void tearDown() {
        tx.executeWithoutResult(s -> {
            eventRepository.deleteAll();
            documentRepository.deleteAll();
            allocationRepository.deleteAll();
            reversalRepository.deleteAll();
            paymentRepository.deleteAll();
            confirmationRepository.deleteAll();
            receivableRepository.deleteAll();
            invoiceRepository.deleteAll();
        });
    }

    // ================================================================ fixtures

    /** A sent invoice with its receivable. */
    private UUID sentInvoice(String number, UUID client, String amount, String currency) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder()
                    .invoiceNumber(number).clientId(client).clientName("Client Ltd").projectId(23L)
                    .billingPeriodStart(LocalDate.of(2026, 10, 1)).billingPeriodEnd(LocalDate.of(2026, 10, 31))
                    .currencyCode(currency).subtotal(new BigDecimal(amount)).totalTaxAmount(BigDecimal.ZERO)
                    .grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(LocalDate.of(2026, 11, 1)).generatedAt(LocalDateTime.now())
                    .status(InvoiceStatus.SENT).build());
            receivableRepository.save(Receivable.builder()
                    .invoice(invoice).invoiceNumber(number).clientId(client).clientName("Client Ltd").projectId(23L)
                    .currencyCode(currency).invoiceDate(invoice.getInvoiceDate()).dueDate(LocalDate.of(2026, 12, 1))
                    .invoiceAmount(new BigDecimal(amount)).outstandingBalance(new BigDecimal(amount))
                    .status(ReceivableStatus.OUTSTANDING).build());
            return invoice.getInvoiceId();
        });
    }

    private PaymentDtos.PaymentRequest request(UUID client, String amount, String currency, String reference) {
        return new PaymentDtos.PaymentRequest(client, new BigDecimal(amount), currency, LocalDate.now().minusDays(1),
                null, PaymentMethod.BANK_TRANSFER, "HDFC-XXXX1234", reference, "Client Ltd", null, null, null);
    }

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(s -> work.get());
    }

    private UUID recordAndPost(String amount, String reference, PaymentDtos.AllocationLine... lines) {
        UUID id = inTx(() -> service.create(request(CLIENT, amount, "INR", reference))).payment().paymentId();
        inTx(() -> service.post(id, new PaymentDtos.PostRequest(List.of(lines), null)));
        return id;
    }

    private static PaymentDtos.AllocationLine line(UUID invoiceId, String amount) {
        return new PaymentDtos.AllocationLine(invoiceId, new BigDecimal(amount));
    }

    private PaymentDtos.InvoiceBalance balance(UUID invoiceId) {
        return inTx(() -> service.invoiceBalance(invoiceId));
    }

    // ================================================================ confirmation review

    @Test
    void confirmationVerification_recordsADraftPayment_andChangesNoBalance() {
        UUID invoiceId = sentInvoice("INV-A", CLIENT, "11800.00", "INR");
        UUID confirmationId = tx.execute(s -> confirmationRepository.save(PaymentConfirmation.builder()
                .invoiceId(invoiceId).invoiceNumber("INV-A").clientId(CLIENT).incomingEmailId(UUID.randomUUID())
                .reportedAmount(new BigDecimal("11800")).receiptCount(0).evidenceMissing(true)
                .status(PaymentConfirmationStatus.PENDING_VERIFICATION).build()).getPaymentConfirmationId());
        assertThat(PaymentService.missingInformation(confirmationRepository.findById(confirmationId).orElseThrow()))
                .contains("No payment receipt attached.", "No transaction reference / UTR.");

        PaymentDtos.PaymentDetail draft = inTx(() -> service.verifyConfirmation(confirmationId,
                new PaymentDtos.VerifyConfirmationRequest(new BigDecimal("11800.00"), "INR", LocalDate.now(), null,
                        PaymentMethod.BANK_TRANSFER, "HDFC-1234", "UTR0001", null, null, "Matched on bank portal")));

        assertThat(draft.payment().status()).isEqualTo(PaymentStatus.DRAFT);
        assertThat(draft.payment().paymentConfirmationId()).isEqualTo(confirmationId);
        PaymentConfirmation verified = confirmationRepository.findById(confirmationId).orElseThrow();
        assertThat(verified.getStatus()).isEqualTo(PaymentConfirmationStatus.VERIFIED);
        assertThat(verified.getPaymentId()).isEqualTo(draft.payment().paymentId());
        // Verification alone settles nothing.
        assertThat(balance(invoiceId).outstandingBalance()).isEqualByComparingTo("11800.00");

        assertThatThrownBy(() -> inTx(() -> service.verifyConfirmation(confirmationId,
                new PaymentDtos.VerifyConfirmationRequest(new BigDecimal("1"), "INR", LocalDate.now(), null,
                        PaymentMethod.BANK_TRANSFER, null, null, null, null, null))))
                .hasMessageContaining("already VERIFIED");
    }

    @Test
    void confirmationRejection_needsAReason_andRecordsNoPayment() {
        UUID invoiceId = sentInvoice("INV-A", CLIENT, "100.00", "INR");
        UUID confirmationId = tx.execute(s -> confirmationRepository.save(PaymentConfirmation.builder()
                .invoiceId(invoiceId).clientId(CLIENT).incomingEmailId(UUID.randomUUID()).receiptCount(1)
                .evidenceMissing(false).status(PaymentConfirmationStatus.PENDING_VERIFICATION).build())
                .getPaymentConfirmationId());

        assertThatThrownBy(() -> inTx(() -> { service.rejectConfirmation(confirmationId, " "); return null; }))
                .hasMessageContaining("reason is required");
        inTx(() -> { service.rejectConfirmation(confirmationId, "No matching credit in the bank statement"); return null; });

        assertThat(confirmationRepository.findById(confirmationId).orElseThrow().getStatus())
                .isEqualTo(PaymentConfirmationStatus.REJECTED);
        assertThat(paymentRepository.count()).isZero();
    }

    // ================================================================ allocation scenarios

    @Test
    void fullPayment_settlesTheInvoice() {
        UUID invoice = sentInvoice("INV-1", CLIENT, "11800.00", "INR");

        UUID payment = recordAndPost("11800.00", "UTR-FULL", line(invoice, "11800.00"));

        PaymentDtos.InvoiceBalance b = balance(invoice);
        assertThat(b.outstandingBalance()).isEqualByComparingTo("0");
        assertThat(b.postedAllocatedAmount()).isEqualByComparingTo("11800");
        assertThat(b.paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);
        assertThat(receivableRepository.findByInvoiceId(invoice).orElseThrow().getStatus()).isEqualTo(ReceivableStatus.SETTLED);
        assertThat(inTx(() -> service.detail(payment)).payment().applicationState())
                .isEqualTo(PaymentDtos.ApplicationState.FULLY_APPLIED);
        // Invoice lifecycle status is untouched.
        assertThat(invoiceRepository.findById(invoice).orElseThrow().getStatus()).isEqualTo(InvoiceStatus.SENT);
    }

    @Test
    void partialPayment_leavesTheRemainingBalance_andASecondPaymentSettlesIt() {
        UUID invoice = sentInvoice("INV-1", CLIENT, "11800.00", "INR");

        recordAndPost("7000.00", "UTR-P1", line(invoice, "7000.00"));
        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("4800.00");
        assertThat(balance(invoice).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PARTIALLY_PAID);

        recordAndPost("4800.00", "UTR-P2", line(invoice, "4800.00"));
        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("0");
        assertThat(balance(invoice).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);
        assertThat(balance(invoice).allocations()).hasSize(2);
    }

    @Test
    void multiplePaymentsAgainstOneInvoice() {
        UUID invoice = sentInvoice("INV-1", CLIENT, "11800.00", "INR");
        recordAndPost("5000.00", "UTR-M1", line(invoice, "5000.00"));
        recordAndPost("6800.00", "UTR-M2", line(invoice, "6800.00"));

        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("0");
        assertThat(balance(invoice).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);
    }

    @Test
    void onePaymentAcrossTwoInvoices() {
        UUID first = sentInvoice("INV-1", CLIENT, "18000.00", "INR");
        UUID second = sentInvoice("INV-2", CLIENT, "12000.00", "INR");

        UUID payment = recordAndPost("30000.00", "UTR-SPLIT", line(first, "18000.00"), line(second, "12000.00"));

        assertThat(balance(first).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);
        assertThat(balance(second).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);
        assertThat(inTx(() -> service.detail(payment)).payment().unappliedAmount()).isEqualByComparingTo("0");
    }

    @Test
    void unappliedPayment_staysOnAccount_andIsAllocatedLater() {
        UUID invoice = sentInvoice("INV-1", CLIENT, "11800.00", "INR");
        UUID payment = recordAndPost("10000.00", "UTR-UNAPPLIED");

        PaymentDtos.PaymentSummary summary = inTx(() -> service.detail(payment)).payment();
        assertThat(summary.applicationState()).isEqualTo(PaymentDtos.ApplicationState.UNAPPLIED);
        assertThat(summary.unappliedAmount()).isEqualByComparingTo("10000");
        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("11800");
        assertThat(inTx(() -> service.unapplied(CLIENT))).extracting(PaymentDtos.PaymentSummary::paymentId).containsExactly(payment);
        assertThat(inTx(() -> service.eligibleInvoices(CLIENT, "INR"))).extracting(PaymentDtos.EligibleInvoice::invoiceId)
                .containsExactly(invoice);

        inTx(() -> service.allocate(payment, new PaymentDtos.AllocateRequest(List.of(line(invoice, "10000.00")), null)));
        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("1800.00");
        assertThat(inTx(() -> service.unapplied(CLIENT))).isEmpty();
    }

    @Test
    void excessPayment_isNeverAllocatedBeyondTheBalance_andStaysUnapplied() {
        UUID invoice = sentInvoice("INV-1", CLIENT, "11800.00", "INR");
        UUID payment = recordAndPost("15000.00", "UTR-EXCESS");

        assertThatThrownBy(() -> inTx(() -> service.allocate(payment,
                new PaymentDtos.AllocateRequest(List.of(line(invoice, "15000.00")), null))))
                .hasMessageContaining("exceeds its outstanding balance");

        inTx(() -> service.allocate(payment, new PaymentDtos.AllocateRequest(List.of(line(invoice, "11800.00")), null)));
        assertThat(balance(invoice).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);
        assertThat(inTx(() -> service.detail(payment)).payment().unappliedAmount()).isEqualByComparingTo("3200.00");
    }

    // ================================================================ validation and protection

    @Test
    void allocationValidation_rejectsWrongClientCurrencySettledOverdrawnAndUnpostedCases_atomically() {
        UUID own = sentInvoice("INV-OWN", CLIENT, "1000.00", "INR");
        UUID foreign = sentInvoice("INV-FOREIGN", OTHER_CLIENT, "1000.00", "INR");
        UUID dollars = sentInvoice("INV-USD", CLIENT, "1000.00", "USD");
        UUID payment = recordAndPost("2000.00", "UTR-VAL");

        assertThatThrownBy(() -> inTx(() -> service.allocate(payment, new PaymentDtos.AllocateRequest(
                List.of(line(own, "500.00"), line(foreign, "500.00")), null))))
                .hasMessageContaining("belongs to another client");
        assertThat(allocationRepository.count()).as("nothing from a rejected request is kept").isZero();
        assertThat(balance(own).outstandingBalance()).isEqualByComparingTo("1000.00");

        assertThatThrownBy(() -> inTx(() -> service.allocate(payment, new PaymentDtos.AllocateRequest(
                List.of(line(dollars, "500.00")), null)))).hasMessageContaining("is in USD");
        assertThatThrownBy(() -> inTx(() -> service.allocate(payment, new PaymentDtos.AllocateRequest(
                List.of(line(UUID.randomUUID(), "1.00")), null)))).hasMessageContaining("has no receivable");

        inTx(() -> service.allocate(payment, new PaymentDtos.AllocateRequest(List.of(line(own, "1000.00")), null)));
        assertThatThrownBy(() -> inTx(() -> service.allocate(payment, new PaymentDtos.AllocateRequest(
                List.of(line(own, "1.00")), null)))).hasMessageContaining("already fully paid");

        UUID small = inTx(() -> service.create(request(CLIENT, "100.00", "INR", "UTR-SMALL"))).payment().paymentId();
        UUID another = sentInvoice("INV-OTHER", CLIENT, "1000.00", "INR");
        assertThatThrownBy(() -> inTx(() -> service.allocate(small, new PaymentDtos.AllocateRequest(
                List.of(line(another, "50.00")), null)))).hasMessageContaining("Only a POSTED payment");
        inTx(() -> service.post(small, null));
        assertThatThrownBy(() -> inTx(() -> service.allocate(small, new PaymentDtos.AllocateRequest(
                List.of(line(another, "150.00")), null)))).hasMessageContaining("only 100.00 INR of this payment is unapplied");
    }

    @Test
    void paymentInputValidation() {
        assertThatThrownBy(() -> inTx(() -> service.create(request(CLIENT, "10.005", "INR", null))))
                .hasMessageContaining("2 decimal places");
        assertThatThrownBy(() -> inTx(() -> service.create(request(CLIENT, "10.00", "XYZ", null))))
                .hasMessageContaining("not a configured currency");
        assertThatThrownBy(() -> inTx(() -> service.create(new PaymentDtos.PaymentRequest(CLIENT, BigDecimal.TEN, "INR",
                LocalDate.now().plusDays(1), null, PaymentMethod.CASH, null, null, null, null, null, null))))
                .hasMessageContaining("future");
    }

    @Test
    void duplicateTransactionReference_isRefused_whateverItsFormatting_untilTheFirstIsReversed() {
        UUID first = recordAndPost("100.00", "HDFC 0001-2345");

        assertThatThrownBy(() -> inTx(() -> service.create(request(CLIENT, "100.00", "INR", "hdfc00012345"))))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class);
        // The same reference of another client is a different transaction.
        inTx(() -> service.create(request(OTHER_CLIENT, "100.00", "INR", "HDFC0001-2345")));

        inTx(() -> service.requestReversal(first, "Recorded with the wrong amount"));
        inTx(() -> service.create(request(CLIENT, "110.00", "INR", "HDFC 0001-2345")));
    }

    @Test
    void postingAndAllocation_areIdempotent() {
        UUID invoice = sentInvoice("INV-1", CLIENT, "1000.00", "INR");
        UUID payment = inTx(() -> service.create(request(CLIENT, "600.00", "INR", "UTR-IDEM"))).payment().paymentId();

        inTx(() -> service.post(payment, null));
        inTx(() -> service.post(payment, null));
        PaymentDtos.AllocateRequest same = new PaymentDtos.AllocateRequest(List.of(line(invoice, "300.00")), "req-1");
        inTx(() -> service.allocate(payment, same));
        inTx(() -> service.allocate(payment, same));

        assertThat(allocationRepository.count()).isEqualTo(1);
        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("700.00");
        assertThat(eventRepository.findByPaymentIdOrderByOccurredAtAsc(payment))
                .filteredOn(e -> e.getEventType() == com.AccountReceivableManagement.entity_enums.payment.PaymentEventType.POSTED)
                .hasSize(1);
    }

    @Test
    void unallocation_restoresTheBalance_andKeepsTheHistory() {
        UUID invoice = sentInvoice("INV-1", CLIENT, "1000.00", "INR");
        UUID payment = recordAndPost("1000.00", "UTR-UN", line(invoice, "1000.00"));
        UUID allocation = allocationRepository.findByPaymentIdOrderByAllocatedAtAsc(payment).get(0).getPaymentAllocationId();

        inTx(() -> service.unallocate(payment, allocation, "Allocated to the wrong invoice"));

        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("1000.00");
        assertThat(balance(invoice).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.OPEN);
        assertThat(allocationRepository.findById(allocation).orElseThrow().getStatus())
                .isEqualTo(PaymentAllocationStatus.UNALLOCATED);
        assertThat(inTx(() -> service.detail(payment)).payment().unappliedAmount()).isEqualByComparingTo("1000.00");
    }

    // ================================================================ reversal

    @Test
    void reversal_reopensTheInvoices_keepsTheOriginalRecords_andCannotHappenTwice() {
        UUID first = sentInvoice("INV-1", CLIENT, "1000.00", "INR");
        UUID second = sentInvoice("INV-2", CLIENT, "500.00", "INR");
        UUID payment = recordAndPost("1500.00", "UTR-REV", line(first, "1000.00"), line(second, "300.00"));

        PaymentDtos.PaymentDetail reversed = inTx(() -> service.requestReversal(payment, "Cheque returned by the bank"));

        assertThat(reversed.payment().status()).isEqualTo(PaymentStatus.REVERSED);
        assertThat(reversed.reversals()).singleElement().satisfies(r ->
                assertThat(r.reversedAllocationAmount()).isEqualByComparingTo("1300.00"));
        assertThat(reversed.allocations()).allSatisfy(a -> assertThat(a.status()).isEqualTo(PaymentAllocationStatus.REVERSED));
        assertThat(balance(first).outstandingBalance()).isEqualByComparingTo("1000.00");
        assertThat(balance(first).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.OPEN);
        assertThat(receivableRepository.findByInvoiceId(second).orElseThrow().getStatus()).isEqualTo(ReceivableStatus.OUTSTANDING);
        assertThat(paymentRepository.findById(payment)).isPresent();

        assertThatThrownBy(() -> inTx(() -> service.requestReversal(payment, "again")))
                .hasMessageContaining("already reversed");
    }

    @Test
    void configuredReversalApproval_requiresAnotherUser() {
        properties.setReversalApprovalRequired(true);
        UUID invoice = sentInvoice("INV-1", CLIENT, "1000.00", "INR");
        UUID payment = recordAndPost("1000.00", "UTR-RA", line(invoice, "1000.00"));

        PaymentDtos.PaymentDetail pending = inTx(() -> service.requestReversal(payment, "Duplicate entry"));
        assertThat(pending.payment().status()).isEqualTo(PaymentStatus.POSTED);
        assertThat(balance(invoice).paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);

        assertThatThrownBy(() -> inTx(() -> service.approveReversal(payment, null)))
                .isInstanceOf(AccessDeniedException.class); // an executive cannot approve
        current = manager;
        inTx(() -> service.approveReversal(payment, "Confirmed duplicate"));
        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("1000.00");
    }

    // ================================================================ approval policy

    @Test
    void configuredApproval_blocksPostingUntilAnotherUserApproves() {
        properties.setApprovalRequired(true);
        UUID payment = inTx(() -> service.create(request(CLIENT, "100.00", "INR", "UTR-APR"))).payment().paymentId();

        assertThatThrownBy(() -> inTx(() -> service.post(payment, null))).hasMessageContaining("must be approved");
        inTx(() -> service.submit(payment));

        // The recorder/verifier is also a manager here: maker-checker still refuses.
        Actor makerManager = new Actor(1L, "fe-and-fm@example.com");
        current = makerManager;
        org.mockito.Mockito.doReturn(makerManager).when(authorizer).requirePermission(FinancialAction.PAYMENT_APPROVAL);
        assertThatThrownBy(() -> inTx(() -> service.approve(payment, null))).isInstanceOf(AccessDeniedException.class);

        org.mockito.Mockito.doReturn(manager).when(authorizer).requirePermission(FinancialAction.PAYMENT_APPROVAL);
        current = manager;
        inTx(() -> service.approve(payment, "Checked against statement"));
        current = executive;
        assertThat(inTx(() -> service.post(payment, null)).payment().status()).isEqualTo(PaymentStatus.POSTED);
    }

    @Test
    void withoutApprovalPolicy_theVerifyingExecutivePostsDirectly() {
        UUID payment = inTx(() -> service.create(request(CLIENT, "100.00", "INR", "UTR-DIRECT"))).payment().paymentId();
        assertThatThrownBy(() -> inTx(() -> service.submit(payment))).hasMessageContaining("not configured");
        assertThat(inTx(() -> service.post(payment, null)).payment().status()).isEqualTo(PaymentStatus.POSTED);
    }

    // ================================================================ concurrency

    @Test
    void concurrentAllocations_cannotConsumeTheSameOutstandingBalanceTwice() throws Exception {
        UUID invoice = sentInvoice("INV-RACE", CLIENT, "1000.00", "INR");
        UUID a = recordAndPost("1000.00", "UTR-RACE-A");
        UUID b = recordAndPost("1000.00", "UTR-RACE-B");

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> results = List.of(a, b).stream().map(payment -> pool.submit(() -> {
                start.await();
                try {
                    inTx(() -> service.allocate(payment,
                            new PaymentDtos.AllocateRequest(List.of(line(invoice, "1000.00")), null)));
                    return true;
                } catch (RuntimeException ex) {
                    return false;
                }
            })).toList();
            start.countDown();
            long succeeded = 0;
            for (Future<Boolean> result : results) {
                if (result.get(60, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(balance(invoice).outstandingBalance()).isEqualByComparingTo("0");
        assertThat(allocationRepository.findByInvoiceIdOrderByAllocatedAtAsc(invoice)).hasSize(1);
        assertThat(Objects.requireNonNull(receivableRepository.findByInvoiceId(invoice).orElseThrow().getOutstandingBalance()).signum())
                .isZero();
    }
}
