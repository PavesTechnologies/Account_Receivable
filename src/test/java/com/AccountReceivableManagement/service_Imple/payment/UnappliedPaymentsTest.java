package com.AccountReceivableManagement.service_Imple.payment;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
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
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailViews;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 7 unapplied payments across customers, through real Payment Tracking (H2, MySQL mode): customer-specific and
 * all-customer scope, paging, per-currency totals over the whole scope, the unchanged legacy list, and the
 * applicationState filter of the payment list.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:unapplied_payments;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class UnappliedPaymentsTest {

    private static final UUID ACME = UUID.randomUUID();
    private static final UUID GLOBEX = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.now();

    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private ReceivableRepository receivableRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentAllocationRepository allocationRepository;
    @Autowired private PaymentReversalRepository reversalRepository;
    @Autowired private PaymentEventRepository eventRepository;
    @Autowired private PaymentDocumentRepository documentRepository;
    @Autowired private PaymentConfirmationRepository confirmationRepository;
    @Autowired private IncomingEmailAttachmentRepository attachmentRepository;

    private TransactionTemplate tx;
    private PaymentService payments;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        ClientRepository clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            return Optional.of(Client.builder().clientId(id).clientName(id.equals(ACME) ? "Acme" : "Globex").build());
        });
        FinancialActionAuthorizer authorizer = mock(FinancialActionAuthorizer.class);
        Actor actor = new Actor(1L, "fe@example.com");
        when(authorizer.currentActor()).thenReturn(actor);
        when(authorizer.requirePermission(any())).thenReturn(actor);
        CurrencyMasterRepository currencies = mock(CurrencyMasterRepository.class);
        when(currencies.findByCurrencyCodeIgnoreCase(anyString()))
                .thenAnswer(inv -> Optional.of(CurrencyMaster.builder().currencyCode(inv.getArgument(0)).build()));
        payments = new PaymentService(paymentRepository, allocationRepository, reversalRepository, eventRepository,
                documentRepository, receivableRepository, confirmationRepository, invoiceRepository, clients, currencies,
                authorizer, new PaymentProperties(), new ImapProperties(),
                new IncomingEmailViews(invoiceRepository, attachmentRepository));
    }

    @AfterEach
    void tearDown() {
        tx.executeWithoutResult(s -> {
            eventRepository.deleteAll();
            allocationRepository.deleteAll();
            reversalRepository.deleteAll();
            paymentRepository.deleteAll();
            receivableRepository.deleteAll();
            invoiceRepository.deleteAll();
        });
    }

    private UUID invoice(UUID client, String number, String amount, String currency) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber(number).clientId(client)
                    .clientName("x").projectId(1L).billingPeriodStart(TODAY.minusDays(60))
                    .billingPeriodEnd(TODAY.minusDays(31)).currencyCode(currency).subtotal(new BigDecimal(amount))
                    .totalTaxAmount(BigDecimal.ZERO).grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(TODAY.minusDays(30)).dueDate(TODAY).generatedAt(LocalDateTime.now())
                    .status(InvoiceStatus.SENT).build());
            receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number).clientId(client)
                    .clientName("x").projectId(1L).currencyCode(currency).invoiceDate(invoice.getInvoiceDate())
                    .dueDate(invoice.getDueDate()).invoiceAmount(new BigDecimal(amount))
                    .outstandingBalance(new BigDecimal(amount)).status(ReceivableStatus.OUTSTANDING).build());
            return invoice.getInvoiceId();
        });
    }

    /** Records and posts a payment dated {@code daysAgo} days ago, applying {@code applied} to {@code invoice}. */
    private UUID payment(UUID client, String amount, String currency, int daysAgo, UUID invoice, String applied) {
        UUID id = tx.execute(s -> payments.create(new PaymentDtos.PaymentRequest(client, new BigDecimal(amount), currency,
                TODAY.minusDays(daysAgo), null, PaymentMethod.BANK_TRANSFER, null, "UTR-" + UUID.randomUUID(), null,
                null, null, null))).payment().paymentId();
        tx.execute(s -> payments.post(id, invoice == null ? null : new PaymentDtos.PostRequest(
                List.of(new PaymentDtos.AllocationLine(invoice, new BigDecimal(applied))), null)));
        return id;
    }

    private UUID draft(UUID client, String amount) {
        return tx.execute(s -> payments.create(new PaymentDtos.PaymentRequest(client, new BigDecimal(amount), "INR",
                TODAY, null, PaymentMethod.BANK_TRANSFER, null, "UTR-D", null, null, null, null))).payment().paymentId();
    }

    private List<PaymentDtos.PaymentSummary> list(PaymentStatus status, UUID client,
                                                  PaymentDtos.ApplicationState state, int limit) {
        return tx.execute(s -> payments.list(status, client, state, limit));
    }

    private PaymentDtos.UnappliedPayments page(UUID client, int page, int size) {
        return tx.execute(s -> payments.unappliedPayments(client, page, size));
    }

    @Test
    void allCustomers_customerScope_currencyTotals_andPaging() {
        UUID acmeInr = invoice(ACME, "A-1", "1000.00", "INR");
        UUID acmeUsd = invoice(ACME, "A-2", "500.00", "USD");
        UUID a1 = payment(ACME, "300.00", "INR", 10, null, null);                 // 300 unapplied
        UUID a2 = payment(ACME, "800.00", "INR", 8, acmeInr, "500.00");          // 300 unapplied
        payment(ACME, "200.00", "INR", 6, acmeInr, "200.00");                   // fully applied: excluded
        UUID a3 = payment(ACME, "150.00", "USD", 4, acmeUsd, "100.00");         // 50 USD unapplied
        UUID g1 = payment(GLOBEX, "75.00", "INR", 2, null, null);               // 75 unapplied
        draft(GLOBEX, "999.00");                                                // not posted: excluded

        PaymentDtos.UnappliedPayments all = page(null, 0, 20);
        assertThat(all.payments().getContent()).extracting(PaymentDtos.PaymentSummary::paymentId)
                .as("oldest payment first").containsExactly(a1, a2, a3, g1);
        assertThat(all.payments().getTotalElements()).isEqualTo(4);
        assertThat(all.totalsByCurrency()).extracting(PaymentDtos.UnappliedCurrencyTotal::currency)
                .containsExactly("INR", "USD");
        assertThat(all.totalsByCurrency().get(0).unappliedAmount()).isEqualByComparingTo("675.00");
        assertThat(all.totalsByCurrency().get(0).paymentCount()).isEqualTo(3);
        assertThat(all.totalsByCurrency().get(1).unappliedAmount()).isEqualByComparingTo("50.00");

        PaymentDtos.UnappliedPayments acme = page(ACME, 0, 20);
        assertThat(acme.payments().getContent()).extracting(PaymentDtos.PaymentSummary::paymentId)
                .containsExactly(a1, a2, a3);
        assertThat(acme.totalsByCurrency().get(0).unappliedAmount()).isEqualByComparingTo("600.00");

        // Paging: the totals always cover the whole scope, not the page.
        PaymentDtos.UnappliedPayments second = page(null, 1, 3);
        assertThat(second.payments().getContent()).extracting(PaymentDtos.PaymentSummary::paymentId).containsExactly(g1);
        assertThat(second.payments().getTotalPages()).isEqualTo(2);
        assertThat(second.payments().isLast()).isTrue();
        assertThat(second.totalsByCurrency()).isEqualTo(all.totalsByCurrency());
        assertThat(page(null, 5, 3).payments().getContent()).as("beyond the last page").isEmpty();
        assertThatThrownBy(() -> page(null, 0, 201)).hasMessageContaining("size");
        assertThatThrownBy(() -> page(null, -1, 20)).hasMessageContaining("page");

        // The legacy customer list returns the same payments and amounts.
        List<PaymentDtos.PaymentSummary> legacy = tx.execute(s -> payments.unapplied(ACME));
        assertThat(legacy).extracting(PaymentDtos.PaymentSummary::paymentId).containsExactlyInAnyOrder(a1, a2, a3);
        assertThat(legacy).extracting(PaymentDtos.PaymentSummary::unappliedAmount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactlyInAnyOrderElementsOf(acme.payments().getContent().stream()
                        .map(PaymentDtos.PaymentSummary::unappliedAmount).toList());
    }

    @Test
    void emptyScope_returnsAnEmptyPage_andNoTotals() {
        payment(ACME, "100.00", "INR", 1, invoice(ACME, "E-1", "100.00", "INR"), "100.00");
        PaymentDtos.UnappliedPayments none = page(null, 0, 20);
        assertThat(none.payments().getContent()).isEmpty();
        assertThat(none.payments().getTotalElements()).isZero();
        assertThat(none.totalsByCurrency()).isEmpty();
        assertThat(page(UUID.randomUUID(), 0, 20).payments().getContent()).isEmpty();
    }

    @Test
    void reversedPayments_andUnallocation_followTheSameRuleAsPaymentTracking() {
        UUID inv = invoice(ACME, "R-1", "1000.00", "INR");
        UUID reversed = payment(ACME, "400.00", "INR", 5, null, null);
        tx.execute(s -> payments.requestReversal(reversed, "Bounced"));
        UUID partly = payment(ACME, "500.00", "INR", 3, inv, "500.00");
        UUID allocation = allocationRepository.findByPaymentIdOrderByAllocatedAtAsc(partly).get(0).getPaymentAllocationId();
        tx.execute(s -> payments.unallocate(partly, allocation, "Wrong invoice"));

        PaymentDtos.UnappliedPayments all = page(null, 0, 20);
        assertThat(all.payments().getContent()).extracting(PaymentDtos.PaymentSummary::paymentId).containsExactly(partly);
        assertThat(all.totalsByCurrency().get(0).unappliedAmount()).isEqualByComparingTo("500.00");
    }

    @Test
    void paymentList_filtersByApplicationState_afterTheFilterLimit() {
        UUID inv = invoice(ACME, "S-1", "1000.00", "INR");
        UUID unapplied = payment(ACME, "100.00", "INR", 9, null, null);
        UUID partial = payment(ACME, "300.00", "INR", 8, inv, "100.00");
        UUID full = payment(ACME, "200.00", "INR", 7, inv, "200.00");
        draft(ACME, "50.00");

        assertThat(list(null, null, PaymentDtos.ApplicationState.UNAPPLIED, 50))
                .extracting(PaymentDtos.PaymentSummary::paymentId).containsExactly(unapplied);
        assertThat(list(PaymentStatus.POSTED, ACME, PaymentDtos.ApplicationState.PARTIALLY_APPLIED, 50))
                .extracting(PaymentDtos.PaymentSummary::paymentId).containsExactly(partial);
        assertThat(list(null, null, PaymentDtos.ApplicationState.FULLY_APPLIED, 1))
                .extracting(PaymentDtos.PaymentSummary::paymentId).containsExactly(full);
        assertThatThrownBy(() -> list(PaymentStatus.DRAFT, null,
                PaymentDtos.ApplicationState.UNAPPLIED, 50)).hasMessageContaining("POSTED");
        assertThat(list(null, ACME, null, 50)).as("unfiltered list unchanged").hasSize(4);
    }
}
