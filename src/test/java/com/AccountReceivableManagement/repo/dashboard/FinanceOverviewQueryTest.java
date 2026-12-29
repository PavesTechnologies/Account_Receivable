package com.AccountReceivableManagement.repo.dashboard;

import com.AccountReceivableManagement.config.dashboard.FinanceOverviewProperties;
import com.AccountReceivableManagement.config.properties.ExchangeRateProperties;
import com.AccountReceivableManagement.dto.dashboard.finance.ArFinanceOverviewDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceAgingBucketDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceCustomerOptionDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceCustomerRollupDto;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.currency.ExchangeRateRecord;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.payment.Payment;
import com.AccountReceivableManagement.entity.payment.PaymentAllocation;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.client.RecordStatus;
import com.AccountReceivableManagement.entity_enums.currency.ExchangeRateSourceType;
import com.AccountReceivableManagement.entity_enums.currency.ExchangeRateStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.service_Imple.currency.CurrencyConversionService;
import com.AccountReceivableManagement.service_Imple.dashboard.FinanceOverviewServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The Financial Overview's AR section, against a real (in-memory H2, MySQL
 * mode) database.
 *
 * <p>Every query here projects into a constructor and joins on plain id
 * columns, so only a database can say whether they are valid at all. Beyond
 * that, these tests pin the two things the dashboard would otherwise get
 * quietly wrong: that a balance is rebuilt as at a past date rather than read
 * off today's {@code outstandingBalance}, and that money in another currency is
 * left out rather than added in unconverted.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:finance_overview;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Import({FinanceOverviewQueryRepository.class, CurrencyConversionService.class,
        ExchangeRateProperties.class})
class FinanceOverviewQueryTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 6, 30);
    private static final LocalDate PERIOD_START = LocalDate.of(2026, 6, 1);
    private static final String INR = "INR";
    private static final String USD = "USD";
    /** The approved USD rate every test below leans on, unless it deliberately removes it. */
    private static final BigDecimal USD_RATE = new BigDecimal("80.00000000");

    @Autowired private FinanceOverviewQueryRepository repository;
    @Autowired private CurrencyConversionService conversion;
    @Autowired private TestEntityManager em;

    private FinanceOverviewServiceImpl service;
    private UUID acmeId;
    private UUID globexId;
    private long nextProject = 1L;
    private int nextInvoice = 1;

    @BeforeEach
    void setUp() {
        FinanceOverviewProperties properties = new FinanceOverviewProperties();
        service = new FinanceOverviewServiceImpl(repository, properties, conversion,
                Clock.fixed(TODAY.atStartOfDay(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault()));

        approvedRate(USD, INR, USD_RATE, LocalDate.of(2020, 1, 1), LocalDate.of(2030, 12, 31));

        acmeId = em.persist(Client.builder()
                .clientId(UUID.randomUUID()).clientName("Acme Corp")
                .status(RecordStatus.ACTIVE)
                .countryName("India").countryCode("IN").build()).getClientId();
        globexId = em.persist(Client.builder()
                .clientId(UUID.randomUUID()).clientName("Globex Ltd")
                .status(RecordStatus.ACTIVE)
                .countryName("India").countryCode("IN").build()).getClientId();
        em.flush();
    }

    /* ------------------------------------------------------------------ */
    /* Fixtures                                                            */
    /* ------------------------------------------------------------------ */

    /** Drops every rate for a currency, so a test can lay down its own timeline. */
    private void clearRates(String source) {
        em.getEntityManager()
                .createQuery("delete from ExchangeRateRecord r where r.sourceCurrency = :c")
                .setParameter("c", source)
                .executeUpdate();
        em.flush();
    }

    /** An approved rate of {@code source} into {@code target}, valid across the given days. */
    private ExchangeRateRecord approvedRate(String source, String target, BigDecimal rate,
                                            LocalDate from, LocalDate to) {
        ExchangeRateRecord saved = em.persist(ExchangeRateRecord.builder()
                .id(UUID.randomUUID().toString())
                .sourceCurrency(source).targetCurrency(target).rate(rate)
                .effectiveDate(from).effectiveFrom(from).effectiveTo(to)
                .rateSource("Test fixture").rateSourceType(ExchangeRateSourceType.MANUAL)
                .status(ExchangeRateStatus.APPROVED).revision(1)
                // The entity refuses to be APPROVED without its approver.
                .createdBy("maker").approvedBy("checker").approvedByUserId(1L)
                .approvedAt(from.atStartOfDay())
                .build());
        em.flush();
        return saved;
    }

    private Invoice invoice(UUID clientId, InvoiceStatus status, LocalDate invoiceDate,
                            LocalDate dueDate, String currency, String amount) {
        int n = nextInvoice++;
        Invoice saved = em.persist(Invoice.builder()
                .invoiceNumber("INV-" + n)
                .taxCalculationId(UUID.randomUUID())
                .clientId(clientId)
                .clientName(clientId.equals(acmeId) ? "Acme Corp" : "Globex Ltd")
                .projectId(nextProject++)
                .projectName("Atlas")
                .billingPeriodStart(invoiceDate.withDayOfMonth(1))
                .billingPeriodEnd(invoiceDate)
                .generatedAt(invoiceDate.atStartOfDay())
                .invoiceDate(invoiceDate)
                .dueDate(dueDate)
                .currencyCode(currency)
                .status(status)
                .subtotal(new BigDecimal(amount))
                .totalTaxAmount(BigDecimal.ZERO)
                .grandTotal(new BigDecimal(amount))
                .build());
        em.flush();
        return saved;
    }

    /** An invoice that has been sent, with the receivable that send creates. */
    private Receivable receivable(UUID clientId, LocalDate invoiceDate, LocalDate dueDate,
                                  String currency, String amount) {
        Invoice inv = invoice(clientId, InvoiceStatus.SENT, invoiceDate, dueDate, currency, amount);
        Receivable saved = em.persist(Receivable.builder()
                .invoice(inv)
                .invoiceNumber(inv.getInvoiceNumber())
                .clientId(clientId)
                .clientName(inv.getClientName())
                .projectId(inv.getProjectId())
                .projectName("Atlas")
                .currencyCode(currency)
                .invoiceDate(invoiceDate)
                .dueDate(dueDate)
                .invoiceAmount(new BigDecimal(amount))
                .outstandingBalance(new BigDecimal(amount))
                .status(ReceivableStatus.OUTSTANDING)
                .createdAt(invoiceDate.atStartOfDay())
                .build());
        em.flush();
        return saved;
    }

    /** A posted payment allocated in full against one receivable. */
    private void payment(Receivable target, LocalDate paidOn, String amount) {
        Payment saved = em.persist(Payment.builder()
                .clientId(target.getClientId())
                .clientName(target.getClientName())
                .paymentDate(paidOn)
                .amount(new BigDecimal(amount))
                .currencyCode(target.getCurrencyCode())
                .paymentMethod(PaymentMethod.BANK_TRANSFER)
                .status(PaymentStatus.POSTED)
                .createdAt(paidOn.atStartOfDay())
                .build());
        em.persist(PaymentAllocation.builder()
                .paymentId(saved.getPaymentId())
                .invoiceId(target.getInvoice().getInvoiceId())
                .receivableId(target.getReceivableId())
                .invoiceNumber(target.getInvoiceNumber())
                .amount(new BigDecimal(amount))
                .status(PaymentAllocationStatus.ACTIVE)
                .allocatedAt(paidOn.atStartOfDay())
                .build());
        // Keep the entity's own balance in step, as the application would.
        target.setOutstandingBalance(target.getOutstandingBalance().subtract(new BigDecimal(amount)));
        if (target.getOutstandingBalance().signum() == 0) target.setStatus(ReceivableStatus.SETTLED);
        em.persist(target);
        em.flush();
    }

    private ArFinanceOverviewDto overview(UUID clientId) {
        em.clear();
        return service.getArOverview(PERIOD_START, TODAY, null, null, clientId, null);
    }

    /* ------------------------------------------------------------------ */
    /* Every query runs                                                    */
    /* ------------------------------------------------------------------ */

    @Test
    void buildsTheWholeSectionWithNoDataAtAll() {
        ArFinanceOverviewDto dto = overview(null);

        assertThat(dto.getCurrency()).isEqualTo(INR);
        assertThat(dto.getInvoiced().getCurrent()).isEqualByComparingTo("0.00");
        assertThat(dto.getOutstanding().getCurrent()).isEqualByComparingTo("0.00");
        assertThat(dto.getAging()).extracting(FinanceAgingBucketDto::getKey)
                .containsExactly("current", "d30", "d60", "d90", "d90p");
        assertThat(dto.getCustomers()).isEmpty();
        assertThat(dto.getNeedsAttention()).isEmpty();
        // Six months of context by default, ending on the selected month.
        assertThat(dto.getTrend()).extracting("month")
                .containsExactly("2026-01", "2026-02", "2026-03", "2026-04", "2026-05", "2026-06");
        assertThat(dto.getTrend()).filteredOn("selected", true)
                .extracting("month").containsExactly("2026-06");
    }

    @Test
    void everyQueryRunsAgainstARealDatabase() {
        receivable(acmeId, LocalDate.of(2026, 6, 10), LocalDate.of(2026, 7, 10), INR, "1000.00");
        invoice(acmeId, InvoiceStatus.PENDING_APPROVAL, LocalDate.of(2026, 6, 20),
                LocalDate.of(2026, 7, 20), INR, "500.00");
        em.clear();

        // Exercised directly, so a broken query fails here rather than in a caller.
        assertThat(repository.sumInvoicedDated(PERIOD_START, TODAY, null)).isNotNull();
        assertThat(repository.sumCollectedDated(PERIOD_START, TODAY, acmeId)).isNotNull();
        assertThat(repository.sumInvoicedByClientDated(PERIOD_START, TODAY, null)).isNotNull();
        assertThat(repository.sumCollectedByClientDated(PERIOD_START, TODAY, acmeId)).isNotNull();
        assertThat(repository.findReceivablesRaisedBy(TODAY, null)).hasSize(1);
        assertThat(repository.sumAllocatedByReceivable(TODAY, null)).isNotNull();
        assertThat(repository.sumAdjustedByReceivable(TODAY, acmeId)).isNotNull();
        assertThat(repository.sumPendingApproval(null)).hasSize(1);
        assertThat(repository.findPendingApprovalInvoices(null, 5)).hasSize(1);
        assertThat(repository.findSettlements(null)).isNotNull();
        assertThat(repository.findCustomerOptions()).isNotEmpty();
    }

    /* ------------------------------------------------------------------ */
    /* Balances are rebuilt as at a date                                   */
    /* ------------------------------------------------------------------ */

    @Test
    void outstandingIsThePositionAtTheEndOfThePeriodNotToday() {
        // Raised in April, paid in June. Asked about April, it is still open.
        Receivable r = receivable(acmeId, LocalDate.of(2026, 4, 5), LocalDate.of(2026, 5, 5), INR, "800.00");
        payment(r, LocalDate.of(2026, 6, 15), "800.00");
        em.clear();

        ArFinanceOverviewDto april = service.getArOverview(
                LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30), null, null, null, null);
        assertThat(april.getOutstanding().getCurrent()).isEqualByComparingTo("800.00");

        ArFinanceOverviewDto june = overview(null);
        assertThat(june.getOutstanding().getCurrent()).isEqualByComparingTo("0.00");
        assertThat(june.getCollected().getCurrent()).isEqualByComparingTo("800.00");
        // It opened June still owing, which is what the movement bridge needs.
        assertThat(june.getOpeningOutstanding()).isEqualByComparingTo("800.00");
    }

    @Test
    void aPartialPaymentLeavesTheRemainderOutstandingAndAged() {
        // Due 1 May, so 60 days past due on 30 June: the 31-60 bucket.
        Receivable r = receivable(acmeId, LocalDate.of(2026, 4, 1), LocalDate.of(2026, 5, 1), INR, "1000.00");
        payment(r, LocalDate.of(2026, 6, 2), "400.00");
        em.clear();

        ArFinanceOverviewDto dto = overview(null);
        assertThat(dto.getOutstanding().getCurrent()).isEqualByComparingTo("600.00");
        assertThat(dto.getOverdue().getCurrent()).isEqualByComparingTo("600.00");
        assertThat(bucket(dto, "d60").getAmount()).isEqualByComparingTo("600.00");
        assertThat(bucket(dto, "current").getAmount()).isEqualByComparingTo("0.00");
    }

    @Test
    void anInvoiceWithinItsTermsIsOutstandingButNotOverdue() {
        receivable(acmeId, LocalDate.of(2026, 6, 20), LocalDate.of(2026, 7, 20), INR, "300.00");
        em.clear();

        ArFinanceOverviewDto dto = overview(null);
        assertThat(dto.getOutstanding().getCurrent()).isEqualByComparingTo("300.00");
        assertThat(dto.getOverdue().getCurrent()).isEqualByComparingTo("0.00");
        assertThat(bucket(dto, "current").getAmount()).isEqualByComparingTo("300.00");
        assertThat(dto.getNeedsAttention()).isEmpty();
    }

    /* ------------------------------------------------------------------ */
    /* What counts, and what is left out                                   */
    /* ------------------------------------------------------------------ */

    @Test
    void onlyApprovedInvoicesCountAsInvoiced() {
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 6, 5), LocalDate.of(2026, 7, 5), INR, "100.00");
        invoice(acmeId, InvoiceStatus.APPROVED, LocalDate.of(2026, 6, 6), LocalDate.of(2026, 7, 6), INR, "200.00");
        invoice(acmeId, InvoiceStatus.READY_TO_SEND, LocalDate.of(2026, 6, 7), LocalDate.of(2026, 7, 7), INR, "300.00");
        // Neither of these has cleared approval, so neither is revenue yet.
        invoice(acmeId, InvoiceStatus.PENDING_APPROVAL, LocalDate.of(2026, 6, 8), LocalDate.of(2026, 7, 8), INR, "400.00");
        invoice(acmeId, InvoiceStatus.REJECTED, LocalDate.of(2026, 6, 9), LocalDate.of(2026, 7, 9), INR, "500.00");
        em.clear();

        ArFinanceOverviewDto dto = overview(null);
        assertThat(dto.getInvoiced().getCurrent()).isEqualByComparingTo("600.00");
        assertThat(dto.getInvoiced().getCount()).isEqualTo(3);
        assertThat(dto.getPendingApproval().getCurrent()).isEqualByComparingTo("400.00");
    }

    /* ------------------------------------------------------------------ */
    /* Foreign currency is converted, not dropped                          */
    /* ------------------------------------------------------------------ */

    @Test
    void aForeignInvoiceIsConvertedIntoTheReportingCurrencyAndAddedIn() {
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 6, 5), LocalDate.of(2026, 7, 5), INR, "100.00");
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 6, 6), LocalDate.of(2026, 7, 6), USD, "900.00");
        em.clear();

        ArFinanceOverviewDto dto = overview(null);
        // 900 USD at 80 is 72,000, plus the 100 billed in rupees.
        assertThat(dto.getInvoiced().getCurrent()).isEqualByComparingTo("72100.00");
        assertThat(dto.getInvoiced().getCount()).isEqualTo(2);
        assertThat(dto.getCurrency()).isEqualTo(INR);
    }

    @Test
    void eachDocumentUsesTheRateApprovedForItsOwnDateNotTodaysRate() {
        // A later rate must not reach back and restate an earlier invoice.
        clearRates(USD);
        approvedRate(USD, INR, new BigDecimal("80.00000000"),
                LocalDate.of(2020, 1, 1), LocalDate.of(2026, 5, 31));
        approvedRate(USD, INR, new BigDecimal("90.00000000"),
                LocalDate.of(2026, 6, 1), LocalDate.of(2030, 12, 31));

        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 5, 10), LocalDate.of(2026, 6, 10), USD, "100.00");
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 6, 10), LocalDate.of(2026, 7, 10), USD, "100.00");
        em.clear();

        // May at 80 = 8,000; June at 90 = 9,000. Both at today's rate would be 18,000.
        ArFinanceOverviewDto dto = service.getArOverview(
                LocalDate.of(2026, 5, 1), TODAY, null, null, null, null);
        assertThat(dto.getInvoiced().getCurrent()).isEqualByComparingTo("17000.00");
    }

    @Test
    void aDocumentWithNoApprovedRateIsLeftOutAndTheNoteNamesTheMissingRate() {
        // GBP has no rate at all; it is never valued at 1:1 to pad the figure.
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 6, 5), LocalDate.of(2026, 7, 5), INR, "100.00");
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 6, 6), LocalDate.of(2026, 7, 6), "GBP", "900.00");
        em.clear();

        ArFinanceOverviewDto dto = overview(null);
        assertThat(dto.getInvoiced().getCurrent()).isEqualByComparingTo("100.00");
        assertThat(dto.getInvoiced().getCount()).isEqualTo(1);
        assertThat(dto.getNotes()).anySatisfy(note -> assertThat(note)
                .contains("GBP to INR on 2026-06-06")
                .contains("left out"));
    }

    @Test
    void aSettledForeignReceivableLeavesNoExchangeDifferenceBehindAsABalance() {
        // Billed when the rate was 80, paid in full when it was 90. Netting in
        // dollars first is what keeps this at zero: converting the invoice and
        // the payment separately would leave 1,000 rupees reading as a debt.
        Receivable r = receivable(acmeId, LocalDate.of(2026, 5, 10), LocalDate.of(2026, 6, 10), USD, "100.00");
        payment(r, LocalDate.of(2026, 6, 20), "100.00");
        clearRates(USD);
        approvedRate(USD, INR, new BigDecimal("80.00000000"),
                LocalDate.of(2020, 1, 1), LocalDate.of(2026, 5, 31));
        approvedRate(USD, INR, new BigDecimal("90.00000000"),
                LocalDate.of(2026, 6, 1), LocalDate.of(2030, 12, 31));
        em.clear();

        ArFinanceOverviewDto dto = overview(null);
        assertThat(dto.getOutstanding().getCurrent()).isEqualByComparingTo("0.00");
        assertThat(dto.getOutstanding().getCount()).isZero();
        // The payment itself is still a flow, converted at the day it landed.
        assertThat(dto.getCollected().getCurrent()).isEqualByComparingTo("9000.00");
    }

    @Test
    void aForeignBalanceStillOpenIsConvertedAtTheInvoicesOwnRate() {
        Receivable r = receivable(acmeId, LocalDate.of(2026, 6, 2), LocalDate.of(2026, 7, 2), USD, "100.00");
        payment(r, LocalDate.of(2026, 6, 20), "40.00");
        em.clear();

        // 60 USD still open, at the invoice's rate of 80.
        ArFinanceOverviewDto dto = overview(null);
        assertThat(dto.getOutstanding().getCurrent()).isEqualByComparingTo("4800.00");
    }

    @Test
    void anOverdueInvoiceReachesTheAttentionList() {
        receivable(acmeId, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 4, 1), INR, "750.00");
        em.clear();

        ArFinanceOverviewDto dto = overview(null);
        assertThat(dto.getNeedsAttention()).singleElement().satisfies(item -> {
            assertThat(item.getKind()).isEqualTo("OVERDUE_RECEIVABLE");
            assertThat(item.getClientName()).isEqualTo("Acme Corp");
            assertThat(item.getAmount()).isEqualByComparingTo("750.00");
            assertThat(item.getAgeDays()).isEqualTo(90);
        });
    }

    /* ------------------------------------------------------------------ */
    /* Filtering and breakdowns                                            */
    /* ------------------------------------------------------------------ */

    @Test
    void theCustomerFilterNarrowsEveryFigure() {
        receivable(acmeId, LocalDate.of(2026, 6, 2), LocalDate.of(2026, 7, 2), INR, "1000.00");
        receivable(globexId, LocalDate.of(2026, 6, 3), LocalDate.of(2026, 7, 3), INR, "4000.00");
        em.clear();

        assertThat(overview(null).getOutstanding().getCurrent()).isEqualByComparingTo("5000.00");

        ArFinanceOverviewDto acme = overview(acmeId);
        assertThat(acme.getOutstanding().getCurrent()).isEqualByComparingTo("1000.00");
        assertThat(acme.getInvoiced().getCurrent()).isEqualByComparingTo("1000.00");
        assertThat(acme.getCustomers()).extracting(FinanceCustomerRollupDto::getName)
                .containsExactly("Acme Corp");
    }

    @Test
    void customersAreRankedByWhatTheyOweAndCarryTheirOwnFlows() {
        receivable(acmeId, LocalDate.of(2026, 6, 2), LocalDate.of(2026, 7, 2), INR, "1000.00");
        Receivable globex = receivable(globexId, LocalDate.of(2026, 6, 3), LocalDate.of(2026, 7, 3), INR, "4000.00");
        payment(globex, LocalDate.of(2026, 6, 20), "1500.00");
        em.clear();

        List<FinanceCustomerRollupDto> customers = overview(null).getCustomers();
        assertThat(customers).extracting(FinanceCustomerRollupDto::getName)
                .containsExactly("Globex Ltd", "Acme Corp");
        assertThat(customers.get(0).getOutstanding()).isEqualByComparingTo("2500.00");
        assertThat(customers.get(0).getCollected()).isEqualByComparingTo("1500.00");
        assertThat(customers.get(0).getInvoiced()).isEqualByComparingTo("4000.00");
    }

    @Test
    void theComparisonPeriodDefaultsToTheSpanBeforeTheSelectedOne() {
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 6, 5), LocalDate.of(2026, 7, 5), INR, "200.00");
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), INR, "100.00");
        em.clear();

        ArFinanceOverviewDto dto = overview(null);
        // 1-30 June is 30 days, so the comparison is the 30 days before it.
        assertThat(dto.getCompareFrom()).isEqualTo(LocalDate.of(2026, 5, 2));
        assertThat(dto.getCompareTo()).isEqualTo(LocalDate.of(2026, 5, 31));
        assertThat(dto.getInvoiced().getCurrent()).isEqualByComparingTo("200.00");
        assertThat(dto.getInvoiced().getPrior()).isEqualByComparingTo("100.00");
        assertThat(dto.getInvoiced().getChangePct()).isEqualByComparingTo("100.00");
    }

    @Test
    void aBackwardsOrOverlongPeriodIsRefused() {
        assertThatThrownBy(() -> service.getArOverview(TODAY, PERIOD_START, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be after");

        assertThatThrownBy(() -> service.getArOverview(
                LocalDate.of(2000, 1, 1), TODAY, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too long");
    }

    /* ------------------------------------------------------------------ */
    /* The customer filter's options                                       */
    /* ------------------------------------------------------------------ */

    /** A client in whatever state, with no invoice of its own. */
    private UUID client(String name, RecordStatus status) {
        UUID id = em.persist(Client.builder()
                .clientId(UUID.randomUUID()).clientName(name).status(status)
                .countryName("India").countryCode("IN").build()).getClientId();
        em.flush();
        return id;
    }

    @Test
    void customerOptionsListOnlyActiveClientsThatHaveIssuedArActivity() {
        UUID dormant = client("Dormant Holdings", RecordStatus.ACTIVE);      // active, never invoiced
        UUID retired = client("Retired Partners", RecordStatus.INACTIVE);    // invoiced, but not active
        UUID suspended = client("Suspended Co", RecordStatus.SUSPENDED);

        invoice(acmeId, InvoiceStatus.SENT, PERIOD_START, TODAY, INR, "100.00");
        invoice(retired, InvoiceStatus.SENT, PERIOD_START, TODAY, INR, "100.00");
        invoice(suspended, InvoiceStatus.SENT, PERIOD_START, TODAY, INR, "100.00");
        em.clear();

        assertThat(service.getCustomerOptions())
                .extracting(FinanceCustomerOptionDto::getId)
                .containsExactly(acmeId)
                .doesNotContain(dormant, retired, suspended);
    }

    @Test
    void aClientWhoseOnlyInvoiceIsUnissuedIsNotOffered() {
        // Every figure on the dashboard counts issued invoices only, so picking
        // this client would have returned a blank page.
        invoice(globexId, InvoiceStatus.GENERATED, PERIOD_START, TODAY, INR, "500.00");
        em.clear();

        assertThat(service.getCustomerOptions())
                .extracting(FinanceCustomerOptionDto::getId)
                .doesNotContain(globexId);
    }

    @Test
    void aRenamedClientIsOfferedOnceUnderItsCurrentName() {
        // Two invoices carrying the name as it stood when each was raised.
        invoice(acmeId, InvoiceStatus.SENT, LocalDate.of(2026, 4, 1), TODAY, INR, "100.00");
        invoice(acmeId, InvoiceStatus.SENT, PERIOD_START, TODAY, INR, "100.00");
        Client acme = em.find(Client.class, acmeId);
        acme.setClientName("Acme Industries");
        em.persist(acme);
        em.flush();
        em.clear();

        // Reading the stale name off the invoice would give two entries here,
        // both filtering to the same customer.
        assertThat(service.getCustomerOptions())
                .extracting(FinanceCustomerOptionDto::getName)
                .containsExactly("Acme Industries");
    }

    @Test
    void customerOptionsIncludeAClientBilledOnlyInAForeignCurrency() {
        // Their figures convert into the reporting currency, so the dashboard
        // has something to show for them and the filter must offer them.
        invoice(globexId, InvoiceStatus.SENT, PERIOD_START, TODAY, USD, "900.00");
        em.clear();

        assertThat(service.getCustomerOptions())
                .extracting(FinanceCustomerOptionDto::getId)
                .contains(globexId);
    }

    private static FinanceAgingBucketDto bucket(ArFinanceOverviewDto dto, String key) {
        return dto.getAging().stream().filter(b -> b.getKey().equals(key)).findFirst().orElseThrow();
    }
}
