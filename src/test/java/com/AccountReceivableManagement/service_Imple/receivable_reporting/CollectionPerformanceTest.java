package com.AccountReceivableManagement.service_Imple.receivable_reporting;

import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos.CurrencyCollectionPerformance;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.payment.Payment;
import com.AccountReceivableManagement.entity.payment.PaymentAllocation;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.payment.PaymentAllocationRepository;
import com.AccountReceivableManagement.repo.payment.PaymentRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.repo.receivable_reporting.ReceivableReportingRepository;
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
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 7 collection performance against a real (H2, MySQL mode) database with a fixed reporting date (15 Jan 2027)
 * and explicit dispatch, payment and allocation timestamps. Every expected figure is worked out in the comments.
 * <pre>
 * Customer, INR (period 1-31 Dec 2026)                          opening(1 Dec)  invoiced  applied  closing(31 Dec)
 *  A 1000 disp 10 Nov due 10 Dec: 400 on 20 Nov, 600 on 5 Dec (paid 4 Dec)    600             -       +600       0
 *  B  500 disp  3 Dec due 20 Dec: 200 on 15 Dec                                  -           500      +200     300
 *  C  300 disp 10 Dec due  9 Jan: 300 on 28 Dec (paid 27 Dec)                    -           300      +300       0
 *  D  800 disp  1 Oct due 31 Oct: 800 on 20 Dec, unallocated 22 Dec            800             -         0     800
 *  E  200 disp  1 Nov due 15 Dec: 200 on 25 Nov, payment reversed 12 Dec        0             -      -200     200
 *  H  100 disp 15 Nov due 31 Jan: 20 at 1 Dec 00:00, 50 at 1 Jan 00:00         100             -       +20      80
 *                                                                             1500           800       920    1380
 * </pre>
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:collection_performance;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CollectionPerformanceTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 1, 15);
    private static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1);
    private static final LocalDate DEC_31 = LocalDate.of(2026, 12, 31);
    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    @Autowired private EntityManager em;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private ReceivableRepository receivableRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentAllocationRepository allocationRepository;

    private TransactionTemplate tx;
    private ReceivableReportingService service;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        ClientRepository clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv ->
                Optional.of(Client.builder().clientId(inv.getArgument(0)).clientName("Acme").build()));
        ReceivableReportingRepository repository = new ReceivableReportingRepository();
        ReflectionTestUtils.setField(repository, "em", em);
        service = new ReceivableReportingService(repository, clients,
                Clock.fixed(TODAY.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() {
        tx.executeWithoutResult(s -> {
            allocationRepository.deleteAll();
            paymentRepository.deleteAll();
            receivableRepository.deleteAll();
            invoiceRepository.deleteAll();
        });
    }

    // ================================================================ fixtures

    private Receivable invoice(UUID customer, String number, String amount, String currency, LocalDate dispatched,
                               LocalDate due) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber(number).clientId(customer)
                    .clientName("Acme").projectId(1L).billingPeriodStart(dispatched.minusDays(30))
                    .billingPeriodEnd(dispatched.minusDays(1)).currencyCode(currency).subtotal(new BigDecimal(amount))
                    .totalTaxAmount(BigDecimal.ZERO).grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(dispatched).dueDate(due).generatedAt(dispatched.atTime(9, 0))
                    .status(InvoiceStatus.SENT).build());
            Receivable r = receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number)
                    .clientId(customer).clientName("Acme").projectId(1L).currencyCode(currency).invoiceDate(dispatched)
                    .dueDate(due).invoiceAmount(new BigDecimal(amount)).outstandingBalance(new BigDecimal(amount))
                    .status(ReceivableStatus.OUTSTANDING).build());
            em.createQuery("update Receivable r set r.createdAt = :at where r.receivableId = :id")
                    .setParameter("at", dispatched.atTime(10, 0)).setParameter("id", r.getReceivableId()).executeUpdate();
            return r;
        });
    }

    private Payment payment(UUID customer, String amount, String currency, LocalDate paid, PaymentStatus status) {
        return tx.execute(s -> paymentRepository.save(Payment.builder().clientId(customer).clientName("Acme")
                .paymentDate(paid).amount(new BigDecimal(amount)).currencyCode(currency)
                .paymentMethod(PaymentMethod.BANK_TRANSFER).transactionReference("UTR-" + UUID.randomUUID())
                .status(status).postedAt(paid.atTime(11, 0)).build()));
    }

    private void allocation(Payment payment, Receivable receivable, String amount, LocalDateTime at,
                            PaymentAllocationStatus status, LocalDateTime undoneAt) {
        tx.executeWithoutResult(s -> allocationRepository.save(PaymentAllocation.builder()
                .paymentId(payment.getPaymentId()).invoiceId(receivable.getInvoice().getInvoiceId())
                .receivableId(receivable.getReceivableId()).invoiceNumber(receivable.getInvoiceNumber())
                .amount(new BigDecimal(amount)).status(status).allocatedBy("fe@example.com").allocatedAt(at)
                .unallocatedAt(undoneAt).build()));
    }

    private static LocalDateTime at(int year, int month, int day) {
        return LocalDateTime.of(year, month, day, 14, 0);
    }

    /** The scenario of the class comment, plus a USD invoice and another customer's invoice. */
    private void scenario() {
        Receivable a = invoice(CUSTOMER, "A", "1000.00", "INR", LocalDate.of(2026, 11, 10), LocalDate.of(2026, 12, 10));
        allocation(payment(CUSTOMER, "400.00", "INR", LocalDate.of(2026, 11, 20), PaymentStatus.POSTED), a, "400.00",
                at(2026, 11, 20), PaymentAllocationStatus.ACTIVE, null);
        allocation(payment(CUSTOMER, "600.00", "INR", LocalDate.of(2026, 12, 4), PaymentStatus.POSTED), a, "600.00",
                at(2026, 12, 5), PaymentAllocationStatus.ACTIVE, null);

        Receivable b = invoice(CUSTOMER, "B", "500.00", "INR", LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 20));
        allocation(payment(CUSTOMER, "200.00", "INR", LocalDate.of(2026, 12, 15), PaymentStatus.POSTED), b, "200.00",
                at(2026, 12, 15), PaymentAllocationStatus.ACTIVE, null);

        Receivable c = invoice(CUSTOMER, "C", "300.00", "INR", LocalDate.of(2026, 12, 10), LocalDate.of(2027, 1, 9));
        allocation(payment(CUSTOMER, "300.00", "INR", LocalDate.of(2026, 12, 27), PaymentStatus.POSTED), c, "300.00",
                at(2026, 12, 28), PaymentAllocationStatus.ACTIVE, null);

        Receivable d = invoice(CUSTOMER, "D", "800.00", "INR", LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31));
        allocation(payment(CUSTOMER, "800.00", "INR", LocalDate.of(2026, 12, 20), PaymentStatus.POSTED), d, "800.00",
                at(2026, 12, 20), PaymentAllocationStatus.UNALLOCATED, at(2026, 12, 22));

        Receivable e = invoice(CUSTOMER, "E", "200.00", "INR", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 15));
        allocation(payment(CUSTOMER, "200.00", "INR", LocalDate.of(2026, 11, 25), PaymentStatus.REVERSED), e, "200.00",
                at(2026, 11, 25), PaymentAllocationStatus.REVERSED, at(2026, 12, 12));

        Receivable h = invoice(CUSTOMER, "H", "100.00", "INR", LocalDate.of(2026, 11, 15), LocalDate.of(2027, 1, 31));
        allocation(payment(CUSTOMER, "20.00", "INR", DEC_1, PaymentStatus.POSTED), h, "20.00",
                DEC_1.atStartOfDay(), PaymentAllocationStatus.ACTIVE, null);                 // first instant: counts
        allocation(payment(CUSTOMER, "50.00", "INR", LocalDate.of(2027, 1, 1), PaymentStatus.POSTED), h, "50.00",
                LocalDate.of(2027, 1, 1).atStartOfDay(), PaymentAllocationStatus.ACTIVE, null); // after the period

        payment(CUSTOMER, "150.00", "INR", LocalDate.of(2026, 12, 30), PaymentStatus.POSTED);   // unapplied cash
        payment(CUSTOMER, "999.00", "INR", LocalDate.of(2026, 12, 8), PaymentStatus.REVERSED);  // reversed: excluded
        payment(CUSTOMER, "77.00", "INR", LocalDate.of(2026, 12, 9), PaymentStatus.DRAFT);      // not posted

        Receivable f = invoice(CUSTOMER, "F", "100.00", "USD", LocalDate.of(2026, 12, 5), DEC_31);
        allocation(payment(CUSTOMER, "100.00", "USD", LocalDate.of(2026, 12, 6), PaymentStatus.POSTED), f, "100.00",
                at(2026, 12, 6), PaymentAllocationStatus.ACTIVE, null);

        invoice(OTHER, "G", "1000.00", "INR", LocalDate.of(2026, 12, 2), LocalDate.of(2027, 1, 1));
    }

    private ReceivableReportingDtos.CollectionPerformance report(LocalDate from, LocalDate to, UUID customer, String currency) {
        return tx.execute(s -> service.collectionPerformance(from, to, customer, currency));
    }

    private static CurrencyCollectionPerformance currency(ReceivableReportingDtos.CollectionPerformance r, String code) {
        return r.currencies().stream().filter(c -> c.currency().equals(code)).findFirst().orElseThrow();
    }

    // ================================================================ tests

    @Test
    void december_forOneCustomer_everyMetricPerCurrency() {
        scenario();
        ReceivableReportingDtos.CollectionPerformance r = report(DEC_1, DEC_31, CUSTOMER, null);

        assertThat(r.daysInPeriod()).isEqualTo(31);
        assertThat(r.currencies()).extracting(CurrencyCollectionPerformance::currency).containsExactly("INR", "USD");
        CurrencyCollectionPerformance inr = currency(r, "INR");
        assertThat(inr.openingReceivables()).isEqualByComparingTo("1500.00");
        assertThat(inr.invoiced()).isEqualByComparingTo("800.00");
        // Posted now with a December payment date: 600 + 200 + 300 + 800 + 20 + 150 (reversed and draft excluded).
        assertThat(inr.cashCollected()).isEqualByComparingTo("2070.00");
        assertThat(inr.paymentsCollected()).isEqualTo(6);
        assertThat(inr.cashApplied()).isEqualByComparingTo("920.00");
        assertThat(inr.closingReceivables()).isEqualByComparingTo("1380.00");
        assertThat(inr.openingReceivables().add(inr.invoiced()).subtract(inr.cashApplied()))
                .as("ledger identity").isEqualByComparingTo(inr.closingReceivables());
        assertThat(inr.collectionRatePercent()).isEqualByComparingTo("40.00");   // 920 / 2300
        assertThat(inr.dsoDays()).isEqualByComparingTo("53.48");                 // 1380 x 31 / 800 = 53.475
        // Settled in December: A (paid 4 Dec, invoiced 10 Nov = 24 days), C (27 Dec - 10 Dec = 17 days).
        assertThat(inr.invoicesSettled()).isEqualTo(2);
        assertThat(inr.averageDaysToPay()).isEqualByComparingTo("20.50");
        assertThat(inr.medianDaysToPay()).isEqualByComparingTo("20.50");
        // Due in December: A (paid 4 Dec, due 10 Dec: on time), B (partly paid), E (payment reversed).
        assertThat(inr.invoicesDue()).isEqualTo(3);
        assertThat(inr.invoicesPaidByDueDate()).isEqualTo(1);
        assertThat(inr.paidByDueDatePercent()).isEqualByComparingTo("33.33");

        CurrencyCollectionPerformance usd = currency(r, "USD");
        assertThat(usd.invoiced()).isEqualByComparingTo("100.00");
        assertThat(usd.cashCollected()).isEqualByComparingTo("100.00");
        assertThat(usd.cashApplied()).isEqualByComparingTo("100.00");
        assertThat(usd.closingReceivables()).isEqualByComparingTo("0.00");
        assertThat(usd.collectionRatePercent()).isEqualByComparingTo("100.00");
        assertThat(usd.dsoDays()).isEqualByComparingTo("0.00");
        assertThat(usd.averageDaysToPay()).isEqualByComparingTo("1.00");
        assertThat(usd.paidByDueDatePercent()).isEqualByComparingTo("100.00");
    }

    @Test
    void closingReceivables_equalTheAgingReportOnTheLastDay() {
        scenario();
        CurrencyCollectionPerformance inr = currency(report(DEC_1, DEC_31, CUSTOMER, "INR"), "INR");
        BigDecimal aging = tx.execute(s -> service.agingSummary(service.filters(DEC_31, CUSTOMER, "INR", null, null,
                null, null, null, null, null))).totalsByCurrency().get(0).totalOutstanding();
        assertThat(inr.closingReceivables()).isEqualByComparingTo(aging);
    }

    @Test
    void customerAndCurrencyFilters() {
        scenario();
        ReceivableReportingDtos.CollectionPerformance all = report(DEC_1, DEC_31, null, null);
        CurrencyCollectionPerformance inr = currency(all, "INR");
        assertThat(inr.invoiced()).as("another customer's invoice G counts").isEqualByComparingTo("1800.00");
        assertThat(inr.closingReceivables()).isEqualByComparingTo("2380.00");
        assertThat(inr.collectionRatePercent()).isEqualByComparingTo("27.88");    // 920 / 3300

        ReceivableReportingDtos.CollectionPerformance usdOnly = report(DEC_1, DEC_31, CUSTOMER, "usd");
        assertThat(usdOnly.currency()).isEqualTo("USD");
        assertThat(usdOnly.currencies()).extracting(CurrencyCollectionPerformance::currency).containsExactly("USD");
    }

    @Test
    void historicalPeriod_november_tiesToDecembersOpening() {
        scenario();
        CurrencyCollectionPerformance nov = currency(report(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30),
                CUSTOMER, null), "INR");
        assertThat(nov.openingReceivables()).isEqualByComparingTo("800.00");   // D
        assertThat(nov.invoiced()).isEqualByComparingTo("1300.00");            // A + E + H
        assertThat(nov.cashApplied()).isEqualByComparingTo("600.00");          // A 400 + E 200 (still active then)
        assertThat(nov.closingReceivables()).isEqualByComparingTo("1500.00");  // = December's opening
        assertThat(nov.collectionRatePercent()).isEqualByComparingTo("28.57"); // 600 / 2100
        assertThat(nov.invoicesDue()).isZero();
        assertThat(nov.paidByDueDatePercent()).isNull();
        assertThat(nov.averageDaysToPay()).as("A was settled in December").isNull();
        assertThat(nov.medianDaysToPay()).isNull();
    }

    @Test
    void zeroDenominators_andEmptyData_giveNullRatios() {
        scenario();
        // USD in January: opening 0 (F settled in December), nothing invoiced.
        CurrencyCollectionPerformance usd = currency(report(LocalDate.of(2027, 1, 1), TODAY, CUSTOMER, "USD"), "USD");
        assertThat(usd.openingReceivables()).isEqualByComparingTo("0");
        assertThat(usd.collectionRatePercent()).isNull();
        assertThat(usd.dsoDays()).isNull();
        // Another customer with an opening balance and no receipts: rate 0, DSO null (nothing invoiced in January).
        CurrencyCollectionPerformance other = currency(report(LocalDate.of(2027, 1, 1), TODAY, OTHER, null), "INR");
        assertThat(other.collectionRatePercent()).isEqualByComparingTo("0.00");
        assertThat(other.dsoDays()).isNull();
        // A customer with nothing at all.
        assertThat(report(DEC_1, DEC_31, UUID.randomUUID(), null).currencies()).isEmpty();
    }

    @Test
    void medianOfAnOddPopulation_andAdvancePaymentsCountAsZeroDays() {
        Receivable x = invoice(CUSTOMER, "X", "10.00", "INR", LocalDate.of(2026, 12, 10), DEC_31);
        Receivable y = invoice(CUSTOMER, "Y", "10.00", "INR", LocalDate.of(2026, 12, 1), DEC_31);
        Receivable z = invoice(CUSTOMER, "Z", "10.00", "INR", LocalDate.of(2026, 12, 1), DEC_31);
        // X paid before its invoice date (advance): 0 days. Y 4 days, Z 29 days.
        allocation(payment(CUSTOMER, "10.00", "INR", LocalDate.of(2026, 12, 8), PaymentStatus.POSTED), x, "10.00",
                at(2026, 12, 11), PaymentAllocationStatus.ACTIVE, null);
        allocation(payment(CUSTOMER, "10.00", "INR", LocalDate.of(2026, 12, 5), PaymentStatus.POSTED), y, "10.00",
                at(2026, 12, 5), PaymentAllocationStatus.ACTIVE, null);
        allocation(payment(CUSTOMER, "10.00", "INR", LocalDate.of(2026, 12, 30), PaymentStatus.POSTED), z, "10.00",
                at(2026, 12, 30), PaymentAllocationStatus.ACTIVE, null);

        CurrencyCollectionPerformance inr = currency(report(DEC_1, DEC_31, CUSTOMER, null), "INR");
        assertThat(inr.invoicesSettled()).isEqualTo(3);
        assertThat(inr.medianDaysToPay()).isEqualByComparingTo("4.00");
        assertThat(inr.averageDaysToPay()).isEqualByComparingTo("11.00");   // (0 + 4 + 29) / 3
    }

    @Test
    void defaultsAndValidation() {
        ReceivableReportingDtos.CollectionPerformance mtd = report(null, null, null, null);
        assertThat(mtd.fromDate()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(mtd.toDate()).isEqualTo(TODAY);
        assertThatThrownBy(() -> report(DEC_1, TODAY.plusDays(1), null, null)).hasMessageContaining("future");
        assertThatThrownBy(() -> report(DEC_31, DEC_1, null, null)).isInstanceOf(RuntimeException.class);
    }
}
