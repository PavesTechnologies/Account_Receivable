package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceTaxComponent;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import com.AccountReceivableManagement.entity.tax_compliance.InvoiceExpectedTds;
import com.AccountReceivableManagement.entity.tax_compliance.InvoiceTaxSnapshot;
import com.AccountReceivableManagement.entity.tax_compliance.TdsSection;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstDocumentType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstTreatment;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsCalculationBasis;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import com.AccountReceivableManagement.repo.tax_compliance.InvoiceExpectedTdsRepository;
import com.AccountReceivableManagement.repo.tax_compliance.InvoiceTaxSnapshotRepository;
import com.AccountReceivableManagement.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Invoice Review step of the billing flow (Levels 3 and 4): GST determination of the invoice, comparison with the
 * invoice's own frozen tax components, and the informational expected TDS. Both are refreshed while the invoice is
 * still under review and frozen when a Finance Manager approves it ({@link #freezeForApproval}), which is refused if
 * the invoice's GST is inconsistent with the determination (e.g. CGST+SGST on an inter-state supply, IGST on an
 * export that a valid LUT covers, or a rate that is not the SAC rate).
 * <p>
 * Neither record changes the invoice: the invoice total stays exactly the tax calculation's grand total, and the
 * expected TDS is never a settlement.
 */
@Service
@RequiredArgsConstructor
public class InvoiceTaxReviewService {

    private static final BigDecimal TOLERANCE = new BigDecimal("0.05");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final InvoiceRepository invoiceRepository;
    private final TaxCalculationRepository taxCalculationRepository;
    private final InvoiceTaxSnapshotRepository snapshotRepository;
    private final InvoiceExpectedTdsRepository expectedTdsRepository;
    private final GstDeterminationService determinationService;
    private final TaxComplianceConfigurationService configuration;
    private final TaxComplianceProperties properties;
    private final TaxAuditService audit;
    /** Project-level SAC: the invoice's billing configuration (through its schedule or snapshot). */
    private final com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository billingScheduleRepository;
    private final com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository billingSnapshotRepository;
    private final com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository billingConfigurationRepository;
    /** Existing exchange-rate master: document currency -> INR on the document date. */
    private final com.AccountReceivableManagement.repo.currency.ExchangeRateRecordRepository exchangeRateRepository;

    /** Builds (or refreshes, while not frozen) the invoice's tax review. */
    @Transactional
    public TaxComplianceDtos.InvoiceTaxReview review(UUID invoiceId) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        refresh(invoice);
        return view(invoice);
    }

    @Transactional(readOnly = true)
    public TaxComplianceDtos.InvoiceTaxReview get(UUID invoiceId) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        return view(invoice);
    }

    /**
     * Called by invoice approval, in its transaction: refreshes the review, refuses an inconsistent GST snapshot and
     * freezes both records. Without GST context for the customer (no approved registration / profile) nothing is
     * snapshotted and approval proceeds as before; the GST return validation reports such invoices.
     */
    @Transactional
    public void freezeForApproval(UUID invoiceId, Actor approver) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        refresh(invoice);
        Optional<InvoiceTaxSnapshot> snapshot = snapshotRepository.findByInvoiceId(invoiceId);
        if (snapshot.isPresent()) {
            InvoiceTaxSnapshot s = snapshot.get();
            if (!Boolean.TRUE.equals(s.getConsistent())) {
                throw new GlobalExceptionHandler.ValidationException("Invoice " + invoice.getInvoiceNumber()
                        + " cannot be approved: its GST does not match the GST determination - "
                        + s.getValidationMessages() + " Recalculate the invoice's tax, then resubmit it.");
            }
            s.setFrozen(true);
            s.setFrozenAt(LocalDateTime.now());
            s.setFrozenBy(approver.label());
            snapshotRepository.save(s);
            audit.record(TaxRecordType.INVOICE_TAX_SNAPSHOT, s.getInvoiceTaxSnapshotId(), "FROZEN", null, "FROZEN",
                    "Invoice " + invoice.getInvoiceNumber() + " approved: " + s.getGstTreatment() + ", GST "
                            + s.getTotalGst(), approver);
        }
        expectedTdsRepository.findByInvoiceId(invoiceId).ifPresent(e -> {
            e.setFrozen(true);
            expectedTdsRepository.save(e);
        });
    }

    /** Preview for a customer and amount; nothing is saved. */
    @Transactional(readOnly = true)
    public TaxComplianceDtos.TaxPreview preview(TaxComplianceDtos.TaxPreviewRequest request) {
        LocalDate date = request.documentDate() != null ? request.documentDate() : LocalDate.now();
        BigDecimal taxable = request.taxableAmount().setScale(2, RoundingMode.HALF_UP);
        Optional<GstDetermination> determination = determinationService.determine(request.clientId(), date,
                request.sacCode(), null);
        TaxComplianceDtos.GstBreakdown gst = determination.map(d -> {
            // classify B2CL/B2CS on the resulting invoice value
            TaxComplianceDtos.GstBreakdown first = determinationService.breakdown(d, taxable);
            GstDetermination classified = determinationService.determine(d.registration(), d.profile(), date,
                    request.sacCode(), first.grandTotal());
            return determinationService.breakdown(classified, taxable);
        }).orElse(null);
        BigDecimal total = gst != null ? gst.grandTotal() : taxable;
        CustomerTaxProfile profile = configuration.profileOn(request.clientId(), date).orElse(null);
        TdsCalculator.Expected expected = expectedTds(profile, request.clientId(), null, taxable, total, date);
        return new TaxComplianceDtos.TaxPreview(request.clientId(), date, gst, expectedView(expected, total));
    }

    /** Expected TDS of an invoice (stored row, or computed now when the invoice was never reviewed). */
    @Transactional(readOnly = true)
    public TaxComplianceDtos.ExpectedTdsView expectedFor(Invoice invoice) {
        return expectedTdsRepository.findByInvoiceId(invoice.getInvoiceId())
                .map(e -> new TaxComplianceDtos.ExpectedTdsView(e.getTdsApplicable(), e.getSectionCode(),
                        e.getCalculationBasis(), e.getBaseAmount(), e.getAppliedRate(), e.getExpectedAmount(),
                        e.getRateSource(), e.getExplanation(), invoice.getGrandTotal().subtract(e.getExpectedAmount())))
                .orElseGet(() -> {
                    LocalDate date = invoice.getInvoiceDate();
                    CustomerTaxProfile profile = configuration.profileOn(invoice.getClientId(), date).orElse(null);
                    return expectedView(expectedTds(profile, invoice.getClientId(), invoice.getInvoiceId(),
                            invoice.getSubtotal(), invoice.getGrandTotal(), date), invoice.getGrandTotal());
                });
    }

    // ================================================================ internals

    private void refresh(Invoice invoice) {
        UUID invoiceId = invoice.getInvoiceId();
        Optional<InvoiceTaxSnapshot> existing = snapshotRepository.findByInvoiceId(invoiceId);
        boolean frozen = existing.map(s -> Boolean.TRUE.equals(s.getFrozen())).orElse(false);
        if (frozen || isApproved(invoice.getStatus()) && existing.isPresent()) {
            return; // approved invoices keep their frozen review
        }
        LocalDate date = invoice.getInvoiceDate() != null ? invoice.getInvoiceDate() : LocalDate.now();
        Optional<GstDetermination> determination = determinationService.determine(invoice.getClientId(), date,
                projectSac(invoice), invoice.getGrandTotal());
        if (determination.isPresent()) {
            InvoiceTaxSnapshot snapshot = existing.orElseGet(() -> InvoiceTaxSnapshot.builder().invoiceId(invoiceId)
                    .frozen(false).build());
            fillSnapshot(snapshot, invoice, determination.get());
            snapshotRepository.save(snapshot);
        }
        CustomerTaxProfile profile = determination.map(GstDetermination::profile)
                .orElseGet(() -> configuration.profileOn(invoice.getClientId(), date).orElse(null));
        if (profile != null) {
            TdsCalculator.Expected expected = expectedTds(profile, invoice.getClientId(), invoiceId,
                    invoice.getSubtotal(), invoice.getGrandTotal(), date);
            InvoiceExpectedTds row = expectedTdsRepository.findByInvoiceId(invoiceId)
                    .orElseGet(() -> InvoiceExpectedTds.builder().invoiceId(invoiceId).frozen(false).build());
            if (Boolean.TRUE.equals(row.getFrozen())) {
                return;
            }
            row.setClientId(invoice.getClientId());
            row.setCustomerTaxProfileId(profile.getCustomerTaxProfileId());
            row.setTdsApplicable(expected.applicable());
            row.setTdsSectionId(expected.section() != null ? expected.section().getTdsSectionId() : null);
            row.setSectionCode(expected.section() != null ? expected.section().getSectionCode() : null);
            row.setCalculationBasis(expected.basis() != null ? expected.basis().name() : null);
            row.setBaseAmount(expected.base());
            row.setAppliedRate(expected.rate());
            row.setExpectedAmount(expected.amount());
            row.setRateSource(expected.rateSource());
            row.setExplanation(trim(expected.explanation(), 1000));
            row.setCalculatedAt(LocalDateTime.now());
            expectedTdsRepository.save(row);
        }
    }

    private void fillSnapshot(InvoiceTaxSnapshot s, Invoice invoice, GstDetermination d) {
        Map<String, BigDecimal> actual = new LinkedHashMap<>();
        List<String> messages = new ArrayList<>();
        BigDecimal cgst = BigDecimal.ZERO;
        BigDecimal sgst = BigDecimal.ZERO;
        BigDecimal igst = BigDecimal.ZERO;
        BigDecimal cess = BigDecimal.ZERO;
        for (InvoiceTaxComponent c : invoice.getTaxComponents()) {
            String code = c.getTaxTypeCode();
            BigDecimal amount = c.getTaxAmount() == null ? BigDecimal.ZERO : c.getTaxAmount();
            actual.merge(code, amount, BigDecimal::add);
            if (code.equalsIgnoreCase(properties.getCgstTaxTypeCode())) {
                cgst = cgst.add(amount);
            } else if (code.equalsIgnoreCase(properties.getSgstTaxTypeCode())) {
                sgst = sgst.add(amount);
            } else if (code.equalsIgnoreCase(properties.getIgstTaxTypeCode())) {
                igst = igst.add(amount);
            } else if (code.equalsIgnoreCase(properties.getCessTaxTypeCode())) {
                cess = cess.add(amount);
            } else if (amount.signum() != 0) {
                messages.add("Tax component " + code + " is not a GST component.");
            }
        }
        BigDecimal taxable = invoice.getSubtotal() == null ? BigDecimal.ZERO : invoice.getSubtotal();
        TaxComplianceDtos.GstBreakdown expected = determinationService.breakdown(d, taxable);
        compare("CGST", cgst, expected.cgstAmount(), messages);
        compare("SGST", sgst, expected.sgstAmount(), messages);
        compare("IGST", igst, expected.igstAmount(), messages);
        compare("Cess", cess, expected.cessAmount(), messages);
        BigDecimal totalGst = cgst.add(sgst).add(igst).add(cess);
        if (invoice.getTotalTaxAmount() != null && invoice.getTotalTaxAmount().compareTo(totalGst) != 0
                && messages.isEmpty()) {
            messages.add("Invoice total tax " + invoice.getTotalTaxAmount() + " differs from its GST components " + totalGst + ".");
        }
        TaxCalculation calculation = invoice.getTaxCalculationId() == null ? null
                : taxCalculationRepository.findById(invoice.getTaxCalculationId()).orElse(null);

        s.setInvoiceNumber(invoice.getInvoiceNumber());
        s.setDocumentType(GstDocumentType.INVOICE);
        s.setDocumentDate(invoice.getInvoiceDate() != null ? invoice.getInvoiceDate() : d.date());
        s.setClientId(invoice.getClientId());
        s.setClientName(invoice.getClientName());
        s.setCurrencyCode(invoice.getCurrencyCode());
        s.setGstRegistrationId(d.registration().getGstRegistrationId());
        s.setSupplierGstin(d.registration().getGstin());
        s.setSupplierStateCode(d.registration().getStateCode());
        s.setCustomerTaxProfileId(d.profile().getCustomerTaxProfileId());
        s.setCustomerGstin(d.profile().getGstin());
        s.setCustomerStateCode(d.profile().getStateCode());
        s.setPlaceOfSupplyStateCode(d.placeOfSupplyStateCode());
        s.setPlaceOfSupply(d.placeOfSupply());
        s.setGstTreatment(d.treatment());
        s.setSupplyCategory(d.category());
        s.setLutId(d.lut() != null ? d.lut().getLutId() : null);
        s.setLutReferenceNumber(d.lut() != null ? d.lut().getLutReferenceNumber() : null);
        s.setSacCode(d.sacCode());
        s.setGstRateId(d.rateConfiguration() != null ? d.rateConfiguration().getGstRateId() : null);
        s.setTaxConfigurationId(calculation != null ? calculation.getTaxConfigurationId() : null);
        s.setTaxCalculationId(invoice.getTaxCalculationId());
        s.setGstRate(expected.gstRate());
        s.setTaxableAmount(taxable);
        s.setCgstRate(d.cgstRate());
        s.setCgstAmount(cgst);
        s.setSgstRate(d.sgstRate());
        s.setSgstAmount(sgst);
        s.setIgstRate(d.igstRate());
        s.setIgstAmount(igst);
        s.setCessRate(d.cessRate());
        s.setCessAmount(cess);
        s.setTotalGst(totalGst);
        s.setGrandTotal(invoice.getGrandTotal() != null ? invoice.getGrandTotal() : taxable.add(totalGst));
        convertToInr(s, invoice.getCurrencyCode(), s.getDocumentDate(), null, messages);
        s.setConsistent(messages.isEmpty());
        s.setValidationMessages(messages.isEmpty() ? null : trim(String.join(" ", messages), 2000));
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("determinedOn", d.date().toString());
        trace.put("treatment", d.treatment().name());
        trace.put("category", d.category().name());
        trace.put("placeOfSupply", d.placeOfSupplyStateCode());
        trace.put("sac", d.sacCode());
        trace.put("rates", Map.of("cgst", d.cgstRate(), "sgst", d.sgstRate(), "igst", d.igstRate(), "cess", d.cessRate()));
        trace.put("expectedAmounts", Map.of("cgst", expected.cgstAmount(), "sgst", expected.sgstAmount(),
                "igst", expected.igstAmount(), "cess", expected.cessAmount()));
        trace.put("invoiceComponents", actual);
        trace.put("notes", d.notes());
        try {
            s.setCalculationSnapshot(JSON.writeValueAsString(trace));
        } catch (Exception ex) {
            s.setCalculationSnapshot(trace.toString());
        }
    }

    private static void compare(String what, BigDecimal actual, BigDecimal expected, List<String> messages) {
        if (actual.subtract(expected).abs().compareTo(TOLERANCE) > 0) {
            messages.add(what + " on the invoice is " + actual + " but the GST determination gives " + expected + ".");
        }
    }

    private TdsCalculator.Expected expectedTds(CustomerTaxProfile profile, UUID clientId, UUID invoiceId,
                                               BigDecimal taxable, BigDecimal total, LocalDate date) {
        TdsSection section = profile != null && Boolean.TRUE.equals(profile.getTdsApplicable())
                ? configuration.tdsSectionOn(profile.getTdsSectionCode(), date).orElse(null) : null;
        BigDecimal ytd = BigDecimal.ZERO;
        if (section != null) {
            LocalDate fyStart = TaxIdentifiers.financialYearStart(TaxIdentifiers.financialYear(date));
            for (InvoiceTaxSnapshot s : snapshotRepository.findFrozen(fyStart, date, null, clientId)) {
                if (!s.getInvoiceId().equals(invoiceId)) {
                    ytd = ytd.add(section.getCalculationBasis() == TdsCalculationBasis.INVOICE_VALUE_INCLUDING_GST
                            ? s.getGrandTotal() : s.getTaxableAmount());
                }
            }
        }
        return TdsCalculator.expected(profile, section, taxable, total, date, ytd);
    }

    static TaxComplianceDtos.ExpectedTdsView expectedView(TdsCalculator.Expected e, BigDecimal invoiceTotal) {
        return new TaxComplianceDtos.ExpectedTdsView(e.applicable(),
                e.section() != null ? e.section().getSectionCode() : null,
                e.basis() != null ? e.basis().name() : null, e.base(), e.rate(), e.amount(), e.rateSource(),
                e.explanation(), invoiceTotal == null ? null : invoiceTotal.subtract(e.amount()));
    }

    private TaxComplianceDtos.InvoiceTaxReview view(Invoice invoice) {
        Optional<InvoiceTaxSnapshot> snapshot = snapshotRepository.findByInvoiceId(invoice.getInvoiceId());
        TaxComplianceDtos.ExpectedTdsView expected = expectedFor(invoice);
        if (snapshot.isEmpty()) {
            return new TaxComplianceDtos.InvoiceTaxReview(invoice.getInvoiceId(), invoice.getInvoiceNumber(),
                    GstDocumentType.INVOICE, invoice.getInvoiceDate(), invoice.getCurrencyCode(), null, expected, true,
                    List.of("GST determination is not available: the company has no approved default GST registration "
                            + "or the customer has no approved tax profile in force on the invoice date."),
                    false, null, null, invoice.getTaxCalculationId(), null);
        }
        InvoiceTaxSnapshot s = snapshot.get();
        return new TaxComplianceDtos.InvoiceTaxReview(invoice.getInvoiceId(), s.getInvoiceNumber(), s.getDocumentType(),
                s.getDocumentDate(), s.getCurrencyCode(), breakdownOf(s), expected, Boolean.TRUE.equals(s.getConsistent()),
                s.getValidationMessages() == null ? List.of() : List.of(s.getValidationMessages()),
                Boolean.TRUE.equals(s.getFrozen()), s.getFrozenAt(), s.getFrozenBy(), s.getTaxCalculationId(),
                s.getTaxConfigurationId());
    }

    static TaxComplianceDtos.GstBreakdown breakdownOf(InvoiceTaxSnapshot s) {
        return new TaxComplianceDtos.GstBreakdown(s.getGstTreatment(), s.getSupplyCategory(), s.getSupplierGstin(),
                s.getSupplierStateCode(), s.getCustomerGstin(), s.getCustomerStateCode(), s.getPlaceOfSupplyStateCode(),
                s.getPlaceOfSupply(), s.getSacCode(), s.getGstRateId(), s.getGstRate(), s.getCgstRate(), s.getSgstRate(),
                s.getIgstRate(), s.getCessRate(), s.getTaxableAmount(), s.getCgstAmount(), s.getSgstAmount(),
                s.getIgstAmount(), s.getCessAmount(), s.getTotalGst(), s.getGrandTotal(), s.getLutId(),
                s.getLutReferenceNumber(), List.of());
    }

    private static boolean isApproved(InvoiceStatus status) {
        return status == InvoiceStatus.APPROVED || status == InvoiceStatus.READY_TO_SEND || status == InvoiceStatus.SENT;
    }

    private static String trim(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    // ================================================================ project SAC, INR conversion, notes

    /** The SAC selected on the invoice's billing configuration (project-level), if any. */
    String projectSac(Invoice invoice) {
        UUID configurationId = null;
        if (invoice.getBillingScheduleId() != null) {
            configurationId = billingScheduleRepository.findById(invoice.getBillingScheduleId())
                    .map(s -> s.getBillingConfiguration() != null ? s.getBillingConfiguration().getBillingConfigurationId() : null)
                    .orElse(null);
        } else if (invoice.getBillingSnapshotId() != null) {
            configurationId = billingSnapshotRepository.findById(invoice.getBillingSnapshotId())
                    .map(com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot::getBillingConfigurationId)
                    .orElse(null);
        }
        return configurationId == null ? null : billingConfigurationRepository.findById(configurationId)
                .map(com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration::getSacCode)
                .orElse(null);
    }

    /**
     * Fills the INR values (GST is reported and paid in INR). INR documents use rate 1; another currency uses the
     * exchange-rate master's {@code <currency> -> INR} rate of the document date, or {@code fixedRate} (a note uses its
     * original invoice's rate). Without a rate the snapshot is inconsistent, which refuses approval.
     */
    void convertToInr(InvoiceTaxSnapshot s, String currency, LocalDate date, BigDecimal fixedRate, List<String> messages) {
        BigDecimal rate;
        if (currency == null || "INR".equalsIgnoreCase(currency)) {
            rate = BigDecimal.ONE;
        } else if (fixedRate != null) {
            rate = fixedRate;
        } else {
            rate = exchangeRateRepository.findBySourceCurrencyAndTargetCurrencyAndEffectiveDate(
                            currency.toUpperCase(), "INR", date)
                    .map(com.AccountReceivableManagement.entity.currency.ExchangeRateRecord::getRate).orElse(null);
            if (rate == null) {
                messages.add("No " + currency.toUpperCase() + " -> INR exchange rate is recorded for " + date
                        + ": GST is reported in INR. Record the rate in the exchange-rate master, then review again.");
            }
        }
        s.setExchangeRate(rate);
        s.setExchangeRateDate(rate == null ? null : date);
        s.setTaxableAmountInr(inr(s.getTaxableAmount(), rate));
        s.setCgstAmountInr(inr(s.getCgstAmount(), rate));
        s.setSgstAmountInr(inr(s.getSgstAmount(), rate));
        s.setIgstAmountInr(inr(s.getIgstAmount(), rate));
        s.setCessAmountInr(inr(s.getCessAmount(), rate));
        s.setTotalGstInr(rate == null ? null
                : s.getCgstAmountInr().add(s.getSgstAmountInr()).add(s.getIgstAmountInr()).add(s.getCessAmountInr()));
        s.setGrandTotalInr(rate == null ? null : s.getTaxableAmountInr().add(s.getTotalGstInr()));
    }

    private static BigDecimal inr(BigDecimal amount, BigDecimal rate) {
        return amount == null || rate == null ? null : amount.multiply(rate).setScale(2, RoundingMode.HALF_UP);
    }

    /** The frozen GST snapshot of an invoice, if it has one. */
    @Transactional(readOnly = true)
    public Optional<InvoiceTaxSnapshot> frozenSnapshot(UUID invoiceId) {
        return snapshotRepository.findByInvoiceId(invoiceId).filter(x -> Boolean.TRUE.equals(x.getFrozen()));
    }

    /**
     * Records an approved credit / debit note as a frozen GST document (GSTR-1 CDNR / CDNUR), copying the original
     * invoice's GST context and converting at the original invoice's exchange rate. {@code documentId} is the note's
     * id (stored in the snapshot's document key), {@code originalInvoiceId} the invoice it adjusts. Amounts are
     * positive; reports subtract credit notes.
     */
    public InvoiceTaxSnapshot snapshotNote(UUID documentId, String documentNumber, GstDocumentType type,
                                           LocalDate documentDate, InvoiceTaxSnapshot original, BigDecimal taxable,
                                           BigDecimal cgst, BigDecimal sgst, BigDecimal igst, BigDecimal cess,
                                           Actor approver) {
        BigDecimal totalGst = cgst.add(sgst).add(igst).add(cess);
        InvoiceTaxSnapshot note = InvoiceTaxSnapshot.builder()
                .invoiceId(documentId).invoiceNumber(documentNumber).documentType(type)
                .originalInvoiceId(original.getInvoiceId()).documentDate(documentDate)
                .clientId(original.getClientId()).clientName(original.getClientName())
                .currencyCode(original.getCurrencyCode()).gstRegistrationId(original.getGstRegistrationId())
                .supplierGstin(original.getSupplierGstin()).supplierStateCode(original.getSupplierStateCode())
                .customerTaxProfileId(original.getCustomerTaxProfileId()).customerGstin(original.getCustomerGstin())
                .customerStateCode(original.getCustomerStateCode())
                .placeOfSupplyStateCode(original.getPlaceOfSupplyStateCode()).placeOfSupply(original.getPlaceOfSupply())
                .gstTreatment(original.getGstTreatment()).supplyCategory(original.getSupplyCategory())
                .lutId(original.getLutId()).lutReferenceNumber(original.getLutReferenceNumber())
                .sacCode(original.getSacCode()).gstRateId(original.getGstRateId())
                .taxConfigurationId(original.getTaxConfigurationId()).taxCalculationId(original.getTaxCalculationId())
                .gstRate(original.getGstRate()).cgstRate(original.getCgstRate()).sgstRate(original.getSgstRate())
                .igstRate(original.getIgstRate()).cessRate(original.getCessRate())
                .taxableAmount(taxable).cgstAmount(cgst).sgstAmount(sgst).igstAmount(igst).cessAmount(cess)
                .totalGst(totalGst).grandTotal(taxable.add(totalGst))
                .consistent(true).frozen(true).frozenAt(LocalDateTime.now()).frozenBy(approver.label())
                .calculationSnapshot("{\"note\":\"" + type + "\",\"originalInvoice\":\"" + original.getInvoiceNumber() + "\"}")
                .build();
        List<String> messages = new ArrayList<>();
        convertToInr(note, original.getCurrencyCode(), documentDate, original.getExchangeRate(), messages);
        note = snapshotRepository.save(note);
        audit.record(TaxRecordType.INVOICE_TAX_SNAPSHOT, note.getInvoiceTaxSnapshotId(), "FROZEN", null, "FROZEN",
                type + " " + documentNumber + " against invoice " + original.getInvoiceNumber() + ": GST " + totalGst,
                approver);
        return note;
    }
}
