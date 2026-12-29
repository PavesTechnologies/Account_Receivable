package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.tax_compliance.CompanyGstRegistration;
import com.AccountReceivableManagement.entity.tax_compliance.GstReturnPeriod;
import com.AccountReceivableManagement.entity.tax_compliance.InvoiceTaxSnapshot;
import com.AccountReceivableManagement.entity.tax_compliance.LutRegistration;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstDocumentType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstReturnStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstSupplyCategory;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstTreatment;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.tax_compliance.CompanyGstRegistrationRepository;
import com.AccountReceivableManagement.repo.tax_compliance.GstReturnPeriodRepository;
import com.AccountReceivableManagement.repo.tax_compliance.InvoiceTaxSnapshotRepository;
import com.AccountReceivableManagement.repo.tax_compliance.LutRegistrationRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.incoming_email.AttachmentInspector;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/**
 * Output GST reporting and GSTR-1 preparation (Level 8), from FROZEN invoice tax snapshots only (approved invoices).
 * AR prepares and validates return data and records the filing reference; it never files with the GST portal and
 * never computes GSTR-3B / set-off (central finance owns that, with AP's input GST).
 * <p>
 * GSTR-1 sections: B2B (registered recipients), SEZ (SEZWP/SEZWOP), B2CL (inter-state to unregistered above the
 * configured invoice value), B2CS (other unregistered), EXP (EXPWP/EXPWOP), CDNR (credit/debit notes), NIL (non-taxable),
 * and the SAC summary. A period moves OPEN -> PREPARED -> VALIDATED -> FILED; filing (Finance Manager) is refused when
 * the data changed after validation (checksum).
 */
@Service
@RequiredArgsConstructor
public class GstReportingService {

