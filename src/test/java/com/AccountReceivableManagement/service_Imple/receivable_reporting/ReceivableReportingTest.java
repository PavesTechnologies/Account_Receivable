package com.AccountReceivableManagement.service_Imple.receivable_reporting;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos.LedgerTransactionType;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.payment.Payment;
import com.AccountReceivableManagement.entity.payment.PaymentAllocation;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
 * Customer ledger and receivables aging against a real (H2, MySQL mode) database. Dispatch and allocation timestamps
 * are written explicitly, and the reporting clock is fixed (15 Jan 2027), so every boundary and historical case is
 * deterministic.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:receivable_reporting;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ReceivableReportingTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 1, 15);
    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final UUID EMPTY_CUSTOMER = UUID.randomUUID();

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
    private ClientRepository clients;
    private ReceivableReportingService service;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            return id.equals(CUSTOMER) || id.equals(EMPTY_CUSTOMER)
                    ? Optional.of(Client.builder().clientId(id).clientName("Acme Corp").email("ap@acme.example").build())
                    : Optional.empty();
        });
        ReceivableReportingRepository repository = new ReceivableReportingRepository();
        ReflectionTestUtils.setField(repository, "em", em);
        service = new ReceivableReportingService(repository, clients,
                Clock.fixed(TODAY.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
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

    // ================================================================ fixtures

    /** A sent invoice whose receivable was created (dispatched) at {@code dispatchedAt}. */
    private Receivable invoice(UUID customer, String number, String amount, String currency, LocalDate dueDate,
                               LocalDateTime dispatchedAt) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber(number).clientId(customer)
                    .clientName("Acme Corp").projectId(1L).billingPeriodStart(LocalDate.of(2026, 10, 1))
                    .billingPeriodEnd(LocalDate.of(2026, 10, 31)).currencyCode(currency)
                    .subtotal(new BigDecimal(amount)).totalTaxAmount(BigDecimal.ZERO).grandTotal(new BigDecimal(amount))
                    .taxCalculationId(UUID.randomUUID()).invoiceDate(dispatchedAt.toLocalDate()).dueDate(dueDate)
                    .gstinOrTaxId("29ABCDE1234F1Z5").generatedAt(dispatchedAt).status(InvoiceStatus.SENT).build());
            Receivable receivable = receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number)
                    .clientId(customer).clientName("Acme Corp").projectId(1L).currencyCode(currency)
                    .invoiceDate(dispatchedAt.toLocalDate()).dueDate(dueDate).invoiceAmount(new BigDecimal(amount))
                    .outstandingBalance(new BigDecimal(amount)).status(ReceivableStatus.OUTSTANDING).build());
            em.createQuery("update Receivable r set r.createdAt = :at where r.receivableId = :id")
                    .setParameter("at", dispatchedAt).setParameter("id", receivable.getReceivableId()).executeUpdate();
            return receivable;
        });
    }

    private Payment posted(UUID customer, String amount, String currency, String reference) {
        return tx.execute(s -> paymentRepository.save(Payment.builder().clientId(customer).clientName("Acme Corp")
                .paymentDate(TODAY.minusDays(40)).amount(new BigDecimal(amount)).currencyCode(currency)
                .paymentMethod(PaymentMethod.BANK_TRANSFER).transactionReference(reference)
                .status(PaymentStatus.POSTED).postedAt(TODAY.minusDays(40).atStartOfDay()).build()));
    }

    /** An allocation made at {@code at}; when {@code undoneAt} is set it was unallocated (or reversed) then. */
    private void allocation(Payment payment, Receivable receivable, String amount, LocalDateTime at,
                            PaymentAllocationStatus status, LocalDateTime undoneAt) {
        tx.executeWithoutResult(s -> allocationRepository.save(PaymentAllocation.builder()
                .paymentId(payment.getPaymentId()).invoiceId(receivable.getInvoice().getInvoiceId())
                .receivableId(receivable.getReceivableId()).invoiceNumber(receivable.getInvoiceNumber())
                .amount(new BigDecimal(amount)).status(status).allocatedBy("fe@example.com").allocatedAt(at)
                .unallocatedAt(undoneAt).unallocatedBy(undoneAt != null ? "fe@example.com" : null)
                .unallocationReason(undoneAt != null ? "Wrong invoice" : null).build()));
    }

    private ReceivableReportingService.AgingFilters asOf(LocalDate date) {
        return service.filters(date, null, null, null, null, null, null, null, null, null);
    }

    // ================================================================ aging

    @Test
    void mandatoryExample_partiallyPaidUsdInvoice_31DaysOverdue() {
        Receivable r = invoice(CUSTOMER, "INV-USD-1", "20631.90", "USD", LocalDate.of(2026, 12, 15),
                LocalDateTime.of(2026, 11, 15, 10, 0));
        allocation(posted(CUSTOMER, "10000.00", "USD", "UTR1"), r, "10000.00",
                LocalDateTime.of(2026, 12, 1, 9, 0), PaymentAllocationStatus.ACTIVE, null);

        ReceivableReportingDtos.AgingInvoice line = service.invoiceAging(asOf(TODAY), 0, 20, null, null)
                .page().getContent().get(0);

        assertThat(line.outstandingAmount()).isEqualByComparingTo("10631.90");
        assertThat(line.allocatedAmount()).isEqualByComparingTo("10000.00");
        assertThat(line.daysOverdue()).isEqualTo(31);
        assertThat(line.agingBucket()).isEqualTo(ReceivableAging.Bucket.DAYS_31_TO_60);
        assertThat(line.paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PARTIALLY_PAID);
        assertThat(service.agingSummary(asOf(TODAY)).totalsByCurrency()).singleElement().satisfies(t -> {
            assertThat(t.currency()).isEqualTo("USD");
            assertThat(t.days31To60()).isEqualByComparingTo("10631.90");
            assertThat(t.totalOverdue()).isEqualByComparingTo("10631.90");
        });
    }

    @Test
    void buckets_excludeSettledInvoices_andKeepCurrenciesApart() {
        LocalDateTime sent = LocalDateTime.of(2026, 9, 1, 10, 0);
        invoice(CUSTOMER, "INV-NOTDUE", "100.00", "INR", TODAY, sent);                  // due today: not due
        invoice(CUSTOMER, "INV-1D", "200.00", "INR", TODAY.minusDays(1), sent);         // 1 day
        invoice(CUSTOMER, "INV-91D", "300.00", "INR", TODAY.minusDays(91), sent);       // 91 days
        invoice(OTHER, "INV-USD", "50.00", "USD", TODAY.minusDays(61), sent);           // 61 days, USD
        Receivable paid = invoice(CUSTOMER, "INV-PAID", "400.00", "INR", TODAY.minusDays(45), sent);
        allocation(posted(CUSTOMER, "400.00", "INR", "UTR-PAID"), paid, "400.00", sent.plusDays(1),
                PaymentAllocationStatus.ACTIVE, null);

        List<ReceivableReportingDtos.BucketTotals> totals = service.agingSummary(asOf(TODAY)).totalsByCurrency();

        assertThat(totals).extracting(ReceivableReportingDtos.BucketTotals::currency).containsExactly("INR", "USD");
        ReceivableReportingDtos.BucketTotals inr = totals.get(0);
        assertThat(inr.totalOutstanding()).isEqualByComparingTo("600.00");
        assertThat(inr.notDue()).isEqualByComparingTo("100.00");
        assertThat(inr.days1To30()).isEqualByComparingTo("200.00");
        assertThat(inr.daysAbove90()).isEqualByComparingTo("300.00");
        assertThat(inr.overdueInvoiceCount()).isEqualTo(2);
        assertThat(inr.invoiceCount()).as("the settled invoice is not aged").isEqualTo(3);
        assertThat(totals.get(1).days61To90()).isEqualByComparingTo("50.00");

        // Filters and pagination: totals cover all matches, not only the page.
        ReceivableReportingDtos.AgingPage<ReceivableReportingDtos.AgingInvoice> page = service.invoiceAging(
                service.filters(TODAY, null, "INR", null, null, null, null, null, null, null), 0, 1, "daysOverdue", "DESC");
        assertThat(page.page().getTotalElements()).isEqualTo(3);
        assertThat(page.page().getContent()).extracting(ReceivableReportingDtos.AgingInvoice::invoiceNumber)
                .containsExactly("INV-91D");
        assertThat(page.totalsByCurrency().get(0).totalOutstanding()).isEqualByComparingTo("600.00");
        assertThat(service.invoiceAging(service.filters(TODAY, null, null, null, null, null, "DAYS_ABOVE_90",
                null, null, null), 0, 20, null, null).page().getContent())
                .extracting(ReceivableReportingDtos.AgingInvoice::invoiceNumber).containsExactly("INV-91D");
        assertThat(service.overdue(asOf(TODAY), 0, 20, null, null).page().getContent())
                .extracting(ReceivableReportingDtos.AgingInvoice::invoiceNumber)
                .containsExactly("INV-91D", "INV-USD", "INV-1D");
    }

    @Test
    void customerAging_groupsPerCustomerAndCurrency_withOldestAndMaxOverdue() {
        LocalDateTime sent = LocalDateTime.of(2026, 9, 1, 10, 0);
        invoice(CUSTOMER, "A1", "100.00", "INR", TODAY.minusDays(10), sent);
        invoice(CUSTOMER, "A2", "100.00", "INR", TODAY.minusDays(70), sent);
        invoice(CUSTOMER, "A3", "7.50", "USD", TODAY.plusDays(5), sent);

        List<ReceivableReportingDtos.CustomerAging> rows = service.customerAging(asOf(TODAY), 0, 20, null, null)
                .page().getContent();

        assertThat(rows).hasSize(2);
        ReceivableReportingDtos.CustomerAging inr = rows.stream().filter(c -> c.currency().equals("INR")).findFirst().orElseThrow();
        assertThat(inr.totalOutstanding()).isEqualByComparingTo("200.00");
        assertThat(inr.days1To30()).isEqualByComparingTo("100.00");
        assertThat(inr.days61To90()).isEqualByComparingTo("100.00");
        assertThat(inr.overdueInvoiceCount()).isEqualTo(2);
        assertThat(inr.oldestOverdueDueDate()).isEqualTo(TODAY.minusDays(70));
        assertThat(inr.maxDaysOverdue()).isEqualTo(70);
    }

    @Test
    void historicalAsOfDate_reconstructsDispatchAllocationUnallocationAndReversal() {
        Receivable r = invoice(CUSTOMER, "INV-H", "1000.00", "INR", LocalDate.of(2026, 10, 31),
                LocalDateTime.of(2026, 10, 1, 10, 0));
        Payment p = posted(CUSTOMER, "1000.00", "INR", "UTR-H");
        // 400 applied on 5 Nov, undone on 20 Nov; 600 applied on 10 Nov, reversed on 1 Dec.
        allocation(p, r, "400.00", LocalDateTime.of(2026, 11, 5, 10, 0), PaymentAllocationStatus.UNALLOCATED,
                LocalDateTime.of(2026, 11, 20, 10, 0));
        allocation(p, r, "600.00", LocalDateTime.of(2026, 11, 10, 10, 0), PaymentAllocationStatus.REVERSED,
                LocalDateTime.of(2026, 12, 1, 10, 0));
        invoice(CUSTOMER, "INV-LATER", "50.00", "INR", LocalDate.of(2027, 1, 30), LocalDateTime.of(2026, 12, 20, 10, 0));

        assertThat(outstandingOn(LocalDate.of(2026, 9, 30), "INV-H")).as("not yet dispatched").isNull();
        assertThat(outstandingOn(LocalDate.of(2026, 11, 4), "INV-H")).isEqualByComparingTo("1000.00");
        assertThat(outstandingOn(LocalDate.of(2026, 11, 12), "INV-H")).isEqualByComparingTo("0.00");
        assertThat(outstandingOn(LocalDate.of(2026, 11, 25), "INV-H")).as("400 undone on 20 Nov").isEqualByComparingTo("400.00");
        assertThat(outstandingOn(LocalDate.of(2026, 12, 5), "INV-H")).isEqualByComparingTo("1000.00");
        assertThat(outstandingOn(LocalDate.of(2026, 12, 5), "INV-LATER")).as("dispatched after the date").isNull();

        ReceivableReportingDtos.AgingInvoice nov25 = service.invoiceAging(asOf(LocalDate.of(2026, 11, 25)), 0, 20, null, null)
                .page().getContent().get(0);
        assertThat(nov25.daysOverdue()).isEqualTo(25);
        assertThat(nov25.agingBucket()).isEqualTo(ReceivableAging.Bucket.DAYS_1_TO_30);
    }

    private BigDecimal outstandingOn(LocalDate date, String invoiceNumber) {
        // valued(): every receivable that existed on the date, settled (zero) ones included.
        return service.valued(asOf(date)).stream()
                .filter(l -> l.invoiceNumber().equals(invoiceNumber))
                .map(ReceivableReportingDtos.AgingInvoice::outstandingAmount).findFirst().orElse(null);
    }

    // ================================================================ ledger

    @Test
    void ledger_isChronological_withRunningBalance_andNeverCountsAPaymentTwice() {
        Receivable a = invoice(CUSTOMER, "L-1", "1800.00", "INR", TODAY.plusDays(10), LocalDateTime.of(2026, 12, 1, 9, 0));
        Receivable b = invoice(CUSTOMER, "L-2", "1200.00", "INR", TODAY.plusDays(10), LocalDateTime.of(2026, 12, 2, 9, 0));
        Payment split = posted(CUSTOMER, "3000.00", "INR", "UTR-SPLIT");
        allocation(split, a, "1800.00", LocalDateTime.of(2026, 12, 10, 9, 0), PaymentAllocationStatus.ACTIVE, null);
        // One minute later: allocations sharing a timestamp are tie-broken by id, which is random in a test.
        allocation(split, b, "1200.00", LocalDateTime.of(2026, 12, 10, 9, 1), PaymentAllocationStatus.ACTIVE, null);
        Payment wrong = posted(CUSTOMER, "500.00", "INR", "UTR-WRONG");
        allocation(wrong, b, "500.00", LocalDateTime.of(2026, 12, 3, 9, 0), PaymentAllocationStatus.UNALLOCATED,
                LocalDateTime.of(2026, 12, 4, 9, 0));

        List<ReceivableReportingDtos.LedgerEntry> entries = service.ledger(CUSTOMER, null, null, null, null, null, null,
                0, 50, null, null).transactions().getContent();

        assertThat(entries).extracting(ReceivableReportingDtos.LedgerEntry::transactionType).containsExactly(
                LedgerTransactionType.INVOICE_GENERATED, LedgerTransactionType.INVOICE_GENERATED,
                LedgerTransactionType.PAYMENT_ALLOCATED, LedgerTransactionType.PAYMENT_UNALLOCATED,
                LedgerTransactionType.PAYMENT_ALLOCATED, LedgerTransactionType.PAYMENT_ALLOCATED);
        assertThat(entries).extracting(ReceivableReportingDtos.LedgerEntry::runningBalance).usingElementComparator(
                BigDecimal::compareTo).containsExactly(new BigDecimal("1800"), new BigDecimal("3000"),
                new BigDecimal("2500"), new BigDecimal("3000"), new BigDecimal("1200"), new BigDecimal("0"));
        BigDecimal credits = entries.stream().map(ReceivableReportingDtos.LedgerEntry::credit)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(credits).as("the 3000 payment is credited once, split by invoice").isEqualByComparingTo("3500.00");
        assertThat(entries.get(3).relatedTransactionId()).isEqualTo(entries.get(2).transactionId());
        assertThat(entries.get(4).paymentReference()).isEqualTo("UTR-SPLIT");

        // Date filter with opening balance, descending order, pagination, reference filter.
        ReceivableReportingDtos.LedgerPage filtered = service.ledger(CUSTOMER, LocalDate.of(2026, 12, 4), null, null,
                null, null, null, 0, 2, null, "DESC");
        assertThat(filtered.openingBalanceByCurrency().get("INR")).isEqualByComparingTo("2500.00");
        assertThat(filtered.transactions().getTotalElements()).isEqualTo(3);
        assertThat(filtered.transactions().getContent().get(0).transactionDate())
                .isEqualTo(LocalDateTime.of(2026, 12, 10, 9, 1));
        assertThat(service.ledger(CUSTOMER, null, null, "PAYMENT_ALLOCATED", null, null, "split", 0, 50, null, null)
                .transactions().getContent()).hasSize(2);
    }

    @Test
    void ledgerSummary_perCurrency_withUnappliedCashSeparate() {
        Receivable paid = invoice(CUSTOMER, "S-1", "1000.00", "INR", TODAY.minusDays(5), LocalDateTime.of(2026, 12, 1, 9, 0));
        invoice(CUSTOMER, "S-2", "500.00", "INR", TODAY.minusDays(5), LocalDateTime.of(2026, 12, 2, 9, 0));
        Receivable usd = invoice(CUSTOMER, "S-3", "300.00", "USD", TODAY.plusDays(5), LocalDateTime.of(2026, 12, 3, 9, 0));
        allocation(posted(CUSTOMER, "1200.00", "INR", "U1"), paid, "1000.00", LocalDateTime.of(2026, 12, 5, 9, 0),
                PaymentAllocationStatus.ACTIVE, null);
        allocation(posted(CUSTOMER, "100.00", "USD", "U2"), usd, "100.00", LocalDateTime.of(2026, 12, 6, 9, 0),
                PaymentAllocationStatus.ACTIVE, null);
        posted(CUSTOMER, "999.00", "INR", "U3"); // posted, nothing allocated: unapplied
        tx.executeWithoutResult(s -> paymentRepository.save(Payment.builder().clientId(CUSTOMER)
                .paymentDate(TODAY.minusDays(1)).amount(new BigDecimal("777.00")).currencyCode("INR")
                .paymentMethod(PaymentMethod.CASH).status(PaymentStatus.DRAFT).build()));

        ReceivableReportingDtos.LedgerSummary summary = service.ledgerSummary(CUSTOMER);

        assertThat(summary.customerName()).isEqualTo("Acme Corp");
        assertThat(summary.customerGstin()).isEqualTo("29ABCDE1234F1Z5");
        ReceivableReportingDtos.LedgerCurrencySummary inr = summary.currencies().stream()
                .filter(c -> c.currency().equals("INR")).findFirst().orElseThrow();
        assertThat(inr.totalInvoiced()).isEqualByComparingTo("1500.00");
        assertThat(inr.totalPostedAllocated()).isEqualByComparingTo("1000.00");
        assertThat(inr.totalOutstanding()).isEqualByComparingTo("500.00");
        assertThat(inr.totalUnappliedCash()).as("200 left of 1200 + the posted 999; the draft is ignored")
                .isEqualByComparingTo("1199.00");
        assertThat(inr.fullyPaidInvoices()).isEqualTo(1);
        assertThat(inr.openInvoices()).isEqualTo(1);
        assertThat(inr.overdueInvoices()).isEqualTo(1);
        ReceivableReportingDtos.LedgerCurrencySummary usdSummary = summary.currencies().stream()
                .filter(c -> c.currency().equals("USD")).findFirst().orElseThrow();
        assertThat(usdSummary.partiallyPaidInvoices()).isEqualTo(1);
        assertThat(usdSummary.totalOutstanding()).isEqualByComparingTo("200.00");
    }

    @Test
    void customerWithoutInvoices_isEmpty_andUnknownCustomer_isNotFound() {
        assertThat(service.ledger(EMPTY_CUSTOMER, null, null, null, null, null, null, 0, 20, null, null)
                .transactions().getContent()).isEmpty();
        assertThat(service.ledgerSummary(EMPTY_CUSTOMER).currencies()).isEmpty();
        assertThatThrownBy(() -> service.ledgerSummary(UUID.randomUUID()))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class);
    }

    @Test
    void parameterValidation() {
        assertThatThrownBy(() -> service.filters(TODAY.plusDays(1), null, null, null, null, null, null, null, null, null))
                .hasMessageContaining("future");
        assertThatThrownBy(() -> service.filters(null, null, null, null, null, null, null,
                TODAY, TODAY.minusDays(1), null)).hasMessageContaining("fromDate");
        assertThatThrownBy(() -> service.filters(null, null, null, null, "PAID_IN_FULL", null, null, null, null, null))
                .hasMessageContaining("invoiceStatus");
        assertThatThrownBy(() -> service.invoiceAging(asOf(TODAY), 0, 500, null, null)).hasMessageContaining("size");
        assertThatThrownBy(() -> service.invoiceAging(asOf(TODAY), 0, 20, "amountx", null)).hasMessageContaining("sortBy");
        assertThatThrownBy(() -> service.invoiceAging(asOf(TODAY), 0, 20, null, "UP")).hasMessageContaining("sortDirection");
    }

    // ================================================================ consistency with Payment Tracking

    @Test
    void currentAging_matchesTheBalancesMaintainedByPaymentTracking() {
        Actor fe = new Actor(1L, "fe@example.com");
        FinancialActionAuthorizer authorizer = mock(FinancialActionAuthorizer.class);
        when(authorizer.requirePermission(any())).thenReturn(fe);
        when(authorizer.currentActor()).thenReturn(fe);
        CurrencyMasterRepository currencies = mock(CurrencyMasterRepository.class);
        when(currencies.findByCurrencyCodeIgnoreCase(anyString()))
                .thenReturn(Optional.of(CurrencyMaster.builder().currencyCode("INR").build()));
        org.mockito.Mockito.doAnswer(inv -> Optional.of(
                Client.builder().clientId(inv.getArgument(0)).clientName("Acme Corp").build()))
                .when(clients).findById(any());
        PaymentService payments = new PaymentService(paymentRepository, allocationRepository, reversalRepository,
                eventRepository, documentRepository, receivableRepository, confirmationRepository, invoiceRepository,
                clients, currencies, authorizer, new PaymentProperties(), new ImapProperties(),
                new IncomingEmailViews(invoiceRepository, attachmentRepository));
        ReceivableReportingRepository repository = new ReceivableReportingRepository();
        ReflectionTestUtils.setField(repository, "em", em);
        ReceivableReportingService realTime = new ReceivableReportingService(repository, clients, Clock.systemDefaultZone());

        LocalDateTime now = LocalDateTime.now().minusHours(1);
        Receivable one = invoice(CUSTOMER, "C-1", "1000.00", "INR", LocalDate.now().minusDays(3), now);
        Receivable two = invoice(CUSTOMER, "C-2", "800.00", "INR", LocalDate.now().plusDays(3), now);
        UUID payment = tx.execute(s -> payments.create(new PaymentDtos.PaymentRequest(CUSTOMER, new BigDecimal("900.00"),
                "INR", LocalDate.now(), null, PaymentMethod.BANK_TRANSFER, null, "UTR-C", null, null, null, null)))
                .payment().paymentId();
        tx.execute(s -> payments.post(payment, new PaymentDtos.PostRequest(List.of(
                new PaymentDtos.AllocationLine(one.getInvoice().getInvoiceId(), new BigDecimal("600.00")),
                new PaymentDtos.AllocationLine(two.getInvoice().getInvoiceId(), new BigDecimal("300.00"))), null)));
        UUID undo = allocationRepository.findByPaymentIdOrderByAllocatedAtAsc(payment).stream()
                .filter(a -> a.getReceivableId().equals(two.getReceivableId())).findFirst().orElseThrow()
                .getPaymentAllocationId();
        tx.execute(s -> payments.unallocate(payment, undo, "Wrong invoice"));

        List<ReceivableReportingDtos.AgingInvoice> lines = realTime.invoiceAging(
                realTime.filters(null, CUSTOMER, null, null, null, null, null, null, null, null), 0, 20, null, null)
                .page().getContent();
        for (ReceivableReportingDtos.AgingInvoice line : lines) {
            BigDecimal stored = receivableRepository.findByInvoiceId(line.invoiceId()).orElseThrow().getOutstandingBalance();
            assertThat(line.outstandingAmount()).as(line.invoiceNumber()).isEqualByComparingTo(stored);
        }
        assertThat(lines).extracting(ReceivableReportingDtos.AgingInvoice::outstandingAmount)
                .usingElementComparator(BigDecimal::compareTo).containsExactlyInAnyOrder(new BigDecimal("400"), new BigDecimal("800"));
        BigDecimal customerTotal = realTime.customerAging(realTime.filters(null, CUSTOMER, null, null, null, null, null,
                null, null, null), 0, 20, null, null).page().getContent().get(0).totalOutstanding();
        assertThat(customerTotal).isEqualByComparingTo("1200.00");
    }

    /**
     * Financial consistency audit (Payment Tracking vs invoice payment status vs Customer Ledger vs Aging), replayed
     * through the real Payment Tracking service. A FULLY_APPLIED payment describes the payment, not every invoice of
     * the customer; a cent-level remainder is a real PARTIALLY_PAID balance (no tolerance); a fully settled customer
     * stays in the ledger but not in the default aging; a reversal reopens the invoice without a double credit.
     */
    @Test
    void consistencyAudit_paymentApplicationVsInvoiceSettlement_ledgerVsAging() {
        PaymentService payments = realPaymentService();
        ReceivableReportingRepository repository = new ReceivableReportingRepository();
        ReflectionTestUtils.setField(repository, "em", em);
        ReceivableReportingService realTime = new ReceivableReportingService(repository, clients, Clock.systemDefaultZone());

        LocalDateTime sent = LocalDateTime.now().minusHours(2);
        LocalDate due = LocalDate.now().plusDays(30);
        // Customer with two invoices of the same amount and one invoice with a cent-level total.
        Receivable allocatedTo = invoice(CUSTOMER, "INV-A-F427F6", "5310.00", "USD", due, sent);
        Receivable sameAmountUnpaid = invoice(CUSTOMER, "INV-A-829F42", "5310.00", "USD", due, sent);
        Receivable centRemainder = invoice(CUSTOMER, "INV-A-E1BEE6", "21319.63", "USD", due, sent);
        // A different customer whose only invoice is fully paid.
        Receivable settledElsewhere = invoice(OTHER, "INV-B-1", "5310.00", "USD", due, sent);

        UUID p1 = postAndAllocate(payments, CUSTOMER, "5310.00", "UTR-AUDIT-1", allocatedTo, "5310.00");
        UUID p2 = postAndAllocate(payments, CUSTOMER, "21319.00", "UTR-AUDIT-2", centRemainder, "21319.00");
        UUID p3 = postAndAllocate(payments, OTHER, "5310.00", "UTR-AUDIT-3", settledElsewhere, "5310.00");

        // Payment level: every payment is FULLY_APPLIED with nothing unapplied.
        for (UUID p : List.of(p1, p2, p3)) {
            PaymentDtos.PaymentSummary s = payments.detail(p).payment();
            assertThat(s.status()).isEqualTo(PaymentStatus.POSTED);
            assertThat(s.applicationState()).isEqualTo(PaymentDtos.ApplicationState.FULLY_APPLIED);
            assertThat(s.unappliedAmount()).isEqualByComparingTo("0.00");
        }

        // Invoice level: only the invoice actually allocated is PAID; the same-amount invoice stays OPEN.
        assertThat(payments.invoiceBalance(allocatedTo.getInvoice().getInvoiceId()).paymentStatus())
                .isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);
        assertThat(payments.invoiceBalance(sameAmountUnpaid.getInvoice().getInvoiceId()).paymentStatus())
                .isEqualTo(PaymentDtos.InvoicePaymentStatus.OPEN);
        PaymentDtos.InvoiceBalance cents = payments.invoiceBalance(centRemainder.getInvoice().getInvoiceId());
        assertThat(cents.paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PARTIALLY_PAID);
        assertThat(cents.outstandingBalance()).isEqualByComparingTo("0.63");

        // Aging agrees with the stored balances, excludes the PAID invoice and keeps the 0.63 remainder.
        ReceivableReportingService.AgingFilters today = realTime.filters(null, null, null, null, null, null, null,
                null, null, null);
        List<ReceivableReportingDtos.AgingInvoice> lines = realTime.invoiceAging(today, 0, 50, null, null)
                .page().getContent();
        assertThat(lines).extracting(ReceivableReportingDtos.AgingInvoice::invoiceNumber)
                .containsExactlyInAnyOrder("INV-A-829F42", "INV-A-E1BEE6");
        for (ReceivableReportingDtos.AgingInvoice line : lines) {
            Receivable stored = receivableRepository.findByInvoiceId(line.invoiceId()).orElseThrow();
            assertThat(line.outstandingAmount()).as(line.invoiceNumber()).isEqualByComparingTo(stored.getOutstandingBalance());
            assertThat(line.paymentStatus()).as(line.invoiceNumber())
                    .isEqualTo(payments.invoiceBalance(line.invoiceId()).paymentStatus());
        }

        // Customer aging: the customer total equals the sum of its invoice outstanding; the settled customer is absent.
        List<ReceivableReportingDtos.CustomerAging> customers = realTime.customerAging(today, 0, 50, null, null)
                .page().getContent();
        assertThat(customers).extracting(ReceivableReportingDtos.CustomerAging::customerId).containsExactly(CUSTOMER);
        assertThat(customers.get(0).totalOutstanding()).isEqualByComparingTo("5310.63");
        assertThat(customers.get(0).invoiceCount()).isEqualTo(2);
        assertThat(realTime.agingSummary(today).totalsByCurrency()).singleElement().satisfies(t -> {
            assertThat(t.currency()).isEqualTo("USD");
            assertThat(t.totalOutstanding()).isEqualByComparingTo("5310.63");
        });

        // Customer ledger of the settled customer: full history kept, zero outstanding, one paid invoice.
        ReceivableReportingDtos.LedgerCurrencySummary other = realTime.ledgerSummary(OTHER).currencies().get(0);
        assertThat(other.totalInvoiced()).isEqualByComparingTo("5310.00");
        assertThat(other.totalPostedAllocated()).isEqualByComparingTo("5310.00");
        assertThat(other.totalOutstanding()).isEqualByComparingTo("0.00");
        assertThat(other.totalUnappliedCash()).isEqualByComparingTo("0.00");
        assertThat(other.fullyPaidInvoices()).isEqualTo(1);
        assertThat(other.openInvoices() + other.partiallyPaidInvoices()).isZero();
        List<ReceivableReportingDtos.LedgerEntry> otherEntries = realTime.ledger(OTHER, null, null, null, null, null,
                null, 0, 50, null, null).transactions().getContent();
        assertThat(otherEntries).extracting(ReceivableReportingDtos.LedgerEntry::transactionType).containsExactly(
                LedgerTransactionType.INVOICE_GENERATED, LedgerTransactionType.PAYMENT_ALLOCATED);
        assertThat(otherEntries.get(1).runningBalance()).isEqualByComparingTo("0.00");

        // Ledger and aging totals of the open customer agree.
        ReceivableReportingDtos.LedgerCurrencySummary main = realTime.ledgerSummary(CUSTOMER).currencies().get(0);
        assertThat(main.totalOutstanding()).isEqualByComparingTo(customers.get(0).totalOutstanding());
        assertThat(main.fullyPaidInvoices()).isEqualTo(1);
        assertThat(main.partiallyPaidInvoices()).isEqualTo(1);
        assertThat(main.openInvoices()).isEqualTo(1);

        // Reversing the 5310 payment reopens its invoice exactly once; nothing is credited twice.
        tx.execute(s -> payments.requestReversal(p1, "Returned by the bank"));
        assertThat(payments.detail(p1).payment().status()).isEqualTo(PaymentStatus.REVERSED);
        assertThat(payments.invoiceBalance(allocatedTo.getInvoice().getInvoiceId()).paymentStatus())
                .isEqualTo(PaymentDtos.InvoicePaymentStatus.OPEN);
        assertThat(realTime.customerAging(today, 0, 50, null, null).page().getContent().get(0).totalOutstanding())
                .isEqualByComparingTo("10620.63");
        List<ReceivableReportingDtos.LedgerEntry> mainEntries = realTime.ledger(CUSTOMER, null, null, null, null, null,
                null, 0, 50, null, null).transactions().getContent();
        assertThat(mainEntries.get(mainEntries.size() - 1).transactionType()).isEqualTo(LedgerTransactionType.PAYMENT_REVERSED);
        assertThat(mainEntries.get(mainEntries.size() - 1).runningBalance()).isEqualByComparingTo("10620.63");
        assertThat(realTime.ledgerSummary(CUSTOMER).currencies().get(0).totalOutstanding())
                .isEqualByComparingTo("10620.63");
    }

    private PaymentService realPaymentService() {
        Actor fe = new Actor(1L, "fe@example.com");
        FinancialActionAuthorizer authorizer = mock(FinancialActionAuthorizer.class);
        when(authorizer.requirePermission(any())).thenReturn(fe);
        when(authorizer.currentActor()).thenReturn(fe);
        CurrencyMasterRepository currencies = mock(CurrencyMasterRepository.class);
        when(currencies.findByCurrencyCodeIgnoreCase(anyString()))
                .thenAnswer(inv -> Optional.of(CurrencyMaster.builder().currencyCode(inv.getArgument(0)).build()));
        org.mockito.Mockito.doAnswer(inv -> Optional.of(
                Client.builder().clientId(inv.getArgument(0)).clientName("Acme Corp").build()))
                .when(clients).findById(any());
        return new PaymentService(paymentRepository, allocationRepository, reversalRepository,
                eventRepository, documentRepository, receivableRepository, confirmationRepository, invoiceRepository,
                clients, currencies, authorizer, new PaymentProperties(), new ImapProperties(),
                new IncomingEmailViews(invoiceRepository, attachmentRepository));
    }

    private UUID postAndAllocate(PaymentService payments, UUID customer, String amount, String reference,
                                 Receivable target, String allocation) {
        UUID id = tx.execute(s -> payments.create(new PaymentDtos.PaymentRequest(customer, new BigDecimal(amount),
                "USD", LocalDate.now(), null, PaymentMethod.BANK_TRANSFER, null, reference, null, null, null, null)))
                .payment().paymentId();
        tx.execute(s -> payments.post(id, new PaymentDtos.PostRequest(List.of(
                new PaymentDtos.AllocationLine(target.getInvoice().getInvoiceId(), new BigDecimal(allocation))), null)));
        return id;
    }
}
