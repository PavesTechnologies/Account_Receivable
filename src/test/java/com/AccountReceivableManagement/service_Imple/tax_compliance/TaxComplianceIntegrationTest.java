package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceTaxComponent;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction;
import com.AccountReceivableManagement.entity.tax_compliance.InvoiceTaxSnapshot;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxApplicabilityType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.Form26asEntryStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstRegistrationType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstReturnStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstSupplyCategory;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstTreatment;
import com.AccountReceivableManagement.entity_enums.tax_compliance.LutVerificationStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsCalculationBasis;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsReconciliationStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsThresholdType;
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
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import com.AccountReceivableManagement.repo.tax_compliance.*;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailViews;
import com.AccountReceivableManagement.service_Imple.payment.PaymentService;
import com.AccountReceivableManagement.service_Imple.receivable_reporting.ReceivableReportingService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * GST, TDS and LUT compliance against a real (H2, MySQL mode) database with real invoices, receivables, payments and
 * the real PaymentService / reporting: configuration maker-checker, GST determination, invoice snapshots, expected
 * TDS, payment settlement with TDS (the mandatory end-to-end scenario), partial / TDS-only / duplicate / invalid
 * TDS, reversal, outstanding and aging, Form 16A and 26AS reconciliation, GSTR-1 preparation. Only the client master,
 * currencies and the authenticated user are stubbed.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:tax_compliance;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class TaxComplianceIntegrationTest {

    private static final UUID CLIENT = UUID.randomUUID();
    private static final UUID EXPORT_CLIENT = UUID.randomUUID();
    private static final String TAN = "SYNZ00001Z";
    private static final String PAN = "SYNZC0001Z";
    private static final String CUSTOMER_GSTIN_KA = gstin("29", PAN);
    private static final String CUSTOMER_GSTIN_MH = gstin("27", PAN);
    private static final String COMPANY_GSTIN = gstin("29", "SYNZS0001Z");
    private static final LocalDate INVOICE_DATE = LocalDate.now().minusDays(10);

    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentAllocationRepository allocationRepository;
    @Autowired private PaymentReversalRepository reversalRepository;
    @Autowired private PaymentEventRepository eventRepository;
    @Autowired private PaymentDocumentRepository documentRepository;
    @Autowired private ReceivableRepository receivableRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private PaymentConfirmationRepository confirmationRepository;
    @Autowired private IncomingEmailAttachmentRepository attachmentRepository;
    @Autowired private TaxCalculationRepository taxCalculationRepository;
    @Autowired private TdsSectionRepository tdsSectionRepository;
    @Autowired private CompanyGstRegistrationRepository registrationRepository;
    @Autowired private SacCodeRepository sacCodeRepository;
    @Autowired private GstRateConfigurationRepository gstRateRepository;
    @Autowired private LutRegistrationRepository lutRepository;
    @Autowired private CustomerTaxProfileRepository profileRepository;
    @Autowired private TaxDocumentRepository taxDocumentRepository;
    @Autowired private TaxAuditEventRepository taxAuditRepository;
    @Autowired private InvoiceTaxSnapshotRepository snapshotRepository;
    @Autowired private InvoiceExpectedTdsRepository expectedTdsRepository;
    @Autowired private CustomerTdsDeductionRepository deductionRepository;
    @Autowired private CustomerTdsCertificateRepository certificateRepository;
    @Autowired private Form26asImportRepository importRepository;
    @Autowired private Form26asEntryRepository entryRepository;
    @Autowired private GstReturnPeriodRepository periodRepository;
    @Autowired private com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository billingScheduleRepository;
    @Autowired private com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository billingSnapshotRepository;
    @Autowired private com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository billingConfigurationRepository;
    @Autowired private com.AccountReceivableManagement.repo.currency.ExchangeRateRecordRepository exchangeRateRepository;
    @Autowired private com.AccountReceivableManagement.repo.receivable.ReceivableAdjustmentRepository adjustmentRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private EntityManager em;

    private TransactionTemplate tx;
    private TaxComplianceProperties properties;
    private TaxComplianceConfigurationService config;
    private GstDeterminationService determination;
    private InvoiceTaxReviewService review;
    private TdsSettlementService tds;
    private TdsReconciliationService reconciliation;
    private GstReportingService gst;
    private PaymentService payments;
    private ReceivableReportingService reporting;
    private com.AccountReceivableManagement.service_Imple.receivable.ReceivableAdjustmentService adjustments;

    private final Actor executive = new Actor(1L, "fe@example.com");
    private final Actor manager = new Actor(2L, "fm@example.com");
    private Actor current;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        properties = new TaxComplianceProperties();
        current = executive;

        ClientRepository clients = mock(ClientRepository.class);
        when(clients.findById(any())).thenAnswer(inv -> Optional.of(Client.builder()
                .clientId(inv.getArgument(0)).clientName("Client Ltd").build()));
        CurrencyMasterRepository currencies = mock(CurrencyMasterRepository.class);
        when(currencies.findByCurrencyCodeIgnoreCase(anyString())).thenAnswer(inv ->
                Optional.of(CurrencyMaster.builder().currencyCode(inv.getArgument(0)).build()));

        FinancialActionAuthorizer authorizer = mock(FinancialActionAuthorizer.class);
        when(authorizer.currentActor()).thenAnswer(inv -> current);
        Set<FinancialAction> managerOnly = Set.of(FinancialAction.PAYMENT_APPROVAL,
                FinancialAction.TAX_CONFIGURATION_APPROVAL, FinancialAction.GST_RETURN_FILING);
        when(authorizer.requirePermission(any())).thenAnswer(inv -> {
            if (managerOnly.contains((FinancialAction) inv.getArgument(0)) && current != manager) {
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

        TaxAuditService audit = new TaxAuditService(taxAuditRepository, taxDocumentRepository, new ImapProperties());
        config = new TaxComplianceConfigurationService(tdsSectionRepository, registrationRepository, sacCodeRepository,
                gstRateRepository, lutRepository, profileRepository, clients, authorizer, audit, properties);
        determination = new GstDeterminationService(config, properties);
        review = new InvoiceTaxReviewService(invoiceRepository, taxCalculationRepository, snapshotRepository,
                expectedTdsRepository, determination, config, properties, audit, billingScheduleRepository,
                billingSnapshotRepository, billingConfigurationRepository,
                new com.AccountReceivableManagement.service_Imple.currency.CurrencyConversionService(
                        exchangeRateRepository,
                        new com.AccountReceivableManagement.config.properties.ExchangeRateProperties()));
        payments = new PaymentService(paymentRepository, allocationRepository, reversalRepository, eventRepository,
                documentRepository, receivableRepository, confirmationRepository, invoiceRepository, clients,
                currencies, authorizer, new PaymentProperties(), new ImapProperties(),
                new IncomingEmailViews(invoiceRepository, attachmentRepository));
        PaymentService paymentTarget = payments;
        org.springframework.beans.factory.ObjectProvider<PaymentService> paymentProvider =
                new org.springframework.beans.factory.ObjectProvider<>() {
                    @Override
                    public PaymentService getObject() {
                        return paymentTarget;
                    }

                    @Override
                    public PaymentService getObject(Object... args) {
                        return paymentTarget;
                    }

                    @Override
                    public PaymentService getIfAvailable() {
                        return paymentTarget;
                    }

                    @Override
                    public PaymentService getIfUnique() {
                        return paymentTarget;
                    }
                };
        tds = new TdsSettlementService(deductionRepository, receivableRepository, paymentRepository,
                allocationRepository, invoiceRepository, config, properties, authorizer, audit, paymentProvider, review);
        payments.setTdsSettlement(tds);
        adjustments = new com.AccountReceivableManagement.service_Imple.receivable.ReceivableAdjustmentService(
                adjustmentRepository, receivableRepository, invoiceRepository, snapshotRepository, periodRepository,
                payments, review, authorizer, audit, properties);
        reconciliation = new TdsReconciliationService(deductionRepository, certificateRepository, importRepository,
                entryRepository, authorizer, audit, properties);
        gst = new GstReportingService(snapshotRepository, periodRepository, registrationRepository, lutRepository,
                authorizer, audit, properties);
        ReceivableReportingRepository reportingRepository = new ReceivableReportingRepository();
        ReflectionTestUtils.setField(reportingRepository, "em", em);
        reporting = transactional(new ReceivableReportingService(reportingRepository, clients));

        // What the test calls runs through the services' own @Transactional boundaries, as in the application.
        config = transactional(config);
        determination = transactional(determination);
        review = transactional(review);
        payments = transactional(payments);
        tds = transactional(tds);
        reconciliation = transactional(reconciliation);
        gst = transactional(gst);
        adjustments = transactional(adjustments);
    }

    @SuppressWarnings("unchecked")
    private <T> T transactional(T target) {
        org.springframework.aop.framework.ProxyFactory factory = new org.springframework.aop.framework.ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new org.springframework.transaction.interceptor.TransactionInterceptor(
                (org.springframework.transaction.TransactionManager) transactionManager,
                new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource()));
        return (T) factory.getProxy();
    }

    @AfterEach
    void tearDown() {
        tx.executeWithoutResult(s -> {
            entryRepository.deleteAll();
            adjustmentRepository.deleteAll();
            exchangeRateRepository.deleteAll();
            importRepository.deleteAll();
            deductionRepository.deleteAll();
            certificateRepository.deleteAll();
            periodRepository.deleteAll();
            expectedTdsRepository.deleteAll();
            snapshotRepository.deleteAll();
            eventRepository.deleteAll();
            allocationRepository.deleteAll();
            reversalRepository.deleteAll();
            paymentRepository.deleteAll();
            receivableRepository.deleteAll();
            invoiceRepository.deleteAll();
            profileRepository.deleteAll();
            lutRepository.deleteAll();
            gstRateRepository.deleteAll();
            sacCodeRepository.deleteAll();
            registrationRepository.deleteAll();
            tdsSectionRepository.deleteAll();
            taxDocumentRepository.deleteAll();
            taxAuditRepository.deleteAll();
        });
    }

    // ================================================================ fixtures

    static String gstin(String state, String pan) {
        String first14 = state + pan + "1Z";
        return first14 + TaxIdentifiers.gstinCheckDigit(first14);
    }

    private <T> T as(Actor actor, Supplier<T> work) {
        Actor previous = current;
        current = actor;
        try {
            return work.get();
        } finally {
            current = previous;
        }
    }

    private UUID approvedSection(String rate, TdsThresholdType threshold, String thresholdAmount, LocalDate from, LocalDate to) {
        UUID id = config.createTdsSection(new TaxComplianceDtos.TdsSectionRequest("194J", "Fees for technical services",
                "Professional / technical services", null, new BigDecimal(rate), new BigDecimal("20"), true,
                thresholdAmount == null ? null : new BigDecimal(thresholdAmount), threshold,
                TdsCalculationBasis.TAXABLE_VALUE_EXCLUDING_GST, true, null, from, to)).tdsSectionId();
        as(manager, () -> config.approveTdsSection(id, "ok"));
        return id;
    }

    /** Approved 194J (10%), company registration in Karnataka (29), SAC 998314 at 18%. */
    private void baseConfiguration() {
        approvedSection("10", TdsThresholdType.NONE, null, LocalDate.of(2020, 4, 1), null);
        UUID reg = config.createRegistration(new TaxComplianceDtos.GstRegistrationRequest(COMPANY_GSTIN, "AR Company Pvt Ltd",
                null, "Karnataka", "29", GstRegistrationType.REGULAR, "998314", true, LocalDate.of(2020, 4, 1), null))
                .gstRegistrationId();
        as(manager, () -> config.approveRegistration(reg, null));
        UUID sac = config.createSacCode(new TaxComplianceDtos.SacCodeRequest("998314", "IT design and development services"))
                .sacCodeId();
        as(manager, () -> config.approveSacCode(sac, null));
        UUID rate = config.createGstRate(new TaxComplianceDtos.GstRateRequest("998314", new BigDecimal("18"),
                new BigDecimal("9"), new BigDecimal("9"), new BigDecimal("18"), BigDecimal.ZERO,
                LocalDate.of(2020, 4, 1), null)).gstRateId();
        as(manager, () -> config.approveGstRate(rate, null));
    }

    private UUID customerProfile(UUID client, GstRegistrationType type, String gstin, String state, String stateName) {
        UUID id = config.createProfile(new TaxComplianceDtos.CustomerTaxProfileRequest(client, type, gstin,
                type == GstRegistrationType.OVERSEAS ? null : PAN, type == GstRegistrationType.OVERSEAS ? null : TAN,
                stateName, state, type == GstRegistrationType.OVERSEAS ? "US" : null, true, null,
                type != GstRegistrationType.OVERSEAS, type == GstRegistrationType.OVERSEAS ? null : "194J",
                null, null, null, null, null, null, null, null, LocalDate.of(2020, 4, 1), null)).customerTaxProfileId();
        as(manager, () -> config.approveProfile(id, null));
        return id;
    }

    private UUID lut(boolean verify) {
        UUID reg = registrationRepository.findAll().get(0).getGstRegistrationId();
        String fy = TaxIdentifiers.financialYear(LocalDate.now());
        LocalDate start = TaxIdentifiers.financialYearStart(fy);
        UUID id = config.createLut(new TaxComplianceDtos.LutRequest("AD290426000123X", reg, fy, start,
                start.plusYears(1).minusDays(1), "DMS/LUT/2026", null)).lutId();
        if (verify) {
            as(manager, () -> config.verifyLut(id, new TaxComplianceDtos.LutVerificationRequest(LutVerificationStatus.VERIFIED, null)));
        }
        as(manager, () -> config.approveLut(id, null));
        return id;
    }

    /** An invoice with CGST/SGST or IGST components; SENT with a receivable when {@code sent}. */
    private UUID invoice(String number, UUID client, String taxable, String cgst, String sgst, String igst,
                         String currency, boolean sent) {
        return tx.execute(s -> {
            BigDecimal taxableAmount = new BigDecimal(taxable);
            BigDecimal tax = new BigDecimal(cgst).add(new BigDecimal(sgst)).add(new BigDecimal(igst));
            Invoice invoice = Invoice.builder()
                    .invoiceNumber(number).clientId(client).clientName("Client Ltd").projectId(23L)
                    .billingPeriodStart(INVOICE_DATE.withDayOfMonth(1)).billingPeriodEnd(INVOICE_DATE)
                    .currencyCode(currency).subtotal(taxableAmount).totalTaxAmount(tax)
                    .grandTotal(taxableAmount.add(tax)).taxCalculationId(UUID.randomUUID())
                    .invoiceDate(INVOICE_DATE).generatedAt(LocalDateTime.now())
                    .status(sent ? InvoiceStatus.SENT : InvoiceStatus.PENDING_APPROVAL).build();
            addComponent(invoice, "CGST", "9", cgst, TaxApplicabilityType.SAME_JURISDICTION);
            addComponent(invoice, "SGST", "9", sgst, TaxApplicabilityType.SAME_JURISDICTION);
            addComponent(invoice, "IGST", "18", igst, TaxApplicabilityType.DIFFERENT_JURISDICTION);
            invoice = invoiceRepository.save(invoice);
            if (sent) {
                receivableRepository.save(Receivable.builder()
                        .invoice(invoice).invoiceNumber(number).clientId(client).clientName("Client Ltd").projectId(23L)
                        .currencyCode(currency).invoiceDate(INVOICE_DATE).dueDate(INVOICE_DATE.plusDays(5))
                        .invoiceAmount(invoice.getGrandTotal()).outstandingBalance(invoice.getGrandTotal())
                        .status(ReceivableStatus.OUTSTANDING).build());
            }
            return invoice.getInvoiceId();
        });
    }

    private static void addComponent(Invoice invoice, String code, String rate, String amount, TaxApplicabilityType type) {
        if (new BigDecimal(amount).signum() == 0) {
            return;
        }
        invoice.getTaxComponents().add(InvoiceTaxComponent.builder().invoice(invoice).taxTypeId(UUID.randomUUID())
                .taxTypeCode(code).taxTypeName(code).appliedRate(new BigDecimal(rate)).taxAmount(new BigDecimal(amount))
                .applicabilityType(type).build());
    }

    private UUID standardInvoice(String number) {
        return invoice(number, CLIENT, "100000", "9000", "9000", "0", "INR", true);
    }

    private UUID postedPayment(String amount, String reference) {
        UUID id = payments.create(new PaymentDtos.PaymentRequest(CLIENT, new BigDecimal(amount), "INR",
                LocalDate.now().minusDays(2), null, PaymentMethod.BANK_TRANSFER, null, reference, null, null, null,
                null)).payment().paymentId();
        payments.post(id, null);
        return id;
    }

    private static TaxComplianceDtos.TdsLine tdsLine(String amount) {
        return new TaxComplianceDtos.TdsLine(new BigDecimal(amount), null, null, null, LocalDate.now().minusDays(2),
                null, null, null);
    }

    private Receivable receivable(UUID invoiceId) {
        return tx.execute(s -> receivableRepository.findByInvoiceId(invoiceId).orElseThrow());
    }

    // ================================================================ Level 1 / 2 - configuration

    @Test
    void tdsSection_isMakerCheckerAndEffectiveDated() {
        UUID id = config.createTdsSection(new TaxComplianceDtos.TdsSectionRequest("194J", "FTS", null, null,
                new BigDecimal("10"), null, true, null, TdsThresholdType.NONE,
                TdsCalculationBasis.TAXABLE_VALUE_EXCLUDING_GST, true, null, LocalDate.of(2020, 4, 1),
                LocalDate.of(2026, 3, 31))).tdsSectionId();
        assertThat(config.tdsSectionOn("194J", LocalDate.of(2025, 1, 1))).as("pending: not usable").isEmpty();
        assertThatThrownBy(() -> config.approveTdsSection(id, null)).isInstanceOf(AccessDeniedException.class);
        UUID self = config.createTdsSection(new TaxComplianceDtos.TdsSectionRequest("194C", "Contracts", null, null,
                new BigDecimal("2"), null, true, null, TdsThresholdType.NONE,
                TdsCalculationBasis.TAXABLE_VALUE_EXCLUDING_GST, true, null, LocalDate.of(2020, 4, 1), null)).tdsSectionId();
        // maker-checker: a manager who made the record cannot approve it
        UUID managersOwn = as(manager, () -> config.createTdsSection(new TaxComplianceDtos.TdsSectionRequest("194H",
                "Commission", null, null, new BigDecimal("5"), null, true, null, TdsThresholdType.NONE,
                TdsCalculationBasis.TAXABLE_VALUE_EXCLUDING_GST, true, null, LocalDate.of(2020, 4, 1), null)).tdsSectionId());
        assertThatThrownBy(() -> as(manager, () -> config.approveTdsSection(managersOwn, null)))
                .isInstanceOf(AccessDeniedException.class);
        as(manager, () -> config.approveTdsSection(id, null));
        as(manager, () -> config.approveTdsSection(self, null));

        // new version from 2026-04-01 at 2%; an overlapping version is refused
        UUID overlapping = config.createTdsSection(new TaxComplianceDtos.TdsSectionRequest("194J", "FTS", null, null,
                new BigDecimal("2"), null, true, null, TdsThresholdType.NONE,
                TdsCalculationBasis.TAXABLE_VALUE_EXCLUDING_GST, true, null, LocalDate.of(2026, 1, 1), null)).tdsSectionId();
        assertThatThrownBy(() -> as(manager, () -> config.approveTdsSection(overlapping, null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("overlaps");
        UUID next = config.createTdsSection(new TaxComplianceDtos.TdsSectionRequest("194J", "FTS", null, null,
                new BigDecimal("2"), null, true, null, TdsThresholdType.NONE,
                TdsCalculationBasis.TAXABLE_VALUE_EXCLUDING_GST, true, null, LocalDate.of(2026, 4, 1), null)).tdsSectionId();
        as(manager, () -> config.approveTdsSection(next, null));

        assertThat(config.tdsSectionOn("194J", LocalDate.of(2026, 3, 31)).orElseThrow().getTdsRate()).isEqualByComparingTo("10");
        assertThat(config.tdsSectionOn("194J", LocalDate.of(2026, 4, 1)).orElseThrow().getTdsRate()).isEqualByComparingTo("2");
        assertThatThrownBy(() -> config.updateTdsSection(id, null)).isInstanceOf(RuntimeException.class);
        assertThat(config.getTdsSection(id).history()).extracting(TaxComplianceDtos.AuditEventView::action)
                .containsExactly("CREATED", "APPROVED");
    }

    @Test
    void customerProfile_validatesIdentityBeforeUse() {
        baseConfiguration();
        assertThatThrownBy(() -> config.createProfile(new TaxComplianceDtos.CustomerTaxProfileRequest(CLIENT,
                GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, PAN, TAN, "Maharashtra", "27", null, true, null,
                true, "194J", null, null, null, null, null, null, null, null, LocalDate.of(2020, 4, 1), null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("state code");
        assertThatThrownBy(() -> config.createProfile(new TaxComplianceDtos.CustomerTaxProfileRequest(CLIENT,
                GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, PAN, null, "Karnataka", "29", null, true, null,
                true, "194J", null, null, null, null, null, null, null, null, LocalDate.of(2020, 4, 1), null)))
                .as("TDS needs the deductor TAN").isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        assertThatThrownBy(() -> config.createProfile(new TaxComplianceDtos.CustomerTaxProfileRequest(CLIENT,
                GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, PAN, TAN, "Karnataka", "29", null, true, null,
                true, "194J", new BigDecimal("5"), null, null, null, null, null, null, null, LocalDate.of(2020, 4, 1), null)))
                .as("an override needs its authority").isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        assertThat(config.profileOn(CLIENT, LocalDate.now())).isPresent();
    }

    // ================================================================ Level 3 - GST determination

    @Test
    void gst_intraStateIsCgstPlusSgst() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        GstDetermination d = determination.determine(CLIENT, LocalDate.now(), null, null).orElseThrow();
        TaxComplianceDtos.GstBreakdown b = determination.breakdown(d, new BigDecimal("100000"));
        assertThat(b.treatment()).isEqualTo(GstTreatment.INTRA_STATE);
        assertThat(b.supplyCategory()).isEqualTo(GstSupplyCategory.B2B);
        assertThat(b.cgstAmount()).isEqualByComparingTo("9000");
        assertThat(b.sgstAmount()).isEqualByComparingTo("9000");
        assertThat(b.igstAmount()).isEqualByComparingTo("0");
        assertThat(b.grandTotal()).isEqualByComparingTo("118000");
        assertThat(d.applicability()).isEqualTo(TaxApplicabilityType.SAME_JURISDICTION);
        assertThat(d.rateFor("IGST", properties)).contains(BigDecimal.ZERO);
    }

    @Test
    void gst_interStateIsIgst() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_MH, "27", "Maharashtra");
        TaxComplianceDtos.GstBreakdown b = determination.breakdown(
                determination.determine(CLIENT, LocalDate.now(), null, null).orElseThrow(), new BigDecimal("100000"));
        assertThat(b.treatment()).isEqualTo(GstTreatment.INTER_STATE);
        assertThat(b.placeOfSupplyStateCode()).isEqualTo("27");
        assertThat(b.igstAmount()).isEqualByComparingTo("18000");
        assertThat(b.cgstAmount().add(b.sgstAmount())).isEqualByComparingTo("0");
    }

    @Test
    void gst_notDeterminedWithoutContext_andRefusedWithoutRate() {
        assertThat(determination.determine(CLIENT, LocalDate.now(), null, null)).as("no configuration: legacy path").isEmpty();
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        assertThatThrownBy(() -> determination.determine(CLIENT, LocalDate.now(), "998315", null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("no approved GST rate");
    }

    @Test
    void lut_zeroRatesExportOnlyWhileValidAndVerified() {
        baseConfiguration();
        customerProfile(EXPORT_CLIENT, GstRegistrationType.OVERSEAS, null, null, null);
        UUID unverified = lut(false);
        GstDetermination withoutLut = determination.determine(EXPORT_CLIENT, LocalDate.now(), null, null).orElseThrow();
        assertThat(withoutLut.treatment()).as("unverified LUT is not used").isEqualTo(GstTreatment.EXPORT_WITH_IGST);
        assertThat(withoutLut.igstRate()).isEqualByComparingTo("18");
        assertThat(withoutLut.placeOfSupplyStateCode()).isEqualTo("96");

        as(manager, () -> config.verifyLut(unverified, new TaxComplianceDtos.LutVerificationRequest(LutVerificationStatus.VERIFIED, null)));
        GstDetermination underLut = determination.determine(EXPORT_CLIENT, LocalDate.now(), null, null).orElseThrow();
        assertThat(underLut.treatment()).isEqualTo(GstTreatment.EXPORT_UNDER_LUT);
        assertThat(underLut.category()).isEqualTo(GstSupplyCategory.EXPWOP);
        assertThat(underLut.totalRate()).isEqualByComparingTo("0");
        assertThat(config.getLut(unverified).validityState()).isIn("VALID", "EXPIRING_SOON");

        LocalDate nextYear = TaxIdentifiers.financialYearStart(TaxIdentifiers.financialYear(LocalDate.now())).plusYears(1);
        assertThat(determination.determine(EXPORT_CLIENT, nextYear, null, null).orElseThrow().treatment())
                .as("LUT expired").isEqualTo(GstTreatment.EXPORT_WITH_IGST);

        // a domestic customer is never zero-rated by an LUT
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        assertThat(determination.determine(CLIENT, LocalDate.now(), null, null).orElseThrow().treatment())
                .isEqualTo(GstTreatment.INTRA_STATE);
    }

    // ================================================================ Level 3/4 - snapshot and expected TDS

    @Test
    void invoiceReview_snapshotsGstAndExpectedTds_andFreezesAtApproval() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID invoiceId = invoice("INV-REV-1", CLIENT, "100000", "9000", "9000", "0", "INR", false);

        TaxComplianceDtos.InvoiceTaxReview r = review.review(invoiceId);
        assertThat(r.consistent()).isTrue();
        assertThat(r.gst().treatment()).isEqualTo(GstTreatment.INTRA_STATE);
        assertThat(r.gst().sacCode()).isEqualTo("998314");
        assertThat(r.gst().totalGst()).isEqualByComparingTo("18000");
        assertThat(r.gst().grandTotal()).isEqualByComparingTo("118000");
        assertThat(r.expectedTds().expectedAmount()).isEqualByComparingTo("10000");
        assertThat(r.expectedTds().netReceivableIfDeducted()).isEqualByComparingTo("108000");
        assertThat(r.frozen()).isFalse();

        tx.executeWithoutResult(s -> review.freezeForApproval(invoiceId, manager));
        InvoiceTaxSnapshot snapshot = snapshotRepository.findByInvoiceId(invoiceId).orElseThrow();
        assertThat(snapshot.getFrozen()).isTrue();
        assertThat(snapshot.getCalculationSnapshot()).contains("INTRA_STATE");
        assertThat(expectedTdsRepository.findByInvoiceId(invoiceId).orElseThrow().getFrozen()).isTrue();
        // expected TDS is informational: the invoice total is unchanged
        assertThat(invoiceRepository.findById(invoiceId).orElseThrow().getGrandTotal()).isEqualByComparingTo("118000");
    }

    @Test
    void invoiceApproval_isRefusedWhenInvoiceGstContradictsDetermination() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID wrong = invoice("INV-REV-2", CLIENT, "100000", "0", "0", "18000", "INR", false);
        assertThat(review.review(wrong).consistent()).isFalse();
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> review.freezeForApproval(wrong, manager)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("cannot be approved");
    }

    // ================================================================ Level 5 - TDS during payment (mandatory scenario)

    @Test
    void endToEnd_bankReceiptPlusTds_settlesTheInvoiceFully() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID invoiceId = standardInvoice("INV-001");

        UUID paymentId = postedPayment("108000", "UTR-001");
        PaymentDtos.PaymentDetail detail = payments.allocate(paymentId, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(invoiceId, new BigDecimal("108000"), tdsLine("10000"))), "req-1"));

        TaxComplianceDtos.InvoiceSettlement settlement = tds.invoiceSettlement(invoiceId);
        assertThat(settlement.invoiceTotal()).isEqualByComparingTo("118000");
        assertThat(settlement.bankReceived()).isEqualByComparingTo("108000");
        assertThat(settlement.tdsSettled()).isEqualByComparingTo("10000");
        assertThat(settlement.totalSettled()).isEqualByComparingTo("118000");
        assertThat(settlement.outstanding()).isEqualByComparingTo("0");
        assertThat(settlement.settlementStatus()).isEqualTo("FULLY_SETTLED");
        assertThat(settlement.tdsDeductions()).singleElement().satisfies(t -> {
            assertThat(t.reconciliationStatus()).isEqualTo(TdsReconciliationStatus.DEDUCTED_BY_CUSTOMER);
            assertThat(t.evidencePending()).as("pending until tax evidence is received").isTrue();
            assertThat(t.sectionCode()).isEqualTo("194J");
            assertThat(t.customerTan()).isEqualTo(TAN);
            assertThat(t.baseAmount()).isEqualByComparingTo("100000");
            assertThat(t.financialYear()).isEqualTo(TaxIdentifiers.financialYear(LocalDate.now().minusDays(2)));
        });

        Receivable r = receivable(invoiceId);
        assertThat(r.getInvoiceAmount()).as("original invoice total kept").isEqualByComparingTo("118000");
        assertThat(r.getOutstandingBalance()).isEqualByComparingTo("0");
        assertThat(r.getStatus()).isEqualTo(ReceivableStatus.SETTLED);
        assertThat(invoiceRepository.findById(invoiceId).orElseThrow().getGrandTotal()).isEqualByComparingTo("118000");

        // the payment is fully applied with cash only - TDS never consumes bank money
        assertThat(detail.payment().unappliedAmount()).isEqualByComparingTo("0");
        assertThat(detail.tdsDeductions()).hasSize(1);
        PaymentDtos.InvoiceBalance balance = payments.invoiceBalance(invoiceId);
        assertThat(balance.postedAllocatedAmount()).isEqualByComparingTo("108000");
        assertThat(balance.tdsSettledAmount()).isEqualByComparingTo("10000");
        assertThat(balance.paymentStatus()).isEqualTo(PaymentDtos.InvoicePaymentStatus.PAID);

        // TDS receivable visible separately in the ledger
        ReceivableReportingDtos.LedgerSummary ledger = reporting.ledgerSummary(CLIENT);
        assertThat(ledger.currencies()).singleElement().satisfies(c -> {
            assertThat(c.totalOutstanding()).isEqualByComparingTo("0");
            assertThat(c.totalPostedAllocated()).isEqualByComparingTo("108000");
            assertThat(c.totalTdsSettled()).isEqualByComparingTo("10000");
            assertThat(c.fullyPaidInvoices()).isEqualTo(1);
        });
        ReceivableReportingDtos.LedgerPage page = reporting.ledger(CLIENT, null, null, null, null, null, null, 0, 50,
                null, null);
        assertThat(page.transactions().getContent()).extracting(ReceivableReportingDtos.LedgerEntry::transactionType)
                .contains(ReceivableReportingDtos.LedgerTransactionType.TDS_DEDUCTED);
        assertThat(page.transactions().getContent().get(page.transactions().getContent().size() - 1).runningBalance())
                .as("ledger reconciles to zero").isEqualByComparingTo("0");

        // replaying the same request changes nothing
        payments.allocate(paymentId, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(invoiceId, new BigDecimal("108000"), tdsLine("10000"))), "req-1"));
        assertThat(deductionRepository.findAll()).hasSize(1);
    }

    @Test
    void partialSettlement_andTheOutstandingTable() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID inv1 = standardInvoice("INV-001");
        UUID inv2 = standardInvoice("INV-002");
        UUID inv3 = standardInvoice("INV-003");
        UUID paymentId = postedPayment("158000", "UTR-002");
        payments.allocate(paymentId, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(inv1, new BigDecimal("108000"), tdsLine("10000")),
                new PaymentDtos.AllocationLine(inv2, new BigDecimal("50000"), tdsLine("10000"))), null));

        assertThat(receivable(inv1).getOutstandingBalance()).isEqualByComparingTo("0");
        assertThat(receivable(inv2).getOutstandingBalance()).isEqualByComparingTo("58000");
        assertThat(receivable(inv2).getStatus()).isEqualTo(ReceivableStatus.PARTIALLY_PAID);
        assertThat(receivable(inv3).getOutstandingBalance()).isEqualByComparingTo("118000");
        assertThat(tds.invoiceSettlement(inv2).settlementStatus()).isEqualTo("PARTIALLY_SETTLED");

        // aging: only the open amounts age; INV-001 is settled and not overdue
        ReceivableReportingDtos.AgingSummary aging = reporting.agingSummary(reporting.filters(null, CLIENT, null, null,
                null, null, null, null, null, null));
        assertThat(aging.totalsByCurrency()).singleElement().satisfies(t -> {
            assertThat(t.totalOutstanding()).isEqualByComparingTo("176000");
            assertThat(t.invoiceCount()).isEqualTo(2);
        });
        // payment reminders and escalations read Receivable.outstandingBalance; a TDS-settled invoice has none
        assertThat(receivableRepository.findOutstanding(CLIENT, null, null))
                .extracting(Receivable::getInvoiceNumber).containsExactlyInAnyOrder("INV-002", "INV-003");
    }

    @Test
    void tdsOnlySettlement_andItsReversal() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID invoiceId = standardInvoice("INV-010");
        TaxComplianceDtos.TdsDeductionView view = tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null,
                tdsLine("10000"), "tds-only-1"));
        assertThat(view.paymentId()).isNull();
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("108000");
        assertThat(receivable(invoiceId).getStatus()).isEqualTo(ReceivableStatus.PARTIALLY_PAID);
        // idempotent replay
        assertThat(tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null, tdsLine("10000"), "tds-only-1"))
                .tdsDeductionId()).isEqualTo(view.tdsDeductionId());

        tds.reverse(view.tdsDeductionId(), "Recorded on the wrong invoice");
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("118000");
        assertThat(receivable(invoiceId).getStatus()).isEqualTo(ReceivableStatus.OUTSTANDING);
        assertThat(tds.get(view.tdsDeductionId()).reconciliationStatus()).isEqualTo(TdsReconciliationStatus.REVERSED);
        assertThat(tds.history(view.tdsDeductionId())).extracting(TaxComplianceDtos.AuditEventView::action)
                .containsExactly("RECORDED", "REVERSED");
        assertThatThrownBy(() -> tds.reverse(view.tdsDeductionId(), "again"))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
    }

    @Test
    void duplicateTds_isRefused() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID invoiceId = standardInvoice("INV-020");
        UUID p1 = postedPayment("50000", "UTR-020");
        payments.allocate(p1, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(invoiceId, new BigDecimal("50000"), tdsLine("10000"))), null));
        // the same TDS (full base) recorded again - with another payment or alone - is refused
        UUID p2 = postedPayment("58000", "UTR-021");
        assertThatThrownBy(() -> payments.allocate(p2, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(invoiceId, new BigDecimal("48000"), tdsLine("10000"))), null)))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class);
        assertThatThrownBy(() -> tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null, tdsLine("10000"), null)))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class);
        // the failed request changed nothing (transactional)
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("58000");
        assertThat(payments.detail(p2).payment().unappliedAmount()).isEqualByComparingTo("58000");
    }

    @Test
    void invalidTds_isRefused() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID invoiceId = standardInvoice("INV-030");
        UUID payment = postedPayment("118000", "UTR-030");

        // over-allocation: cash + TDS above the outstanding balance
        assertThatThrownBy(() -> payments.allocate(payment, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(invoiceId, new BigDecimal("118000"), tdsLine("10000"))), null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("outstanding");
        // TAN different from the approved profile
        assertThatThrownBy(() -> tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null,
                new TaxComplianceDtos.TdsLine(new BigDecimal("10000"), null, null, "SYNZ00002Z", null, null, null, null), null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("TAN");
        // unknown section
        assertThatThrownBy(() -> tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null,
                new TaxComplianceDtos.TdsLine(new BigDecimal("10000"), null, "194Q", null, null, null, null, null), null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("194Q");
        // variance from 10% of the base without an explanation
        assertThatThrownBy(() -> tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null, tdsLine("12000"), null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("remark");
        // future deduction date
        assertThatThrownBy(() -> tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null,
                new TaxComplianceDtos.TdsLine(new BigDecimal("10000"), null, null, null, LocalDate.now().plusDays(1),
                        null, null, null), null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("future");
        // foreign-currency invoice
        UUID usd = invoice("INV-031", CLIENT, "1000", "0", "0", "0", "USD", true);
        assertThatThrownBy(() -> tds.record(new TaxComplianceDtos.TdsDeductionRequest(usd, null, tdsLine("100"), null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("INR");
        // missing TDS details on a TDS-only request
        assertThatThrownBy(() -> tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null, null, null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        assertThat(deductionRepository.findAll()).isEmpty();
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("118000");

        // a variance with a remark is accepted and flagged
        TaxComplianceDtos.TdsDeductionView varied = tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null,
                new TaxComplianceDtos.TdsLine(new BigDecimal("12000"), null, null, null, null, null, null,
                        "Customer applied 12%; follow-up raised"), null));
        assertThat(varied.rateVarianceAmount()).isEqualByComparingTo("2000");
    }

    @Test
    void customerWhoseProfileSaysNoTds_isRefused() {
        baseConfiguration();
        UUID id = config.createProfile(new TaxComplianceDtos.CustomerTaxProfileRequest(CLIENT, GstRegistrationType.REGULAR,
                CUSTOMER_GSTIN_KA, PAN, null, "Karnataka", "29", null, true, null, false, null, null, null, null, null,
                null, null, null, null, LocalDate.of(2020, 4, 1), null)).customerTaxProfileId();
        as(manager, () -> config.approveProfile(id, null));
        UUID invoiceId = standardInvoice("INV-040");
        assertThatThrownBy(() -> tds.record(new TaxComplianceDtos.TdsDeductionRequest(invoiceId, null,
                new TaxComplianceDtos.TdsLine(new BigDecimal("10000"), null, "194J", TAN, null, null, null, null), null)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("does not apply");
    }

    @Test
    void paymentReversal_reversesItsTds_andUnallocationReversesTheLinkedTds() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID inv1 = standardInvoice("INV-050");
        UUID inv2 = standardInvoice("INV-051");
        UUID payment = postedPayment("108000", "UTR-050");
        payments.allocate(payment, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(inv1, new BigDecimal("108000"), tdsLine("10000"))), null));
        payments.requestReversal(payment, "Cheque bounced");
        assertThat(payments.detail(payment).payment().status()).isEqualTo(PaymentStatus.REVERSED);
        assertThat(receivable(inv1).getOutstandingBalance()).isEqualByComparingTo("118000");
        assertThat(deductionRepository.findAll()).singleElement()
                .satisfies(d -> assertThat(d.getStatus()).isEqualTo(TdsDeductionStatus.REVERSED));
        assertThat(payments.detail(payment).history()).extracting(PaymentDtos.EventView::eventType)
                .contains(com.AccountReceivableManagement.entity_enums.payment.PaymentEventType.TDS_REVERSED);

        UUID payment2 = postedPayment("108000", "UTR-051");
        PaymentDtos.PaymentDetail d = payments.allocate(payment2, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(inv2, new BigDecimal("108000"), tdsLine("10000"))), null));
        payments.unallocate(payment2, d.allocations().get(0).allocationId(), "Wrong invoice");
        assertThat(receivable(inv2).getOutstandingBalance()).isEqualByComparingTo("118000");
        assertThat(deductionRepository.findAll()).allSatisfy(x -> assertThat(x.getStatus()).isEqualTo(TdsDeductionStatus.REVERSED));
        // the TDS of a reversed settlement can be recorded again
        tds.record(new TaxComplianceDtos.TdsDeductionRequest(inv2, null, tdsLine("10000"), null));
        assertThat(receivable(inv2).getOutstandingBalance()).isEqualByComparingTo("108000");
    }

    // ================================================================ Level 7 - reconciliation

    @Test
    void certificateAnd26as_reconcileTheTdsReceivable() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID inv1 = standardInvoice("INV-060");
        UUID inv2 = standardInvoice("INV-061");
        LocalDate date = LocalDate.now().minusDays(2);
        String fy = TaxIdentifiers.financialYear(date);
        String quarter = TaxIdentifiers.quarter(date);
        UUID d1 = tds.record(new TaxComplianceDtos.TdsDeductionRequest(inv1, null, tdsLine("10000"), null)).tdsDeductionId();
        UUID d2 = tds.record(new TaxComplianceDtos.TdsDeductionRequest(inv2, null, tdsLine("10000"), null)).tdsDeductionId();

        // Form 16A for INV-060 only
        TaxComplianceDtos.TdsCertificateView certificate = reconciliation.createCertificate(new TaxComplianceDtos.TdsCertificateRequest(
                CLIENT, "F16A-0001", TAN, "194J", fy, quarter, date, new BigDecimal("10000"), List.of(d1), null));
        assertThat(certificate.differenceAmount()).isEqualByComparingTo("0");
        assertThat(tds.get(d1).reconciliationStatus()).isEqualTo(TdsReconciliationStatus.CERTIFICATE_RECEIVED);
        assertThatThrownBy(() -> reconciliation.createCertificate(new TaxComplianceDtos.TdsCertificateRequest(
                CLIENT, "F16A-0001", TAN, "194J", fy, quarter, date, BigDecimal.ONE, null, null)))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class);

        // 26AS: the TAN / section / quarter total matches AR (20,000), plus one deductor AR does not know
        String csv = TdsReconciliationService.CSV_HEADER + "\n"
                + "Client Ltd," + TAN + ",194J," + date + ",100000,10000,F\n"
                + "Client Ltd," + TAN + ",194J," + date + ",100000,10000,F\n"
                + "\"Other, Ltd\",SYNZ00009Z,194J," + date + ",50000,5000,F\n"
                + "Broken,NOTATAN,194J,not-a-date,1,1,F\n";
        TaxComplianceDtos.Form26asImportView preview = reconciliation.importFile(
                new MockMultipartFile("file", "26as.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)), "FORM_26AS", fy);
        assertThat(preview.totalLines()).isEqualTo(4);
        assertThat(preview.invalidLines()).isEqualTo(1);
        assertThat(preview.entries()).extracting(TaxComplianceDtos.Form26asEntryView::status).containsExactly(
                Form26asEntryStatus.MATCHED, Form26asEntryStatus.MATCHED, Form26asEntryStatus.UNMATCHED,
                Form26asEntryStatus.INVALID);
        assertThat(tds.get(d2).reconciliationStatus()).as("preview changes nothing")
                .isEqualTo(TdsReconciliationStatus.DEDUCTED_BY_CUSTOMER);
        assertThatThrownBy(() -> reconciliation.importFile(new MockMultipartFile("file", "26as.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8)), "FORM_26AS", fy))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class);

        reconciliation.confirmImport(preview.importId());
        assertThat(tds.get(d1).reconciliationStatus()).isEqualTo(TdsReconciliationStatus.RECONCILED);
        assertThat(tds.get(d1).evidencePending()).isFalse();
        assertThat(tds.get(d2).reconciliationStatus()).isEqualTo(TdsReconciliationStatus.REFLECTED_IN_26AS);
        assertThat(reconciliation.unmatchedEntries()).extracting(TaxComplianceDtos.Form26asEntryView::deductorTan)
                .containsExactly("SYNZ00009Z");
        assertThat(tds.history(d1)).extracting(TaxComplianceDtos.AuditEventView::toState)
                .contains("CERTIFICATE_RECEIVED", "RECONCILED");

        // manual reconciliation with a note
        reconciliation.reconcileManually(d2, new TaxComplianceDtos.ManualReconciliationRequest(
                TdsReconciliationStatus.RECONCILED, "Form 16A received by email, verified"));
        assertThat(tds.get(d2).reconciliationStatus()).isEqualTo(TdsReconciliationStatus.RECONCILED);
        assertThat(tds.summary(CLIENT, fy)).singleElement()
                .satisfies(s -> assertThat(s.deductedAmount()).isEqualByComparingTo("20000"));
    }

    @Test
    void form26as_mismatchAndNotReflected() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID inv1 = standardInvoice("INV-070");
        LocalDate date = LocalDate.now().minusDays(2);
        String fy = TaxIdentifiers.financialYear(date);
        UUID d1 = tds.record(new TaxComplianceDtos.TdsDeductionRequest(inv1, null, tdsLine("10000"), null)).tdsDeductionId();
        String csv = TdsReconciliationService.CSV_HEADER + "\nClient Ltd," + TAN + ",194J," + date + ",100000,9000,F\n";
        UUID importId = reconciliation.importFile(new MockMultipartFile("file", "a.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8)), "AIS", fy).importId();
        reconciliation.confirmImport(importId);
        assertThat(tds.get(d1).reconciliationStatus()).isEqualTo(TdsReconciliationStatus.MISMATCHED);

        UUID inv2 = standardInvoice("INV-071");
        UUID d2 = tds.record(new TaxComplianceDtos.TdsDeductionRequest(inv2, null,
                new TaxComplianceDtos.TdsLine(new BigDecimal("10000"), null, null, null, date.minusDays(1), null, null, null),
                null)).tdsDeductionId();
        String other = TdsReconciliationService.CSV_HEADER + "\nSomeone,SYNZ00009Z,194C," + date + ",1000,20,F\n";
        reconciliation.confirmImport(reconciliation.importFile(new MockMultipartFile("file", "b.csv", "text/csv",
                other.getBytes(StandardCharsets.UTF_8)), "FORM_26AS", fy).importId());
        assertThat(tds.get(d2).reconciliationStatus()).isEqualTo(TdsReconciliationStatus.NOT_REFLECTED);
    }

    // ================================================================ Level 8 - GST reporting

    @Test
    void gstr1_isPreparedValidatedAndFiled_fromApprovedInvoices() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        customerProfile(EXPORT_CLIENT, GstRegistrationType.OVERSEAS, null, null, null);
        lut(true);
        UUID domestic = invoice("INV-080", CLIENT, "100000", "9000", "9000", "0", "INR", false);
        UUID export = invoice("INV-081", EXPORT_CLIENT, "50000", "0", "0", "0", "INR", false);
        tx.executeWithoutResult(s -> {
            review.freezeForApproval(domestic, manager);
            review.freezeForApproval(export, manager);
        });
        LocalDate from = INVOICE_DATE.withDayOfMonth(1);
        LocalDate to = INVOICE_DATE.withDayOfMonth(INVOICE_DATE.lengthOfMonth());

        TaxComplianceDtos.OutputGstRegister register = gst.outputRegister(from, to, null, null);
        assertThat(register.lines()).extracting(TaxComplianceDtos.OutputGstLine::treatment)
                .containsExactlyInAnyOrder(GstTreatment.INTRA_STATE, GstTreatment.EXPORT_UNDER_LUT);
        assertThat(register.totalsInr()).singleElement()
                .satisfies(t -> assertThat(t.totalGst()).isEqualByComparingTo("18000"));
        assertThat(gst.sacSummary(from, to, null)).isNotEmpty();
        assertThat(gst.customerSummary(from, to, null)).hasSize(2);
        assertThat(gst.exportChecks(from, to)).singleElement().satisfies(c -> assertThat(c.valid()).isTrue());

        UUID registration = registrationRepository.findAll().get(0).getGstRegistrationId();
        String code = String.format("%02d%d", INVOICE_DATE.getMonthValue(), INVOICE_DATE.getYear());
        UUID period = gst.openPeriod(new TaxComplianceDtos.GstReturnPeriodRequest(registration, code)).gstReturnPeriodId();
        TaxComplianceDtos.GstReturnPeriodView prepared = gst.prepare(period);
        assertThat(prepared.status()).isEqualTo(GstReturnStatus.PREPARED);
        assertThat(prepared.data().sections().get("B2B")).hasSize(1);
        assertThat(prepared.data().sections().get("EXP")).hasSize(1);
        assertThat(gst.validate(period).status()).isEqualTo(GstReturnStatus.VALIDATED);
        assertThatThrownBy(() -> gst.markFiled(period, new TaxComplianceDtos.GstReturnFilingRequest("AA2911260012345", LocalDate.now())))
                .as("filing is the manager's").isInstanceOf(AccessDeniedException.class);
        TaxComplianceDtos.GstReturnPeriodView filed = as(manager, () -> gst.markFiled(period,
                new TaxComplianceDtos.GstReturnFilingRequest("AA2911260012345", LocalDate.now())));
        assertThat(filed.status()).isEqualTo(GstReturnStatus.FILED);
        assertThat(filed.arn()).isEqualTo("AA2911260012345");
        assertThatThrownBy(() -> gst.prepare(period)).isInstanceOf(GlobalExceptionHandler.ValidationException.class);
    }

    @Test
    void gstr1_validationReportsApprovedInvoicesWithoutSnapshot() {
        baseConfiguration();
        tx.executeWithoutResult(s -> {
            UUID id = invoice("INV-090", CLIENT, "1000", "90", "90", "0", "INR", false);
            Invoice invoice = invoiceRepository.findById(id).orElseThrow();
            invoice.setStatus(InvoiceStatus.APPROVED);
            invoiceRepository.save(invoice);
        });
        UUID registration = registrationRepository.findAll().get(0).getGstRegistrationId();
        String code = String.format("%02d%d", INVOICE_DATE.getMonthValue(), INVOICE_DATE.getYear());
        UUID period = gst.openPeriod(new TaxComplianceDtos.GstReturnPeriodRequest(registration, code)).gstReturnPeriodId();
        assertThat(gst.prepare(period).validationMessages()).anyMatch(m -> m.contains("INV-090"));
        assertThatThrownBy(() -> gst.validate(period)).isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("INV-090");
    }

    // ================================================================ credit notes, debit notes, write-offs

    private com.AccountReceivableManagement.dto.receivable.ReceivableAdjustmentDtos.AdjustmentView adjust(
            com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType type, UUID invoiceId,
            String amount, String reason) {
        return adjustments.create(new com.AccountReceivableManagement.dto.receivable.ReceivableAdjustmentDtos.AdjustmentRequest(
                type, invoiceId, new BigDecimal(amount), reason, null, null));
    }

    @Test
    void creditNote_isMakerChecker_reducesOutstanding_andIsReportedAsGstDocument() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID invoiceId = standardInvoice("INV-100");
        tx.executeWithoutResult(s -> review.freezeForApproval(invoiceId, manager));

        var cn = adjust(com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.CREDIT_NOTE,
                invoiceId, "10000", "Rate correction agreed with customer");
        assertThat(cn.adjustmentNumber()).isEqualTo("CN-INV-100-1");
        assertThat(cn.gstBasis()).isEqualTo("INVOICE_TAX_SNAPSHOT");
        assertThat(cn.cgstAmount()).isEqualByComparingTo("900");
        assertThat(cn.sgstAmount()).isEqualByComparingTo("900");
        assertThat(cn.totalAmount()).isEqualByComparingTo("11800");
        assertThat(receivable(invoiceId).getOutstandingBalance()).as("pending: no effect").isEqualByComparingTo("118000");

        assertThatThrownBy(() -> adjustments.approve(cn.adjustmentId(), null)).isInstanceOf(AccessDeniedException.class);
        UUID managersOwn = as(manager, () -> adjust(
                com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.CREDIT_NOTE, invoiceId,
                "1000", "own")).adjustmentId();
        assertThatThrownBy(() -> as(manager, () -> adjustments.approve(managersOwn, null)))
                .as("maker-checker").isInstanceOf(AccessDeniedException.class);

        as(manager, () -> adjustments.approve(cn.adjustmentId(), "ok"));
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("106200");
        assertThat(receivable(invoiceId).getStatus()).isEqualTo(ReceivableStatus.PARTIALLY_PAID);
        assertThat(tds.invoiceSettlement(invoiceId).otherAdjustments()).isEqualByComparingTo("11800");

        LocalDate today = LocalDate.now();
        TaxComplianceDtos.OutputGstRegister register = gst.outputRegister(INVOICE_DATE.withDayOfMonth(1), today, null, null);
        assertThat(register.lines()).extracting(TaxComplianceDtos.OutputGstLine::documentType)
                .containsExactlyInAnyOrder(com.AccountReceivableManagement.entity_enums.tax_compliance.GstDocumentType.INVOICE,
                        com.AccountReceivableManagement.entity_enums.tax_compliance.GstDocumentType.CREDIT_NOTE);
        assertThat(register.totalsInr()).singleElement().satisfies(t -> {
            assertThat(t.taxableAmount()).as("credit note subtracted").isEqualByComparingTo("90000");
            assertThat(t.totalGst()).isEqualByComparingTo("16200");
        });
        ReceivableReportingDtos.LedgerPage ledger = reporting.ledger(CLIENT, null, null, null, null, null, null, 0, 50,
                null, null);
        assertThat(ledger.transactions().getContent()).extracting(ReceivableReportingDtos.LedgerEntry::transactionType)
                .contains(ReceivableReportingDtos.LedgerTransactionType.CREDIT_NOTE);

        // credit notes never exceed the invoice's taxable value, and are cancelled (not deleted) with an audit trail
        assertThatThrownBy(() -> adjust(com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.CREDIT_NOTE,
                invoiceId, "95000", "too much")).isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("cannot exceed its taxable value");
        as(manager, () -> adjustments.cancel(cn.adjustmentId(), "Issued in error"));
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("118000");
        assertThat(gst.outputRegister(INVOICE_DATE.withDayOfMonth(1), today, null, null).lines()).hasSize(1);
    }

    @Test
    void debitNote_raisesTheBalance_andCannotBeCancelledOncePaid() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID invoiceId = standardInvoice("INV-110");
        var dn = adjust(com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.DEBIT_NOTE,
                invoiceId, "5000", "Additional hours billed");
        assertThat(dn.gstBasis()).as("no snapshot: proportional to the invoice's own GST").isEqualTo("INVOICE_TAX_PROPORTION");
        assertThat(dn.totalAmount()).isEqualByComparingTo("5900");
        as(manager, () -> adjustments.approve(dn.adjustmentId(), null));
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("123900");

        UUID paymentId = postedPayment("113900", "UTR-110");
        payments.allocate(paymentId, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(invoiceId, new BigDecimal("113900"), tdsLine("10000"))), null));
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("0");
        assertThat(receivable(invoiceId).getStatus()).isEqualTo(ReceivableStatus.SETTLED);
        assertThatThrownBy(() -> as(manager, () -> adjustments.cancel(dn.adjustmentId(), "no")))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("paid");
    }

    @Test
    void writeOff_settlesTheRemainder_withoutGst_andOnlyWithinOutstanding() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        UUID invoiceId = standardInvoice("INV-120");
        UUID paymentId = postedPayment("107990", "UTR-120");
        payments.allocate(paymentId, new PaymentDtos.AllocateRequest(List.of(
                new PaymentDtos.AllocationLine(invoiceId, new BigDecimal("107990"), tdsLine("10000"))), null));
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("10");
        assertThatThrownBy(() -> adjust(com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.WRITE_OFF,
                invoiceId, "10.01", "bank charges")).isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        var wo = adjust(com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.WRITE_OFF,
                invoiceId, "10", "Bank charges deducted by remitting bank");
        assertThat(wo.totalGst()).isEqualByComparingTo("0");
        assertThat(as(manager, () -> adjustments.reject(wo.adjustmentId(), "Recover from customer")).status())
                .isEqualTo(com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus.REJECTED);
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("10");

        var wo2 = adjust(com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType.WRITE_OFF,
                invoiceId, "10", "Approved small-balance write-off");
        as(manager, () -> adjustments.approve(wo2.adjustmentId(), null));
        assertThat(receivable(invoiceId).getOutstandingBalance()).isEqualByComparingTo("0");
        assertThat(receivable(invoiceId).getStatus()).isEqualTo(ReceivableStatus.SETTLED);
        assertThat(receivableRepository.findOutstanding(CLIENT, null, null)).isEmpty();
        assertThat(reporting.ledgerSummary(CLIENT).currencies()).singleElement().satisfies(c -> {
            assertThat(c.totalOutstanding()).isEqualByComparingTo("0");
            assertThat(c.totalAdjustments()).isEqualByComparingTo("10");
        });
    }

    // ================================================================ foreign-currency GST and project SAC

    @Test
    void foreignCurrencyGst_isConvertedToInr_andRefusedWithoutARate() {
        baseConfiguration();
        customerProfile(EXPORT_CLIENT, GstRegistrationType.OVERSEAS, null, null, null);
        UUID usd = invoice("INV-130", EXPORT_CLIENT, "1000", "0", "0", "180", "USD", false);
        TaxComplianceDtos.InvoiceTaxReview noRate = review.review(usd);
        assertThat(noRate.consistent()).isFalse();
        assertThat(noRate.validationMessages()).anyMatch(m -> m.contains("USD -> INR"));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> review.freezeForApproval(usd, manager)))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);

        tx.executeWithoutResult(s -> exchangeRateRepository.save(com.AccountReceivableManagement.entity.currency.ExchangeRateRecord
                .builder().sourceCurrency("USD").targetCurrency("INR").rate(new BigDecimal("83.25"))
                .effectiveDate(INVOICE_DATE).rateSource("RBI reference rate").approvedBy("fm@example.com")
                .approvedAt(LocalDateTime.now()).build()));
        assertThat(review.review(usd).consistent()).isTrue();
        tx.executeWithoutResult(s -> review.freezeForApproval(usd, manager));
        InvoiceTaxSnapshot s = snapshotRepository.findByInvoiceId(usd).orElseThrow();
        assertThat(s.getGstTreatment()).isEqualTo(GstTreatment.EXPORT_WITH_IGST);
        assertThat(s.getTaxableAmountInr()).isEqualByComparingTo("83250.00");
        assertThat(s.getIgstAmountInr()).isEqualByComparingTo("14985.00");
        assertThat(gst.outputRegister(INVOICE_DATE, INVOICE_DATE, null, null).totalsInr()).singleElement()
                .satisfies(t -> assertThat(t.totalGst()).isEqualByComparingTo("14985.00"));
    }

    @Test
    void projectSac_mustBeApproved_andOverridesTheDefaultRate() {
        baseConfiguration();
        customerProfile(CLIENT, GstRegistrationType.REGULAR, CUSTOMER_GSTIN_KA, "29", "Karnataka");
        assertThatThrownBy(() -> config.requireApprovedSac("998313"))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        UUID sac = config.createSacCode(new TaxComplianceDtos.SacCodeRequest("998313", "IT consulting")).sacCodeId();
        as(manager, () -> config.approveSacCode(sac, null));
        config.requireApprovedSac("998313");
        UUID rate = config.createGstRate(new TaxComplianceDtos.GstRateRequest("998313", new BigDecimal("12"),
                new BigDecimal("6"), new BigDecimal("6"), new BigDecimal("12"), BigDecimal.ZERO,
                LocalDate.of(2020, 4, 1), null)).gstRateId();
        as(manager, () -> config.approveGstRate(rate, null));
        GstDetermination d = determination.determine(CLIENT, LocalDate.now(), "998313", null).orElseThrow();
        assertThat(d.sacCode()).isEqualTo("998313");
        assertThat(determination.breakdown(d, new BigDecimal("100000")).totalGst()).isEqualByComparingTo("12000");
        assertThat(determination.determine(CLIENT, LocalDate.now(), null, null).orElseThrow().sacCode())
                .as("no project SAC: registration default").isEqualTo("998314");
    }
}
