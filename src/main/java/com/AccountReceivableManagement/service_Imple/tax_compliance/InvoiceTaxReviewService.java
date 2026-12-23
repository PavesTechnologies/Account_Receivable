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
import com.AccountReceivableManagement.service_Imple.currency.CurrencyConversionService;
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
    /** The shared conversion engine over the approved exchange-rate master (document currency -> reporting currency). */
    private final CurrencyConversionService currencyConversion;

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
                throw new GlobalExceptionHandler.ValidationException(approvalRefusal(invoice.getInvoiceNumber(), s));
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
        TaxComplianceDtos.CurrencyConversionView conversion = null;
        String currency = request.currencyCode() == null || request.currencyCode().isBlank()
                ? currencyConversion.reportingCurrency() : CurrencyConversionService.requireCurrency(request.currencyCode(), "Invoice");
        if (gst != null) {
            // a missing approved rate is a 400 here too, with the same message GST review gives
            CurrencyConversionService.RateSelection selection = currencyConversion.resolve(currency,
                    currencyConversion.reportingCurrency(), date);
            InrAmounts inr = inrAmounts(taxable, selection, gst.cgstRate(), gst.sgstRate(), gst.igstRate(), gst.cessRate(),
                    gst.cgstAmount(), gst.sgstAmount(), gst.igstAmount(), gst.cessAmount());
            conversion = new TaxComplianceDtos.CurrencyConversionView(currency, currencyConversion.reportingCurrency(),
                    selection.rate(), selection.rateEffectiveDate(), selection.rateSource(), selection.rateSourceType(),
                    selection.sourceReference(), selection.rateRecordId(), selection.rateRevision(),
                    selection.policy() == null ? null : selection.policy().name(), null, taxable, gst.totalGst(), gst.grandTotal(),
                    inr.taxable(), inr.cgst(), inr.sgst(), inr.igst(), inr.cess(), inr.totalGst(), inr.grandTotal());
        }
        CustomerTaxProfile profile = configuration.profileOn(request.clientId(), date).orElse(null);
        TdsFxConversion fx = conversion == null || conversion.exchangeRate() == null
                || currency.equalsIgnoreCase(currencyConversion.reportingCurrency()) ? null
                : new TdsFxConversion(currency, currencyConversion.reportingCurrency(), conversion.exchangeRate(),
                conversion.rateRecordId(), conversion.rateRevision(), conversion.rateEffectiveDate(),
                conversion.taxableAmountInr(), conversion.grandTotalInr());
        ExpectedResult expected = expectedTds(profile, request.clientId(), null, taxable, total, date, currency, fx);
        return new TaxComplianceDtos.TaxPreview(request.clientId(), date, gst, expectedView(expected, total), conversion);
    }

    /** Expected TDS of an invoice (stored row, or computed now when the invoice was never reviewed). */
    @Transactional(readOnly = true)
    public TaxComplianceDtos.ExpectedTdsView expectedFor(Invoice invoice) {
        Optional<InvoiceExpectedTds> stored = expectedTdsRepository.findByInvoiceId(invoice.getInvoiceId());
        // a foreign-currency invoice approved before foreign-currency TDS has a stored "not computed" row: with a
        // frozen rate on its GST snapshot it is computed now (informational, nothing saved)
        boolean legacyForeign = stored.map(e -> "FOREIGN_CURRENCY_NOT_CONVERTED".equals(e.getRateSource())).orElse(false)
                && snapshotRepository.findByInvoiceId(invoice.getInvoiceId()).flatMap(TdsFxConversion::of).isPresent();
        if (stored.isPresent() && !legacyForeign) {
            return storedView(stored.get(), invoice);
        }
        LocalDate date = invoice.getInvoiceDate();
        CustomerTaxProfile profile = configuration.profileOn(invoice.getClientId(), date).orElse(null);
        TdsFxConversion fx = snapshotRepository.findByInvoiceId(invoice.getInvoiceId()).flatMap(TdsFxConversion::of)
                .orElse(null);
        return expectedView(expectedTds(profile, invoice.getClientId(), invoice.getInvoiceId(), invoice.getSubtotal(),
                invoice.getGrandTotal(), date, invoice.getCurrencyCode(), fx), invoice.getGrandTotal());
    }

    private TaxComplianceDtos.ExpectedTdsView storedView(InvoiceExpectedTds e, Invoice invoice) {
        String reporting = currencyConversion.reportingCurrency();
        String currency = invoice.getCurrencyCode() == null ? reporting : invoice.getCurrencyCode().toUpperCase();
        boolean domestic = currency.equalsIgnoreCase(reporting);
        BigDecimal net = invoice.getGrandTotal().subtract(e.getExpectedAmount());
        return new TaxComplianceDtos.ExpectedTdsView(e.getTdsApplicable(), e.getSectionCode(), e.getCalculationBasis(),
                e.getBaseAmount(), e.getAppliedRate(), e.getExpectedAmount(), e.getRateSource(), e.getExplanation(), net,
                currency, reporting, domestic ? e.getBaseAmount() : e.getBaseAmountInr(),
                domestic ? e.getExpectedAmount() : e.getExpectedAmountInr(), e.getExchangeRate(), e.getExchangeRateId(),
                e.getExchangeRateRevision(), e.getExchangeRateDate(), net);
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
        InvoiceTaxSnapshot current = existing.orElse(null);
        if (determination.isPresent()) {
            InvoiceTaxSnapshot snapshot = existing.orElseGet(() -> InvoiceTaxSnapshot.builder().invoiceId(invoiceId)
                    .frozen(false).build());
            fillSnapshot(snapshot, invoice, determination.get());
            current = snapshotRepository.save(snapshot);
        }
        CustomerTaxProfile profile = determination.map(GstDetermination::profile)
                .orElseGet(() -> configuration.profileOn(invoice.getClientId(), date).orElse(null));
        if (profile != null) {
            ExpectedResult result = expectedTds(profile, invoice.getClientId(), invoiceId, invoice.getSubtotal(),
                    invoice.getGrandTotal(), date, invoice.getCurrencyCode(), TdsFxConversion.of(current).orElse(null));
            TdsCalculator.Expected expected = result.inr();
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
            // invoice currency, as shown with the invoice; the INR figures and the rate for a foreign-currency invoice
            row.setBaseAmount(result.base());
            row.setAppliedRate(expected.rate());
            row.setExpectedAmount(result.amount());
            row.setBaseAmountInr(result.fx() != null ? expected.base() : null);
            row.setExpectedAmountInr(result.fx() != null ? expected.amount() : null);
            row.setExchangeRate(result.fx() != null ? result.fx().rate() : null);
            row.setExchangeRateId(result.fx() != null ? result.fx().rateId() : null);
            row.setExchangeRateRevision(result.fx() != null ? result.fx().rateRevision() : null);
            row.setExchangeRateDate(result.fx() != null ? result.fx().rateEffectiveDate() : null);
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
        // everything up to here compares the invoice's tax with the determination; what follows is a prerequisite
        List<String> taxIssues = List.copyOf(messages);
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
        convertToReportingCurrency(s, null, messages);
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
        trace.put(TRACE_TAX_ISSUES, taxIssues);
        trace.put(TRACE_PREREQUISITE_ISSUES, messages.subList(taxIssues.size(), messages.size()));
        if (s.getExchangeRate() != null) {
            Map<String, Object> fx = new LinkedHashMap<>();
            fx.put("currency", s.getCurrencyCode());
            fx.put("reportingCurrency", s.getReportingCurrency());
            fx.put("rate", s.getExchangeRate());
            fx.put("rateEffectiveDate", String.valueOf(s.getExchangeRateDate()));
            fx.put("rateRecordId", s.getExchangeRateId());
            fx.put("rateRevision", s.getExchangeRateRevision());
            fx.put("policy", s.getExchangeRatePolicy());
            trace.put("conversion", fx);
        }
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

    /**
     * Expected TDS, with its amounts in the invoice currency ({@code base}, {@code amount}) and the INR computation
     * behind them ({@code inr}). {@code fx} is the invoice's exchange rate (null for an INR invoice).
     */
    record ExpectedResult(TdsCalculator.Expected inr, TdsFxConversion fx, String currency, String reportingCurrency,
                          BigDecimal base, BigDecimal amount) {
    }

    /**
     * Expected TDS. Indian TDS thresholds, rates and amounts are INR rules: for a foreign-currency invoice they are
     * applied to the INR value frozen on the invoice's GST snapshot (taxable value converted once at the approved rate,
     * GST excluded or included per the section's basis) and the result is translated back at the same rate
     * (INR / rate, half-up to the currency's minor unit). Without such a rate nothing is computed - foreign-currency
     * amounts are never treated as rupees. The financial-year aggregate counts every frozen document in INR (an INR
     * document at its own value, a foreign-currency one at its frozen INR value).
     */
    private ExpectedResult expectedTds(CustomerTaxProfile profile, UUID clientId, UUID invoiceId, BigDecimal taxable,
                                       BigDecimal total, LocalDate date, String currency, TdsFxConversion fx) {
        String reporting = currencyConversion.reportingCurrency();
        String code = currency == null ? reporting : currency.trim().toUpperCase();
        boolean foreign = !code.equalsIgnoreCase(reporting);
        boolean tdsApplies = profile != null && Boolean.TRUE.equals(profile.getTdsApplicable());
        TdsFxConversion rate = foreign && fx != null && code.equals(fx.currencyCode()) && fx.taxableAmountInr() != null
                && fx.grandTotalInr() != null ? fx : null;
        if (tdsApplies && foreign && rate == null) {
            TdsCalculator.Expected none = TdsCalculator.notComputedForCurrency(code, reporting);
            return new ExpectedResult(none, null, code, reporting, none.base(), none.amount());
        }
        TdsSection section = tdsApplies ? configuration.tdsSectionOn(profile.getTdsSectionCode(), date).orElse(null) : null;
        BigDecimal ytd = BigDecimal.ZERO;
        if (section != null) {
            boolean inclGst = section.getCalculationBasis() == TdsCalculationBasis.INVOICE_VALUE_INCLUDING_GST;
            LocalDate fyStart = TaxIdentifiers.financialYearStart(TaxIdentifiers.financialYear(date));
            for (InvoiceTaxSnapshot s : snapshotRepository.findFrozen(fyStart, date, null, clientId)) {
                if (s.getInvoiceId().equals(invoiceId)) {
                    continue;
                }
                BigDecimal value = reporting.equalsIgnoreCase(s.getCurrencyCode())
                        ? (inclGst ? s.getGrandTotal() : s.getTaxableAmount())
                        : (inclGst ? s.getGrandTotalInr() : s.getTaxableAmountInr());
                if (value != null) {
                    ytd = ytd.add(value);
                }
            }
        }
        if (rate == null) {
            TdsCalculator.Expected e = TdsCalculator.expected(profile, section, taxable, total, date, ytd);
            return new ExpectedResult(e, null, code, reporting, e.base(), e.amount());
        }
        TdsCalculator.Expected e = TdsCalculator.expected(profile, section, rate.taxableAmountInr(), rate.grandTotalInr(),
                date, ytd);
        BigDecimal base = e.basis() == null ? e.base() : TdsCalculator.base(e.basis(), taxable, total);
        return new ExpectedResult(e, e.applicable() ? rate : null, code, reporting, base,
                e.applicable() ? rate.toInvoiceCurrency(e.amount()) : e.amount());
    }

    static TaxComplianceDtos.ExpectedTdsView expectedView(ExpectedResult r, BigDecimal invoiceTotal) {
        TdsCalculator.Expected e = r.inr();
        BigDecimal net = invoiceTotal == null ? null : invoiceTotal.subtract(r.amount());
        TdsFxConversion fx = r.fx();
        boolean domestic = r.currency().equalsIgnoreCase(r.reportingCurrency());
        return new TaxComplianceDtos.ExpectedTdsView(e.applicable(),
                e.section() != null ? e.section().getSectionCode() : null,
                e.basis() != null ? e.basis().name() : null, r.base(), e.rate(), r.amount(), e.rateSource(),
                e.explanation(), net, r.currency(), r.reportingCurrency(),
                domestic || fx != null ? e.base() : null, domestic || fx != null ? e.amount() : null,
                fx != null ? fx.rate() : null, fx != null ? fx.rateId() : null, fx != null ? fx.rateRevision() : null,
                fx != null ? fx.rateEffectiveDate() : null, net);
    }

    private TaxComplianceDtos.InvoiceTaxReview view(Invoice invoice) {
        Optional<InvoiceTaxSnapshot> snapshot = snapshotRepository.findByInvoiceId(invoice.getInvoiceId());
        TaxComplianceDtos.ExpectedTdsView expected = expectedFor(invoice);
        if (snapshot.isEmpty()) {
            return new TaxComplianceDtos.InvoiceTaxReview(invoice.getInvoiceId(), invoice.getInvoiceNumber(),
                    GstDocumentType.INVOICE, invoice.getInvoiceDate(), invoice.getCurrencyCode(), null, expected, true,
                    List.of("GST determination is not available: the company has no approved default GST registration "
                            + "or the customer has no approved tax profile in force on the invoice date."),
                    false, null, null, invoice.getTaxCalculationId(), null, null);
        }
        InvoiceTaxSnapshot s = snapshot.get();
        Issues issues = issuesOf(s);
        return new TaxComplianceDtos.InvoiceTaxReview(invoice.getInvoiceId(), s.getInvoiceNumber(), s.getDocumentType(),
                s.getDocumentDate(), s.getCurrencyCode(), breakdownOf(s), expected, Boolean.TRUE.equals(s.getConsistent()),
                s.getValidationMessages() == null ? List.of() : List.of(s.getValidationMessages()),
                Boolean.TRUE.equals(s.getFrozen()), s.getFrozenAt(), s.getFrozenBy(), s.getTaxCalculationId(),
                s.getTaxConfigurationId(), conversionOf(s), issues.taxMatches(), issues.tax(), issues.prerequisites());
    }

    static final String TRACE_TAX_ISSUES = "taxIssues";
    static final String TRACE_PREREQUISITE_ISSUES = "prerequisiteIssues";

    /** Why a snapshot is not consistent, split into tax mismatches and missing prerequisites. */
    record Issues(Boolean taxMatches, List<String> tax, List<String> prerequisites) {
    }

    /**
     * Reads the split recorded in the calculation trace. A snapshot written before the split was recorded (or whose
     * trace cannot be read) reports {@code taxMatches = null} when it is inconsistent: the cause is unknown, so it is
     * neither claimed to match nor to differ.
     */
    static Issues issuesOf(InvoiceTaxSnapshot s) {
        boolean consistent = Boolean.TRUE.equals(s.getConsistent());
        try {
            if (s.getCalculationSnapshot() != null) {
                com.fasterxml.jackson.databind.JsonNode trace = JSON.readTree(s.getCalculationSnapshot());
                if (trace.has(TRACE_TAX_ISSUES) && trace.has(TRACE_PREREQUISITE_ISSUES)) {
                    List<String> tax = texts(trace.get(TRACE_TAX_ISSUES));
                    List<String> prerequisites = texts(trace.get(TRACE_PREREQUISITE_ISSUES));
                    return new Issues(tax.isEmpty(), tax, prerequisites);
                }
            }
        } catch (Exception ignored) {
            // an unreadable trace falls through to "unknown"
        }
        return new Issues(consistent ? Boolean.TRUE : null, List.of(), List.of());
    }

    private static List<String> texts(com.fasterxml.jackson.databind.JsonNode array) {
        List<String> out = new ArrayList<>();
        if (array != null && array.isArray()) {
            array.forEach(n -> out.add(n.asText()));
        }
        return out;
    }

    /**
     * The approval refusal names the actual cause: "recalculate the tax" only when the tax differs from the
     * determination; a missing prerequisite (e.g. an exchange rate) is reported as such, without blaming the tax.
     */
    static String approvalRefusal(String invoiceNumber, InvoiceTaxSnapshot s) {
        Issues issues = issuesOf(s);
        if (Boolean.TRUE.equals(issues.taxMatches()) && !issues.prerequisites().isEmpty()) {
            return "Invoice " + invoiceNumber + " cannot be approved yet: " + String.join(" ", issues.prerequisites())
                    + " The invoice's tax matches the GST determination; no recalculation is needed.";
        }
        if (Boolean.FALSE.equals(issues.taxMatches())) {
            return "Invoice " + invoiceNumber + " cannot be approved: its GST does not match the GST determination - "
                    + String.join(" ", issues.tax()) + " Recalculate the invoice's tax, then resubmit it."
                    + (issues.prerequisites().isEmpty() ? "" : " Also: " + String.join(" ", issues.prerequisites()));
        }
        return "Invoice " + invoiceNumber + " cannot be approved: " + s.getValidationMessages();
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
     * Selects the approved rate (or uses {@code fixed}, the rate a note inherits from its invoice) and converts the
     * snapshot to the reporting currency (INR). Without an approved rate the snapshot is flagged inconsistent with the
     * exact missing prerequisite, which refuses invoice approval; the foreign-currency amounts are never touched.
     */
    void convertToReportingCurrency(InvoiceTaxSnapshot s, CurrencyConversionService.RateSelection fixed, List<String> messages) {
        String reporting = currencyConversion.reportingCurrency();
        CurrencyConversionService.RateSelection selection = fixed;
        if (selection == null) {
            try {
                selection = currencyConversion.resolve(s.getCurrencyCode(), reporting, s.getDocumentDate());
            } catch (GlobalExceptionHandler.ValidationException ex) {
                messages.add(ex.getMessage());
            }
        }
        s.setReportingCurrency(reporting);
        if (selection == null) {
            s.setExchangeRate(null);
            s.setExchangeRateDate(null);
            s.setExchangeRateId(null);
            s.setExchangeRateRevision(null);
            s.setExchangeRateSource(null);
            s.setExchangeRateSourceType(null);
            s.setExchangeRateSourceReference(null);
            s.setExchangeRatePolicy(null);
            s.setConvertedAt(null);
            s.setTaxableAmountInr(null);
            s.setCgstAmountInr(null);
            s.setSgstAmountInr(null);
            s.setIgstAmountInr(null);
            s.setCessAmountInr(null);
            s.setTotalGstInr(null);
            s.setGrandTotalInr(null);
            return;
        }
        s.setExchangeRate(selection.rate());
        s.setExchangeRateDate(selection.rateEffectiveDate());
        s.setExchangeRateId(selection.rateRecordId());
        s.setExchangeRateRevision(selection.rateRevision());
        s.setExchangeRateSource(selection.rateSource());
        s.setExchangeRateSourceType(selection.rateSourceType());
        s.setExchangeRateSourceReference(selection.sourceReference());
        s.setExchangeRatePolicy(selection.policy() == null ? null : selection.policy().name());
        s.setConvertedAt(LocalDateTime.now());
        InrAmounts inr = inrAmounts(s.getTaxableAmount(), selection, s.getCgstRate(), s.getSgstRate(), s.getIgstRate(),
                s.getCessRate(), s.getCgstAmount(), s.getSgstAmount(), s.getIgstAmount(), s.getCessAmount());
        s.setTaxableAmountInr(inr.taxable());
        s.setCgstAmountInr(inr.cgst());
        s.setSgstAmountInr(inr.sgst());
        s.setIgstAmountInr(inr.igst());
        s.setCessAmountInr(inr.cess());
        s.setTotalGstInr(inr.totalGst());
        s.setGrandTotalInr(inr.grandTotal());
    }

    /** Amounts in the reporting currency. */
    record InrAmounts(BigDecimal taxable, BigDecimal cgst, BigDecimal sgst, BigDecimal igst, BigDecimal cess,
                      BigDecimal totalGst, BigDecimal grandTotal) {
    }

    /**
     * The taxable value is converted ONCE ({@code taxable x rate}, paisa, HALF_UP) and GST is then applied to that INR
     * value at the determined rates - GST is never calculated twice, and never derived by converting an already-rounded
     * foreign-currency tax amount. A document already in the reporting currency keeps its own amounts verbatim.
     */
    static InrAmounts inrAmounts(BigDecimal taxable, CurrencyConversionService.RateSelection selection,
                                 BigDecimal cgstRate, BigDecimal sgstRate, BigDecimal igstRate, BigDecimal cessRate,
                                 BigDecimal docCgst, BigDecimal docSgst, BigDecimal docIgst, BigDecimal docCess) {
        BigDecimal base = taxable == null ? BigDecimal.ZERO : taxable;
        if (selection.identity()) {
            BigDecimal gst = nz(docCgst).add(nz(docSgst)).add(nz(docIgst)).add(nz(docCess));
            return new InrAmounts(base, nz(docCgst), nz(docSgst), nz(docIgst), nz(docCess), gst, base.add(gst));
        }
        BigDecimal taxableInr = CurrencyConversionService.convert(base, selection.rate());
        BigDecimal cgst = CurrencyConversionService.percentOf(taxableInr, cgstRate);
        BigDecimal sgst = CurrencyConversionService.percentOf(taxableInr, sgstRate);
        BigDecimal igst = CurrencyConversionService.percentOf(taxableInr, igstRate);
        BigDecimal cess = CurrencyConversionService.percentOf(taxableInr, cessRate);
        BigDecimal gst = cgst.add(sgst).add(igst).add(cess);
        return new InrAmounts(taxableInr, cgst, sgst, igst, cess, gst, taxableInr.add(gst));
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /** The conversion frozen on a snapshot, as returned to clients. */
    static TaxComplianceDtos.CurrencyConversionView conversionOf(InvoiceTaxSnapshot s) {
        if (s.getExchangeRate() == null) {
            return null;
        }
        return new TaxComplianceDtos.CurrencyConversionView(s.getCurrencyCode(), s.getReportingCurrency(), s.getExchangeRate(),
                s.getExchangeRateDate(), s.getExchangeRateSource(), s.getExchangeRateSourceType(),
                s.getExchangeRateSourceReference(), s.getExchangeRateId(), s.getExchangeRateRevision(),
                s.getExchangeRatePolicy(), s.getConvertedAt(), s.getTaxableAmount(), s.getTotalGst(), s.getGrandTotal(),
                s.getTaxableAmountInr(), s.getCgstAmountInr(), s.getSgstAmountInr(), s.getIgstAmountInr(),
                s.getCessAmountInr(), s.getTotalGstInr(), s.getGrandTotalInr());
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
        CurrencyConversionService.RateSelection inherited = original.getExchangeRate() == null ? null
                : new CurrencyConversionService.RateSelection(original.getCurrencyCode(), original.getReportingCurrency(),
                original.getExchangeRate(), documentDate, original.getExchangeRateDate(), original.getExchangeRateId(),
                original.getExchangeRateRevision(), original.getExchangeRateSource(), original.getExchangeRateSourceType(),
                original.getExchangeRateSourceReference(),
                original.getExchangeRatePolicy() == null ? null
                        : com.AccountReceivableManagement.config.properties.ExchangeRateProperties.LookupPolicy
                        .valueOf(original.getExchangeRatePolicy()));
        convertToReportingCurrency(note, inherited, messages);
        note = snapshotRepository.save(note);
        audit.record(TaxRecordType.INVOICE_TAX_SNAPSHOT, note.getInvoiceTaxSnapshotId(), "FROZEN", null, "FROZEN",
                type + " " + documentNumber + " against invoice " + original.getInvoiceNumber() + ": GST " + totalGst,
                approver);
        return note;
    }
}