    private static final String GSTR1 = "GSTR1";
    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());

    private final InvoiceTaxSnapshotRepository snapshotRepository;
    private final GstReturnPeriodRepository periodRepository;
    private final CompanyGstRegistrationRepository registrationRepository;
    private final LutRegistrationRepository lutRepository;
    private final FinancialActionAuthorizer authorizer;
    private final TaxAuditService audit;
    private final TaxComplianceProperties properties;

    // ================================================================ registers and summaries

    @Transactional(readOnly = true)
    public TaxComplianceDtos.OutputGstRegister outputRegister(LocalDate from, LocalDate to, String gstin, UUID clientId) {
        requireRange(from, to);
        List<TaxComplianceDtos.OutputGstLine> lines = snapshotRepository
                .findFrozen(from, to, TaxIdentifiers.normalize(gstin), clientId).stream().map(GstReportingService::line).toList();
        List<String> warnings = new ArrayList<>(missingSnapshots(from, to));
        lines.stream().filter(l -> l.grandTotalInr() == null).forEach(l -> warnings.add("Document "
                + l.invoiceNumber() + " has no INR value (no exchange rate) and is excluded from the totals."));
        return new TaxComplianceDtos.OutputGstRegister(from, to, TaxIdentifiers.normalize(gstin), lines,
                totals(lines, l -> "INR", l -> "INR"), warnings);
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.GstTotals> customerSummary(LocalDate from, LocalDate to, String gstin) {
        requireRange(from, to);
        List<TaxComplianceDtos.OutputGstLine> lines = snapshotRepository.findFrozen(from, to, TaxIdentifiers.normalize(gstin), null)
                .stream().map(GstReportingService::line).toList();
        return totals(lines, l -> l.clientId() + "|" + l.currencyCode(),
                l -> l.clientName() + (l.customerGstin() != null ? " (" + l.customerGstin() + ")" : "") + " " + l.currencyCode());
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.GstTotals> sacSummary(LocalDate from, LocalDate to, String gstin) {
        requireRange(from, to);
        List<TaxComplianceDtos.OutputGstLine> lines = snapshotRepository.findFrozen(from, to, TaxIdentifiers.normalize(gstin), null)
                .stream().map(GstReportingService::line).toList();
        return totals(lines, l -> l.sacCode() + "|" + l.gstRate(), l -> "SAC " + l.sacCode() + " @ " + l.gstRate() + "%");
    }

    /** Export / SEZ invoices of a period checked against their treatment and LUT validity on the invoice date. */
    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.ExportInvoiceCheck> exportChecks(LocalDate from, LocalDate to) {
        requireRange(from, to);
        List<TaxComplianceDtos.ExportInvoiceCheck> result = new ArrayList<>();
        for (InvoiceTaxSnapshot s : snapshotRepository.findFrozen(from, to, null, null)) {
            GstTreatment t = s.getGstTreatment();
            if (t != GstTreatment.EXPORT_UNDER_LUT && t != GstTreatment.EXPORT_WITH_IGST
                    && t != GstTreatment.SEZ_UNDER_LUT && t != GstTreatment.SEZ_WITH_IGST) {
                continue;
            }
            List<String> problems = new ArrayList<>();
            if (t.underLut()) {
                LutRegistration lut = s.getLutId() == null ? null : lutRepository.findById(s.getLutId()).orElse(null);
                if (lut == null) {
                    problems.add("Zero-rated under LUT but no LUT is referenced.");
                } else if (s.getDocumentDate().isBefore(lut.getValidFrom()) || s.getDocumentDate().isAfter(lut.getValidTo())) {
                    problems.add("LUT " + lut.getLutReferenceNumber() + " was not valid on " + s.getDocumentDate() + ".");
                }
                if (s.getTotalGst().signum() != 0) {
                    problems.add("GST " + s.getTotalGst() + " charged on a supply under LUT.");
                }
            } else if (s.getIgstAmount().signum() == 0 && s.getTaxableAmount().signum() > 0) {
                problems.add("Export/SEZ with payment of tax but no IGST charged.");
            }
            if (t == GstTreatment.SEZ_UNDER_LUT || t == GstTreatment.SEZ_WITH_IGST) {
                if (s.getCustomerGstin() == null) {
                    problems.add("SEZ recipient without GSTIN.");
                }
            }
            result.add(new TaxComplianceDtos.ExportInvoiceCheck(s.getInvoiceId(), s.getInvoiceNumber(),
                    s.getDocumentDate(), t, s.getLutReferenceNumber(), problems.isEmpty(), problems));
        }
        return result;
    }

    // ================================================================ return periods (GSTR-1)

    @Transactional
    public TaxComplianceDtos.GstReturnPeriodView openPeriod(TaxComplianceDtos.GstReturnPeriodRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.GST_RETURN_PREPARATION);
        CompanyGstRegistration registration = registrationRepository.findById(request.gstRegistrationId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("GST registration not found."));
        YearMonth month = parsePeriod(request.periodCode());
        if (periodRepository.findByGstRegistrationIdAndReturnTypeAndPeriodCode(registration.getGstRegistrationId(),
                GSTR1, request.periodCode()).isPresent()) {
            throw new GlobalExceptionHandler.DuplicateResourceException("GSTR-1 " + request.periodCode() + " of "
                    + registration.getGstin() + " already exists.");
        }
        GstReturnPeriod period = periodRepository.save(GstReturnPeriod.builder()
                .gstRegistrationId(registration.getGstRegistrationId())
                .gstin(registration.getGstin())
                .returnType(GSTR1)
                .periodCode(request.periodCode())
                .periodStart(month.atDay(1))
                .periodEnd(month.atEndOfMonth())
                .dueDate(month.plusMonths(1).atDay(Math.min(properties.getGstr1DueDayOfMonth(),
                        month.plusMonths(1).lengthOfMonth())))
                .status(GstReturnStatus.OPEN)
                .build());
        audit.record(TaxRecordType.GST_RETURN_PERIOD, period.getGstReturnPeriodId(), "OPENED", null,
                GstReturnStatus.OPEN.name(), GSTR1 + " " + request.periodCode() + " " + registration.getGstin(), actor);
        return view(period, true);
    }

    /** (Re)prepares the period's GSTR-1 data from frozen snapshots. A FILED period is never changed. */
    @Transactional
    public TaxComplianceDtos.GstReturnPeriodView prepare(UUID periodId) {
        Actor actor = authorizer.requirePermission(FinancialAction.GST_RETURN_PREPARATION);
        GstReturnPeriod period = period(periodId);
        if (period.getStatus() == GstReturnStatus.FILED) {
            throw new GlobalExceptionHandler.ValidationException("A filed return is never re-prepared.");
        }
        GstReturnStatus from = period.getStatus();
        TaxComplianceDtos.Gstr1Data data = build(period);
        String json = toJson(data);
        period.setPreparedData(json);
        period.setPreparedChecksum(AttachmentInspector.sha256(json.getBytes(StandardCharsets.UTF_8)));
        period.setDocumentCount(data.sections().values().stream().mapToInt(List::size).sum());
        period.setTaxableValue(data.sectionTotals().stream().map(TaxComplianceDtos.GstTotals::taxableAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        period.setTotalTax(data.sectionTotals().stream().map(TaxComplianceDtos.GstTotals::totalGst)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        period.setValidationMessages(data.warnings().isEmpty() ? null : trim(String.join(" | ", data.warnings()), 4000));
        period.setStatus(GstReturnStatus.PREPARED);
        period.setPreparedBy(actor.label());
        period.setPreparedAt(LocalDateTime.now());
        period.setValidatedBy(null);
        period.setValidatedAt(null);
        audit.record(TaxRecordType.GST_RETURN_PERIOD, periodId, "PREPARED", from.name(), GstReturnStatus.PREPARED.name(),
                period.getDocumentCount() + " document(s), taxable " + period.getTaxableValue() + ", tax "
                        + period.getTotalTax(), actor);
        return view(periodRepository.save(period), true);
    }

    /** Validation: refused while any blocking problem exists (missing snapshots, invalid B2B/SEZ/export lines). */
    @Transactional
    public TaxComplianceDtos.GstReturnPeriodView validate(UUID periodId) {
        Actor actor = authorizer.requirePermission(FinancialAction.GST_RETURN_PREPARATION);
        GstReturnPeriod period = period(periodId);
        if (period.getStatus() != GstReturnStatus.PREPARED) {
            throw new GlobalExceptionHandler.ValidationException("Only a PREPARED return can be validated (current: "
                    + period.getStatus() + ").");
        }
        TaxComplianceDtos.Gstr1Data data = build(period);
        if (!AttachmentInspector.sha256(toJson(data).getBytes(StandardCharsets.UTF_8)).equals(period.getPreparedChecksum())) {
            throw new GlobalExceptionHandler.ValidationException("Approved invoices of this period changed after the "
                    + "return was prepared; prepare it again.");
        }
        if (!data.warnings().isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("The return cannot be validated: "
                    + String.join(" | ", data.warnings()));
        }
        period.setStatus(GstReturnStatus.VALIDATED);
        period.setValidatedBy(actor.label());
        period.setValidatedAt(LocalDateTime.now());
        audit.record(TaxRecordType.GST_RETURN_PERIOD, periodId, "VALIDATED", GstReturnStatus.PREPARED.name(),
                GstReturnStatus.VALIDATED.name(), null, actor);
        return view(periodRepository.save(period), true);
    }

    /** Records the filing done on the GST portal (ARN). Finance Manager only. */
    @Transactional
    public TaxComplianceDtos.GstReturnPeriodView markFiled(UUID periodId, TaxComplianceDtos.GstReturnFilingRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.GST_RETURN_FILING);
        GstReturnPeriod period = period(periodId);
        if (period.getStatus() != GstReturnStatus.VALIDATED) {
            throw new GlobalExceptionHandler.ValidationException("Only a VALIDATED return can be marked filed (current: "
                    + period.getStatus() + ").");
        }
        if (request.filedOn().isAfter(LocalDate.now())) {
            throw new GlobalExceptionHandler.ValidationException("The filing date cannot be in the future.");
        }
        if (!AttachmentInspector.sha256(toJson(build(period)).getBytes(StandardCharsets.UTF_8))
                .equals(period.getPreparedChecksum())) {
            throw new GlobalExceptionHandler.ValidationException("Approved invoices of this period changed after "
                    + "validation; prepare and validate the return again before recording its filing.");
        }
        period.setStatus(GstReturnStatus.FILED);
        period.setArn(request.arn().trim().toUpperCase());
        period.setFiledOn(request.filedOn());
        period.setFiledBy(actor.label());
        period.setFiledByUserId(actor.userId());
        audit.record(TaxRecordType.GST_RETURN_PERIOD, periodId, "FILED", GstReturnStatus.VALIDATED.name(),
                GstReturnStatus.FILED.name(), "ARN " + period.getArn() + " filed on " + request.filedOn(), actor);
        return view(periodRepository.save(period), true);
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.GstReturnPeriodView> periods() {
        return periodRepository.findAllByOrderByPeriodStartDesc().stream().map(p -> view(p, false)).toList();
    }

    @Transactional(readOnly = true)
    public TaxComplianceDtos.GstReturnPeriodView getPeriod(UUID periodId) {
        return view(period(periodId), true);
    }

    // ================================================================ GSTR-1 build

    TaxComplianceDtos.Gstr1Data build(GstReturnPeriod period) {
        List<InvoiceTaxSnapshot> snapshots = snapshotRepository.findFrozen(period.getPeriodStart(), period.getPeriodEnd(),
                period.getGstin(), null);
        Map<String, List<TaxComplianceDtos.OutputGstLine>> sections = new LinkedHashMap<>();
        for (String s : List.of("B2B", "SEZ", "B2CL", "B2CS", "EXP", "CDNR", "CDNUR", "NIL")) {
            sections.put(s, new ArrayList<>());
        }
        List<String> warnings = new ArrayList<>();
        for (InvoiceTaxSnapshot s : snapshots) {
            TaxComplianceDtos.OutputGstLine line = line(s);
            if (s.getDocumentType() != GstDocumentType.INVOICE) {
                sections.get(s.getCustomerGstin() != null ? "CDNR" : "CDNUR").add(line);
            } else {
                sections.get(section(s.getSupplyCategory())).add(line);
            }
            if (!Boolean.TRUE.equals(s.getConsistent())) {
                warnings.add("Invoice " + s.getInvoiceNumber() + ": " + s.getValidationMessages());
            }
            if ((s.getSupplyCategory() == GstSupplyCategory.B2B || s.getSupplyCategory() == GstSupplyCategory.SEZWP
                    || s.getSupplyCategory() == GstSupplyCategory.SEZWOP) && s.getCustomerGstin() == null) {
                warnings.add("Invoice " + s.getInvoiceNumber() + " is " + s.getSupplyCategory() + " without a recipient GSTIN.");
            }
            if (s.getGstTreatment().underLut() && s.getLutReferenceNumber() == null) {
                warnings.add("Invoice " + s.getInvoiceNumber() + " is zero-rated under LUT without an LUT reference.");
            }
            if (s.getGrandTotalInr() == null) {
                warnings.add("Document " + s.getInvoiceNumber() + " in " + s.getCurrencyCode()
                        + " has no INR value: record its exchange rate and review it again.");
            }
        }
        warnings.addAll(missingSnapshots(period.getPeriodStart(), period.getPeriodEnd()));
        List<TaxComplianceDtos.GstTotals> sectionTotals = new ArrayList<>();
        sections.forEach((name, lines) -> {
            if (!lines.isEmpty()) {
                sectionTotals.addAll(totals(lines, l -> name, l -> name));
            }
        });
        List<TaxComplianceDtos.OutputGstLine> all = sections.values().stream().flatMap(List::stream).toList();
        return new TaxComplianceDtos.Gstr1Data(period.getGstin(), period.getPeriodCode(), sections, sectionTotals,
                totals(all, l -> l.sacCode() + "|" + l.gstRate(), l -> "SAC " + l.sacCode() + " @ " + l.gstRate() + "%"),
                warnings);
    }

    private static String section(GstSupplyCategory category) {
        return switch (category) {
            case B2B -> "B2B";
            case SEZWP, SEZWOP -> "SEZ";
            case B2CL -> "B2CL";
            case B2CS -> "B2CS";
            case EXPWP, EXPWOP -> "EXP";
            case NIL_EXEMPT -> "NIL";
        };
    }

    private List<String> missingSnapshots(LocalDate from, LocalDate to) {
        return snapshotRepository.findApprovedWithoutSnapshot(from, to).stream()
                .map(r -> "Approved invoice " + r[1] + " has no GST snapshot (no GST registration / customer tax profile "
                        + "when it was approved) and is not in the register.")
                .toList();
    }

    // ================================================================ helpers

    static TaxComplianceDtos.OutputGstLine line(InvoiceTaxSnapshot s) {
        return new TaxComplianceDtos.OutputGstLine(s.getInvoiceId(), s.getInvoiceNumber(), s.getDocumentType(),
                s.getDocumentDate(), s.getClientId(), s.getClientName(), s.getCustomerGstin(),
                s.getPlaceOfSupplyStateCode(), s.getGstTreatment(), s.getSupplyCategory(), s.getSacCode(), s.getGstRate(),
                s.getCurrencyCode(), s.getTaxableAmount(), s.getCgstAmount(), s.getSgstAmount(), s.getIgstAmount(),
                s.getCessAmount(), s.getTotalGst(), s.getGrandTotal(), s.getLutReferenceNumber(),
                s.getOriginalInvoiceId(), s.getExchangeRate(), inrOr(s.getTaxableAmountInr(), s, s.getTaxableAmount()),
                inrOr(s.getCgstAmountInr(), s, s.getCgstAmount()), inrOr(s.getSgstAmountInr(), s, s.getSgstAmount()),
                inrOr(s.getIgstAmountInr(), s, s.getIgstAmount()), inrOr(s.getCessAmountInr(), s, s.getCessAmount()),
                inrOr(s.getTotalGstInr(), s, s.getTotalGst()), inrOr(s.getGrandTotalInr(), s, s.getGrandTotal()),
                s.getExchangeRateDate(), s.getExchangeRateSource(), s.getExchangeRateId());
    }

    /** INR value; for an INR document recorded before INR columns existed, its own amount. */
    private static BigDecimal inrOr(BigDecimal inr, InvoiceTaxSnapshot s, BigDecimal documentAmount) {
        return inr != null ? inr : "INR".equalsIgnoreCase(s.getCurrencyCode()) ? documentAmount : null;
    }

    /** Totals of lines grouped by key, in INR (GST is reported in INR); credit notes are subtracted. */
    private static List<TaxComplianceDtos.GstTotals> totals(List<TaxComplianceDtos.OutputGstLine> lines,
                                                            Function<TaxComplianceDtos.OutputGstLine, String> key,
                                                            Function<TaxComplianceDtos.OutputGstLine, String> label) {
        Map<String, BigDecimal[]> sums = new TreeMap<>();
        Map<String, String> labels = new TreeMap<>();
        Map<String, Long> counts = new TreeMap<>();
        for (TaxComplianceDtos.OutputGstLine l : lines) {
            if (l.grandTotalInr() == null) {
                continue; // no INR value: reported as a warning, never added in another currency
            }
            String k = key.apply(l);
            labels.putIfAbsent(k, label.apply(l));
            counts.merge(k, 1L, Long::sum);
            BigDecimal[] a = sums.computeIfAbsent(k, x -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
            BigDecimal sign = l.documentType() == GstDocumentType.CREDIT_NOTE ? BigDecimal.ONE.negate() : BigDecimal.ONE;
            a[0] = a[0].add(l.taxableAmountInr().multiply(sign));
            a[1] = a[1].add(l.cgstAmountInr().multiply(sign));
            a[2] = a[2].add(l.sgstAmountInr().multiply(sign));
            a[3] = a[3].add(l.igstAmountInr().multiply(sign));
            a[4] = a[4].add(l.cessAmountInr().multiply(sign));
            a[5] = a[5].add(l.totalGstInr().multiply(sign));
        }
        List<TaxComplianceDtos.GstTotals> result = new ArrayList<>();
        sums.forEach((k, a) -> result.add(new TaxComplianceDtos.GstTotals(k, labels.get(k), counts.get(k), a[0], a[1],
                a[2], a[3], a[4], a[5])));
        return result;
    }

    private TaxComplianceDtos.GstReturnPeriodView view(GstReturnPeriod p, boolean withData) {
        TaxComplianceDtos.Gstr1Data data = null;
        if (withData && p.getPreparedData() != null) {
            try {
                data = JSON.readValue(p.getPreparedData(), TaxComplianceDtos.Gstr1Data.class);
            } catch (Exception ex) {
                data = null;
            }
        }
        return new TaxComplianceDtos.GstReturnPeriodView(p.getGstReturnPeriodId(), p.getGstRegistrationId(), p.getGstin(),
                p.getReturnType(), p.getPeriodCode(), p.getPeriodStart(), p.getPeriodEnd(), p.getDueDate(), p.getStatus(),
                p.getDocumentCount(), p.getTaxableValue(), p.getTotalTax(),
                p.getValidationMessages() == null ? List.of() : List.of(p.getValidationMessages().split(" \\| ")),
                p.getPreparedBy(), p.getPreparedAt(), p.getValidatedBy(), p.getValidatedAt(), p.getArn(), p.getFiledOn(),
                p.getFiledBy(), data, withData ? audit.history(TaxRecordType.GST_RETURN_PERIOD, p.getGstReturnPeriodId())
                : List.of());
    }

    private GstReturnPeriod period(UUID id) {
        return periodRepository.findById(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("GST return period not found."));
    }

    private static YearMonth parsePeriod(String code) {
        if (code == null || !code.matches("^(0[1-9]|1[0-2])[0-9]{4}$")) {
            throw new GlobalExceptionHandler.ValidationException("The period code is MMYYYY (e.g. 112026).");
        }
        return YearMonth.of(Integer.parseInt(code.substring(2)), Integer.parseInt(code.substring(0, 2)));
    }

    private static String toJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("GSTR-1 data could not be serialized.", ex);
        }
    }

    private static void requireRange(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw new GlobalExceptionHandler.ValidationException("fromDate and toDate are required, toDate not before fromDate.");
        }
    }

    private static String trim(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
