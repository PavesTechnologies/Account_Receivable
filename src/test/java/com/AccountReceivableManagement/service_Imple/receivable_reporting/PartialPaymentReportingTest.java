package com.AccountReceivableManagement.service_Imple.receivable_reporting;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.controller.receivable_reporting.ReceivableAgingController;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos.AgingInvoice;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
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
import com.AccountReceivableManagement.repo.receivable_reporting.ReceivableReportingRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailViews;
import com.AccountReceivableManagement.service_Imple.payment.PaymentService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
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
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 7 partial-payment reporting through controller, service and repository on a real (H2, MySQL mode) database,
 * with payments recorded through Payment Tracking: {@code paymentStatus=PARTIALLY_PAID} selects exactly the partly
 * paid invoices, their amounts agree with Payment Tracking's invoice balance and the customer ledger, and
 * {@code lastPaymentDate} is the latest payment date applied.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:partial_payments;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PartialPaymentReportingTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.now();

    @Autowired private EntityManager em;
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
    private ReceivableReportingService reporting;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        ClientRepository clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv ->
                Optional.of(Client.builder().clientId(inv.getArgument(0)).clientName("Acme").build()));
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
        ReceivableReportingRepository repository = new ReceivableReportingRepository();
        ReflectionTestUtils.setField(repository, "em", em);
        reporting = new ReceivableReportingService(repository, clients);
        // ObjectMapper as the application configures it: spring.jackson.serialization.write-dates-as-timestamps=false.
        mvc = MockMvcBuilders.standaloneSetup(new ReceivableAgingController(reporting))
                .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(
                        org.springframework.http.converter.json.Jackson2ObjectMapperBuilder.json()
                                .featuresToDisable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                                .build()))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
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
                    .clientName("Acme").projectId(1L).billingPeriodStart(TODAY.minusDays(60))
                    .billingPeriodEnd(TODAY.minusDays(31)).currencyCode(currency).subtotal(new BigDecimal(amount))
                    .totalTaxAmount(BigDecimal.ZERO).grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(TODAY.minusDays(30)).dueDate(TODAY.minusDays(1)).generatedAt(LocalDateTime.now())
                    .status(InvoiceStatus.SENT).build());
            receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number).clientId(client)
                    .clientName("Acme").projectId(1L).currencyCode(currency).invoiceDate(invoice.getInvoiceDate())
                    .dueDate(invoice.getDueDate()).invoiceAmount(new BigDecimal(amount))
                    .outstandingBalance(new BigDecimal(amount)).status(ReceivableStatus.OUTSTANDING).build());
            return invoice.getInvoiceId();
        });
    }

    private UUID pay(UUID client, UUID invoice, String amount, String currency, int daysAgo) {
        UUID id = tx.execute(s -> payments.create(new PaymentDtos.PaymentRequest(client, new BigDecimal(amount), currency,
                TODAY.minusDays(daysAgo), null, PaymentMethod.BANK_TRANSFER, null, "UTR-" + UUID.randomUUID(), null,
                null, null, null))).payment().paymentId();
        tx.execute(s -> payments.post(id, new PaymentDtos.PostRequest(
                List.of(new PaymentDtos.AllocationLine(invoice, new BigDecimal(amount))), null)));
        return id;
    }

    private List<AgingInvoice> partiallyPaid(UUID customer) {
        return tx.execute(s -> reporting.invoiceAging(reporting.filters(null, customer, null, null, null,
                "PARTIALLY_PAID", null, null, null, null), 0, 50, null, null)).page().getContent();
    }

    @Test
    void partiallyPaidFilter_selectsExactlyThePartlyPaidInvoices_withBalancesMatchingPaymentTrackingAndTheLedger()
            throws Exception {
        UUID p1 = invoice(CUSTOMER, "P-1", "1000.00", "INR");
        pay(CUSTOMER, p1, "300.00", "INR", 10);
        pay(CUSTOMER, p1, "200.00", "INR", 5);                    // 500 paid, last payment 5 days ago
        UUID p2 = invoice(CUSTOMER, "P-2", "400.00", "INR");
        pay(CUSTOMER, p2, "400.00", "INR", 3);                    // fully paid
        invoice(CUSTOMER, "P-3", "600.00", "INR");                // open
        UUID p4 = invoice(CUSTOMER, "P-4", "800.00", "INR");
        UUID undone = pay(CUSTOMER, p4, "100.00", "INR", 2);      // partly paid, then unallocated: open again
        UUID allocation = allocationRepository.findByPaymentIdOrderByAllocatedAtAsc(undone).get(0).getPaymentAllocationId();
        tx.execute(s -> payments.unallocate(undone, allocation, "Wrong invoice"));
        UUID p5 = invoice(CUSTOMER, "P-5", "50.00", "USD");
        pay(CUSTOMER, p5, "20.00", "USD", 1);
        UUID o1 = invoice(OTHER, "O-1", "300.00", "INR");
        pay(OTHER, o1, "50.00", "INR", 4);

        List<AgingInvoice> mine = partiallyPaid(CUSTOMER);
        assertThat(mine).extracting(AgingInvoice::invoiceNumber).containsExactlyInAnyOrder("P-1", "P-5");
        assertThat(partiallyPaid(null)).extracting(AgingInvoice::invoiceNumber)
                .containsExactlyInAnyOrder("P-1", "P-5", "O-1");

        AgingInvoice line = mine.stream().filter(l -> l.invoiceNumber().equals("P-1")).findFirst().orElseThrow();
        assertThat(line.invoiceAmount()).isEqualByComparingTo("1000.00");
        assertThat(line.allocatedAmount()).isEqualByComparingTo("500.00");
        assertThat(line.outstandingAmount()).isEqualByComparingTo("500.00");
        assertThat(line.lastPaymentDate()).isEqualTo(TODAY.minusDays(5));

        // Cross-check every partly paid invoice with Payment Tracking's invoice balance.
        for (AgingInvoice l : partiallyPaid(null)) {
            PaymentDtos.InvoiceBalance balance = tx.execute(s -> payments.invoiceBalance(l.invoiceId()));
            assertThat(balance.paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PARTIALLY_PAID);
            assertThat(balance.postedAllocatedAmount()).isEqualByComparingTo(l.allocatedAmount());
            assertThat(balance.outstandingBalance()).isEqualByComparingTo(l.outstandingAmount());
            assertThat(balance.invoiceAmount()).isEqualByComparingTo(l.invoiceAmount());
        }

        // Cross-check with the customer ledger: same partly paid count and INR outstanding.
        ReceivableReportingDtos.LedgerSummary ledger = tx.execute(s -> reporting.ledgerSummary(CUSTOMER));
        ReceivableReportingDtos.LedgerCurrencySummary inr = ledger.currencies().stream()
                .filter(c -> c.currency().equals("INR")).findFirst().orElseThrow();
        assertThat(inr.partiallyPaidInvoices()).isEqualTo(1);
        List<AgingInvoice> allInr = tx.execute(s -> reporting.invoiceAging(reporting.filters(null, CUSTOMER, "INR", null,
                null, null, null, null, null, null), 0, 50, null, null)).page().getContent();
        assertThat(allInr.stream().map(AgingInvoice::outstandingAmount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(inr.totalOutstanding());

        // Through the controller: the HTTP filter returns the same selection, with lastPaymentDate.
        mvc.perform(get("/api/v1/receivables/aging/invoices").param("customerId", CUSTOMER.toString())
                        .param("paymentStatus", "PARTIALLY_PAID"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page.totalElements").value(2))
                .andExpect(jsonPath("$.data.page.content[*].invoiceNumber").value(containsInAnyOrder("P-1", "P-5")))
                .andExpect(jsonPath("$.data.page.content[*].paymentStatus")
                        .value(containsInAnyOrder("PARTIALLY_PAID", "PARTIALLY_PAID")))
                .andExpect(jsonPath("$.data.page.content[?(@.invoiceNumber == 'P-1')].lastPaymentDate")
                        .value(org.hamcrest.Matchers.contains(TODAY.minusDays(5).toString())));
        mvc.perform(get("/api/v1/receivables/aging/invoices").param("paymentStatus", "HALF_PAID"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void openInvoices_haveNoLastPaymentDate_andAnUndoneAllocationDoesNotCount() {
        UUID open = invoice(CUSTOMER, "N-1", "100.00", "INR");
        UUID undone = pay(CUSTOMER, open, "40.00", "INR", 2);
        UUID allocation = allocationRepository.findByPaymentIdOrderByAllocatedAtAsc(undone).get(0).getPaymentAllocationId();
        tx.execute(s -> payments.unallocate(undone, allocation, "Wrong invoice"));

        AgingInvoice line = tx.execute(s -> reporting.invoiceAging(reporting.filters(null, CUSTOMER, null, null, null,
                "OPEN", null, null, null, null), 0, 50, null, null)).page().getContent().get(0);
        assertThat(line.paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.OPEN);
        assertThat(line.lastPaymentDate()).isNull();
    }
}
