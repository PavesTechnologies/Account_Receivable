package com.AccountReceivableManagement.operations;

import com.AccountReceivableManagement.config.properties.AutomaticBillingSchedulerProperties;
import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.OperationsMonitoringProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.dto.operations.ReconciliationReportDto;
import com.AccountReceivableManagement.dto.operations.ReconciliationReportDto.CheckResult;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.payment.Payment;
import com.AccountReceivableManagement.entity.payment.PaymentAllocation;
import com.AccountReceivableManagement.entity.payment.PaymentReversal;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.operations.ReconciliationCheck;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.payment.PaymentReversalStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.repo.automatic_billing.AutomaticBillingRunRepository;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.incoming_email.IncomingEmailAttachmentRepository;
import com.AccountReceivableManagement.repo.incoming_email.PaymentConfirmationRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.operations.OperationsReportRepository;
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
import com.AccountReceivableManagement.service_Imple.operations.OperationsReportServiceImpl;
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
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 7 payment reconciliation checks against a real (H2, MySQL mode) database: a clean Payment Tracking
 * lifecycle produces no finding, each deliberately introduced discrepancy is reported by exactly its check, the
 * age cut-offs keep legitimate temporary states out, and the report never changes a record.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:payment_reconciliation;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PaymentReconciliationTest {

    private static final UUID CUSTOMER = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.now();
    private static final Set<ReconciliationCheck> PAYMENT_CHECKS = EnumSet.of(
            ReconciliationCheck.RECEIVABLE_BALANCE_UNEXPECTED, ReconciliationCheck.RECEIVABLE_BALANCE_VS_ALLOCATIONS,
            ReconciliationCheck.RECEIVABLE_STATUS_INCONSISTENT, ReconciliationCheck.PAYMENT_OVER_ALLOCATED,
            ReconciliationCheck.ALLOCATION_ON_UNPOSTED_PAYMENT, ReconciliationCheck.ALLOCATION_CURRENCY_MISMATCH,
            ReconciliationCheck.UNAPPLIED_CASH_AGED, ReconciliationCheck.REVERSAL_PENDING_TOO_LONG);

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
    @Autowired private AutomaticBillingRunRepository runRepository;

    private TransactionTemplate tx;
    private PaymentProperties paymentProperties;
    private PaymentService payments;
    private OperationsMonitoringProperties properties;
    private OperationsReportServiceImpl reports;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        ClientRepository clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv ->
                Optional.of(Client.builder().clientId(inv.getArgument(0)).clientName("Acme").build()));
        FinancialActionAuthorizer authorizer = mock(FinancialActionAuthorizer.class);
        Actor actor = new Actor(1L, "fm@example.com");
        when(authorizer.currentActor()).thenReturn(actor);
        when(authorizer.requirePermission(any())).thenReturn(actor);
        CurrencyMasterRepository currencies = mock(CurrencyMasterRepository.class);
        when(currencies.findByCurrencyCodeIgnoreCase(anyString()))
                .thenAnswer(inv -> Optional.of(CurrencyMaster.builder().currencyCode(inv.getArgument(0)).build()));
        paymentProperties = new PaymentProperties();
        payments = new PaymentService(paymentRepository, allocationRepository, reversalRepository, eventRepository,
                documentRepository, receivableRepository, confirmationRepository, invoiceRepository, clients, currencies,
                authorizer, paymentProperties, new ImapProperties(),
                new IncomingEmailViews(invoiceRepository, attachmentRepository));

        OperationsReportRepository queries = new OperationsReportRepository();
        ReflectionTestUtils.setField(queries, "entityManager", em);
        properties = new OperationsMonitoringProperties();
        reports = new OperationsReportServiceImpl(queries, runRepository, properties,
                new AutomaticBillingSchedulerProperties());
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

    private Receivable receivable(String number, String amount, String currency) {
        return tx.execute(s -> {
            Invoice invoice = invoiceRepository.save(Invoice.builder().invoiceNumber(number).clientId(CUSTOMER)
                    .clientName("Acme").projectId(1L).billingPeriodStart(TODAY.minusDays(60))
                    .billingPeriodEnd(TODAY.minusDays(31)).currencyCode(currency).subtotal(new BigDecimal(amount))
                    .totalTaxAmount(BigDecimal.ZERO).grandTotal(new BigDecimal(amount)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(TODAY.minusDays(30)).dueDate(TODAY).generatedAt(LocalDateTime.now())
                    .status(InvoiceStatus.SENT).build());
            return receivableRepository.save(Receivable.builder().invoice(invoice).invoiceNumber(number)
                    .clientId(CUSTOMER).clientName("Acme").projectId(1L).currencyCode(currency)
                    .invoiceDate(invoice.getInvoiceDate()).dueDate(invoice.getDueDate()).invoiceAmount(new BigDecimal(amount))
                    .outstandingBalance(new BigDecimal(amount)).status(ReceivableStatus.OUTSTANDING).build());
        });
    }

    /** A payment written directly (not through Payment Tracking), posted {@code postedDaysAgo} days ago. */
    private Payment payment(String amount, String currency, PaymentStatus status, int postedDaysAgo) {
        return tx.execute(s -> paymentRepository.save(Payment.builder().clientId(CUSTOMER).clientName("Acme")
                .paymentDate(TODAY.minusDays(postedDaysAgo)).amount(new BigDecimal(amount)).currencyCode(currency)
                .paymentMethod(PaymentMethod.BANK_TRANSFER).transactionReference("UTR-" + UUID.randomUUID())
                .status(status).postedAt(LocalDateTime.now().minusDays(postedDaysAgo)).build()));
    }

    private PaymentAllocation allocate(Payment payment, Receivable receivable, String amount) {
        return tx.execute(s -> allocationRepository.save(PaymentAllocation.builder().paymentId(payment.getPaymentId())
                .invoiceId(receivable.getInvoice().getInvoiceId()).receivableId(receivable.getReceivableId())
                .invoiceNumber(receivable.getInvoiceNumber()).amount(new BigDecimal(amount))
                .status(PaymentAllocationStatus.ACTIVE).allocatedBy("fe@example.com")
                .allocatedAt(LocalDateTime.now()).build()));
    }

    /** Sets a receivable's stored balance and status as an out-of-band change would. */
    private void store(Receivable receivable, String outstanding, ReceivableStatus status) {
        tx.executeWithoutResult(s -> em.createQuery("update Receivable r set r.outstandingBalance = :o, r.status = :st "
                        + "where r.receivableId = :id").setParameter("o", new BigDecimal(outstanding))
                .setParameter("st", status).setParameter("id", receivable.getReceivableId()).executeUpdate());
    }

    private void pendingReversal(Payment payment, Duration requestedAgo) {
        tx.executeWithoutResult(s -> reversalRepository.save(PaymentReversal.builder().paymentId(payment.getPaymentId())
                .activeKey(payment.getPaymentId()).reason("Cheque bounced").status(PaymentReversalStatus.PENDING_APPROVAL)
                .requestedBy("fe@example.com").requestedByUserId(2L)
                .requestedAt(LocalDateTime.now().minus(requestedAgo)).build()));
    }

    /** Runs the report in a read-only transaction, as the service's @Transactional(readOnly = true) proxy does. */
    private ReconciliationReportDto reconcile() {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        return readOnly.execute(s -> reports.reconcile());
    }

    private Map<ReconciliationCheck, CheckResult> paymentChecks(ReconciliationReportDto report) {
        return report.checks().stream().filter(c -> PAYMENT_CHECKS.contains(c.check()))
                .collect(Collectors.toMap(CheckResult::check, Function.identity()));
    }

    private static Set<UUID> ids(CheckResult result) {
        return result.findings().stream().map(ReconciliationReportDto.Finding::recordId).collect(Collectors.toSet());
    }

    /** Every receivable, payment, allocation and reversal as a comparable row. */
    private List<String> financialState() {
        return tx.execute(s -> {
            List<String> rows = new java.util.ArrayList<>();
            em.createQuery("select r.receivableId, r.outstandingBalance, r.status, r.invoiceAmount from Receivable r",
                    Object[].class).getResultList().forEach(r -> rows.add("R" + java.util.Arrays.toString(r)));
            em.createQuery("select p.paymentId, p.status, p.amount from Payment p", Object[].class).getResultList()
                    .forEach(r -> rows.add("P" + java.util.Arrays.toString(r)));
            em.createQuery("select a.paymentAllocationId, a.status, a.amount from PaymentAllocation a", Object[].class)
                    .getResultList().forEach(r -> rows.add("A" + java.util.Arrays.toString(r)));
            em.createQuery("select v.paymentReversalId, v.status from PaymentReversal v", Object[].class)
                    .getResultList().forEach(r -> rows.add("V" + java.util.Arrays.toString(r)));
            rows.sort(null);
            return rows;
        });
    }

    // ================================================================ tests

    @Test
    void cleanPaymentLifecycle_producesNoFinding_inAnyCheck() {
        Receivable a = receivable("C-1", "1000.00", "INR");
        Receivable b = receivable("C-2", "500.00", "INR");
        // Partial, full, unallocate, reverse and a pending reversal - all through Payment Tracking.
        UUID p1 = tx.execute(s -> payments.create(new PaymentDtos.PaymentRequest(CUSTOMER, new BigDecimal("700.00"), "INR",
                TODAY, null, PaymentMethod.BANK_TRANSFER, null, "UTR-1", null, null, null, null))).payment().paymentId();
        tx.execute(s -> payments.post(p1, new PaymentDtos.PostRequest(List.of(
                new PaymentDtos.AllocationLine(a.getInvoice().getInvoiceId(), new BigDecimal("400.00")),
                new PaymentDtos.AllocationLine(b.getInvoice().getInvoiceId(), new BigDecimal("300.00"))), null)));
        UUID allocationToB = allocationRepository.findByPaymentIdOrderByAllocatedAtAsc(p1).stream()
                .filter(x -> x.getReceivableId().equals(b.getReceivableId())).findFirst().orElseThrow()
                .getPaymentAllocationId();
        tx.execute(s -> payments.unallocate(p1, allocationToB, "Wrong invoice"));
        UUID p2 = tx.execute(s -> payments.create(new PaymentDtos.PaymentRequest(CUSTOMER, new BigDecimal("600.00"), "INR",
                TODAY, null, PaymentMethod.BANK_TRANSFER, null, "UTR-2", null, null, null, null))).payment().paymentId();
        tx.execute(s -> payments.post(p2, new PaymentDtos.PostRequest(List.of(
                new PaymentDtos.AllocationLine(a.getInvoice().getInvoiceId(), new BigDecimal("600.00"))), null)));
        tx.execute(s -> payments.requestReversal(p2, "Bounced"));
        paymentProperties.setReversalApprovalRequired(true);
        tx.execute(s -> payments.requestReversal(p1, "Duplicate entry"));   // pending, within the cut-off

        ReconciliationReportDto report = reconcile();

        // The billing-chain checks see these minimal invoices (no billing source or lines) and are covered on a real
        // pipeline by OperationsMonitoringAndReconciliationTest; here every payment and receivable check is clean.
        assertThat(report.checksExecuted()).isEqualTo(ReconciliationCheck.values().length);
        assertThat(paymentChecks(report)).hasSize(PAYMENT_CHECKS.size());
        assertThat(paymentChecks(report).values())
                .allSatisfy(c -> assertThat(c.findingCount()).as(c.check().name()).isZero());
    }

    @Test
    void eachDiscrepancy_isReportedByItsCheck_withSeverityOwnerAndCorrectiveAction() {
        // Balance changed out of band (no allocation behind it): balance and status checks.
        Receivable edited = receivable("D-1", "1000.00", "INR");
        store(edited, "950.00", ReceivableStatus.OUTSTANDING);
        // Status changed out of band, balance consistent: status check only.
        Receivable settledFlag = receivable("D-2", "300.00", "INR");
        store(settledFlag, "300.00", ReceivableStatus.SETTLED);
        // Impossible balance: above the invoice amount.
        Receivable above = receivable("D-3", "200.00", "INR");
        store(above, "250.00", ReceivableStatus.OUTSTANDING);
        // Payment of 100 with 150 applied (receivable consistent with what was applied).
        Receivable target = receivable("D-4", "1000.00", "INR");
        Payment over = payment("100.00", "INR", PaymentStatus.POSTED, 1);
        allocate(over, target, "150.00");
        store(target, "850.00", ReceivableStatus.PARTIALLY_PAID);
        // Active allocation of a reversed payment (balance correctly ignores it).
        Receivable untouched = receivable("D-5", "400.00", "INR");
        Payment reversed = payment("400.00", "INR", PaymentStatus.REVERSED, 2);
        allocate(reversed, untouched, "400.00");
        // USD payment applied to an INR invoice.
        Receivable inr = receivable("D-6", "100.00", "INR");
        Payment usd = payment("100.00", "USD", PaymentStatus.POSTED, 1);
        allocate(usd, inr, "100.00");
        store(inr, "0.00", ReceivableStatus.SETTLED);

        List<String> before = financialState();
        ReconciliationReportDto report = reconcile();
        assertThat(financialState()).as("reconciliation must not modify records").isEqualTo(before);

        Map<ReconciliationCheck, CheckResult> checks = paymentChecks(report);
        assertThat(ids(checks.get(ReconciliationCheck.RECEIVABLE_BALANCE_VS_ALLOCATIONS)))
                .containsExactlyInAnyOrder(edited.getReceivableId(), above.getReceivableId());
        assertThat(ids(checks.get(ReconciliationCheck.RECEIVABLE_STATUS_INCONSISTENT)))
                .containsExactlyInAnyOrder(edited.getReceivableId(), settledFlag.getReceivableId());
        assertThat(ids(checks.get(ReconciliationCheck.RECEIVABLE_BALANCE_UNEXPECTED)))
                .containsExactly(above.getReceivableId());
        assertThat(ids(checks.get(ReconciliationCheck.PAYMENT_OVER_ALLOCATED))).containsExactly(over.getPaymentId());
        assertThat(ids(checks.get(ReconciliationCheck.ALLOCATION_ON_UNPOSTED_PAYMENT)))
                .containsExactly(reversed.getPaymentId());
        assertThat(ids(checks.get(ReconciliationCheck.ALLOCATION_CURRENCY_MISMATCH))).containsExactly(usd.getPaymentId());

        CheckResult balance = checks.get(ReconciliationCheck.RECEIVABLE_BALANCE_VS_ALLOCATIONS);
        assertThat(balance.findings()).filteredOn(f -> f.recordId().equals(edited.getReceivableId())).singleElement()
                .satisfies(f -> {
                    assertThat(f.expected()).isEqualTo("outstanding 1000.00");
                    assertThat(f.actual()).isEqualTo("outstanding 950.00");
                    assertThat(f.reference()).isEqualTo("D-1");
                });
        assertThat(checks.values()).allSatisfy(c -> {
            assertThat(c.severity()).isEqualTo(c.check().getSeverity());
            assertThat(c.owner()).isNotNull();
            assertThat(c.correctiveAction()).isNotBlank();
            assertThat(c.businessImpact()).isNotBlank();
        });
        assertThat(checks.get(ReconciliationCheck.RECEIVABLE_BALANCE_VS_ALLOCATIONS).severity())
                .isEqualTo(ReconciliationCheck.Severity.CRITICAL);
        assertThat(report.highOrCriticalFindings()).isGreaterThanOrEqualTo(6);
    }

    @Test
    void unappliedCash_isReportedOnlyPastTheConfiguredAge() {
        Receivable r = receivable("U-1", "1000.00", "INR");
        Payment old = payment("500.00", "INR", PaymentStatus.POSTED, 40);
        Payment recent = payment("500.00", "INR", PaymentStatus.POSTED, 5);
        Payment oldButApplied = payment("300.00", "INR", PaymentStatus.POSTED, 60);
        allocate(oldButApplied, r, "300.00");
        Payment oldPartlyApplied = payment("300.00", "INR", PaymentStatus.POSTED, 45);
        allocate(oldPartlyApplied, r, "100.00");
        store(r, "600.00", ReceivableStatus.PARTIALLY_PAID);
        payment("900.00", "INR", PaymentStatus.DRAFT, 90);

        CheckResult aged = paymentChecks(reconcile()).get(ReconciliationCheck.UNAPPLIED_CASH_AGED);
        assertThat(ids(aged)).containsExactlyInAnyOrder(old.getPaymentId(), oldPartlyApplied.getPaymentId());
        assertThat(aged.findings()).filteredOn(f -> f.recordId().equals(oldPartlyApplied.getPaymentId()))
                .singleElement().satisfies(f -> assertThat(f.actual()).startsWith("200.00 INR unapplied since"));
        assertThat(recent.getPaymentId()).isNotIn(ids(aged));

        properties.getReconciliation().setUnappliedCashAgeDays(3);
        assertThat(ids(paymentChecks(reconcile()).get(ReconciliationCheck.UNAPPLIED_CASH_AGED)))
                .contains(recent.getPaymentId());
    }

    @Test
    void pendingReversal_isReportedOnlyPastTheConfiguredTime() {
        Payment slow = payment("100.00", "INR", PaymentStatus.POSTED, 10);
        Payment fresh = payment("100.00", "INR", PaymentStatus.POSTED, 10);
        pendingReversal(slow, Duration.ofDays(4));
        pendingReversal(fresh, Duration.ofHours(6));

        CheckResult pending = paymentChecks(reconcile()).get(ReconciliationCheck.REVERSAL_PENDING_TOO_LONG);
        assertThat(ids(pending)).containsExactly(slow.getPaymentId());

        properties.getReconciliation().setReversalPendingThreshold(Duration.ofHours(1));
        assertThat(ids(paymentChecks(reconcile()).get(ReconciliationCheck.REVERSAL_PENDING_TOO_LONG)))
                .containsExactlyInAnyOrder(slow.getPaymentId(), fresh.getPaymentId());
    }

    @Test
    void thresholdDefaults_areReportingCutOffs() {
        OperationsMonitoringProperties defaults = new OperationsMonitoringProperties();
        assertThat(defaults.getReconciliation().getUnappliedCashAgeDays()).isEqualTo(30);
        assertThat(defaults.getReconciliation().getReversalPendingThreshold()).isEqualTo(Duration.ofDays(3));
    }
}
