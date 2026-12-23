package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsCertificate;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction;
import com.AccountReceivableManagement.entity.tax_compliance.Form26asEntry;
import com.AccountReceivableManagement.entity.tax_compliance.Form26asImport;
import com.AccountReceivableManagement.entity_enums.tax_compliance.Form26asEntryStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.Form26asImportStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsReconciliationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.tax_compliance.CustomerTdsCertificateRepository;
import com.AccountReceivableManagement.repo.tax_compliance.CustomerTdsDeductionRepository;
import com.AccountReceivableManagement.repo.tax_compliance.Form26asEntryRepository;
import com.AccountReceivableManagement.repo.tax_compliance.Form26asImportRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.incoming_email.AttachmentInspector;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * TDS receivable reconciliation (Level 7). No government portal integration exists: Finance uploads the customer's
 * Form 16A (linked to the deductions it certifies) and the Form 26AS / AIS file downloaded from the portal (CSV).
 * <p>
 * Matching key: deductor TAN + section + financial year + quarter. For each key the TDS in the file is compared with
 * the ACTIVE AR deductions; equal (within the configured tolerance) = agrees, otherwise mismatched. An import is
 * first PREVIEWED (lines validated, matches shown, nothing changed) and only a CONFIRMED import changes deduction
 * statuses.
 * <p>
 * Tax-credit verification: an agreeing key reconciles its deductions only when EVERY line of the key has booking
 * status F (Final) and carries the company's PAN ({@code ar.tax-compliance.deductee-pan}, the optional 8th column
 * {@code deductee_pan}). Otherwise its lines are PENDING_VERIFICATION and the deductions are left unchanged - a
 * provisional (P), unmatched (U) or overbooked (O) entry, a file without deductee PAN (the older 7-column format) or a
 * deployment without a configured PAN never verifies a tax credit. A line whose PAN is another taxpayer's is invalid.
 * <ul>
 *   <li>key agrees and verified -> RECONCILED (the tax credit is the verification; customer evidence - documents,
 *       Form 131 / 16A - is tracked separately on the deduction);</li>
 *   <li>key agrees, not verified -> unchanged (pending);</li>
 *   <li>key mismatched -> MISMATCHED;</li>
 *   <li>an ACTIVE, unreconciled deduction of the file's financial year, dated on or before the file's latest
 *       transaction, whose key is absent from the file -> NOT_REFLECTED - only for a file proven to be the company's
 *       own statement (at least one line carries the configured PAN).</li>
 * </ul>
 * Certificates (kept API; no longer part of the primary workflow): a certificate is customer evidence and never
 * verifies a tax credit. Linking agreeing deductions moves only those without tax-credit evidence (DEDUCTED_BY_CUSTOMER
 * / CERTIFICATE_PENDING) to CERTIFICATE_RECEIVED and leaves every other status as it is - it never reconciles;
 * MISMATCHED when the linked total differs from the certified amount. Every change is in the deduction's audit history.
 */
@Service
@RequiredArgsConstructor
public class TdsReconciliationService {

    public static final String CSV_HEADER =
            "deductor_name,deductor_tan,section,transaction_date,amount_paid,tds_deposited,booking_status";

    /** The same columns plus the deductee PAN; the 7-column format stays accepted (no PAN verification). */
    public static final String CSV_HEADER_WITH_PAN = CSV_HEADER + ",deductee_pan";

    /** Booking status of a verified tax credit (Form 168 / 26AS "F" = Final). */
    static final String FINAL_BOOKING = "F";

    private static final DateTimeFormatter DATE = new DateTimeFormatterBuilder().parseCaseInsensitive()
            .appendPattern("[yyyy-MM-dd][dd-MMM-yyyy][dd/MM/yyyy]").toFormatter(Locale.ENGLISH);

    private final CustomerTdsDeductionRepository deductionRepository;
    private final CustomerTdsCertificateRepository certificateRepository;
    private final Form26asImportRepository importRepository;
    private final Form26asEntryRepository entryRepository;
    private final FinancialActionAuthorizer authorizer;
    private final TaxAuditService audit;
    private final TaxComplianceProperties properties;

    /** TDS verification follow-ups; setter-injected and optional (existing constructions keep working). */
    private com.AccountReceivableManagement.service_Imple.collections.TdsFollowUpService followUps;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFollowUps(com.AccountReceivableManagement.service_Imple.collections.TdsFollowUpService followUps) {
        this.followUps = followUps;
    }

    // ================================================================ Form 16A certificates

    @Transactional
    public TaxComplianceDtos.TdsCertificateView createCertificate(TaxComplianceDtos.TdsCertificateRequest r) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_RECONCILIATION);
        String tan = TaxIdentifiers.requireTan(r.customerTan(), "Deductor TAN");
        String fy = TaxIdentifiers.requireFinancialYear(r.financialYear());
        String quarter = TaxIdentifiers.requireQuarter(r.quarter());
        String number = r.certificateNumber().trim().toUpperCase(Locale.ROOT);
        if (certificateRepository.existsByCustomerTanIgnoreCaseAndCertificateNumberIgnoreCase(tan, number)) {
            throw new GlobalExceptionHandler.DuplicateResourceException("Certificate " + number + " of TAN " + tan
                    + " is already recorded.");
        }
        CustomerTdsCertificate certificate;
        try {
            certificate = certificateRepository.saveAndFlush(CustomerTdsCertificate.builder()
                    .clientId(r.clientId())
                    .certificateNumber(number)
                    .customerTan(tan)
                    .sectionCode(r.sectionCode().trim().toUpperCase(Locale.ROOT))
                    .financialYear(fy)
                    .quarter(quarter)
                    .certificateDate(r.certificateDate())
                    .certifiedAmount(r.certifiedAmount())
                    .remarks(r.remarks())
                    .createdBy(actor.label())
                    .createdByUserId(actor.userId())
                    .build());
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException("This certificate is already recorded.");
        }
        audit.record(TaxRecordType.TDS_CERTIFICATE, certificate.getCertificateId(), "CREATED", null, null,
                TdsForms.certificate(fy) + " " + number + " " + fy + " " + quarter + " for " + r.certifiedAmount(), actor);
        if (r.tdsDeductionIds() != null && !r.tdsDeductionIds().isEmpty()) {
            link(certificate, r.tdsDeductionIds(), actor);
        }
        return certificateView(certificate);
    }

    @Transactional
    public TaxComplianceDtos.TdsCertificateView linkDeductions(UUID certificateId, List<UUID> deductionIds) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_RECONCILIATION);
        CustomerTdsCertificate certificate = certificate(certificateId);
        link(certificate, deductionIds, actor);
        return certificateView(certificate);
    }

    @Transactional
    public TaxComplianceDtos.TdsCertificateView uploadCertificateDocument(UUID certificateId, MultipartFile file) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_RECONCILIATION);
        CustomerTdsCertificate certificate = certificate(certificateId);
        certificate.setDocumentId(audit.store(TaxRecordType.TDS_CERTIFICATE, certificateId, file, actor).getTaxDocumentId());
        return certificateView(certificateRepository.save(certificate));
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.TdsCertificateView> certificates(UUID clientId) {
        List<CustomerTdsCertificate> rows = clientId != null
                ? certificateRepository.findByClientIdOrderByFinancialYearDescQuarterDesc(clientId)
                : certificateRepository.findAll();
        return rows.stream().map(this::certificateView).toList();
    }

    private void link(CustomerTdsCertificate certificate, List<UUID> deductionIds, Actor actor) {
        List<CustomerTdsDeduction> linked = new ArrayList<>(deductionRepository.findByCertificateId(certificate.getCertificateId()));
        for (UUID id : deductionIds) {
            CustomerTdsDeduction d = deductionRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("TDS deduction " + id + " not found."));
            if (d.getStatus() != TdsDeductionStatus.ACTIVE) {
                throw new GlobalExceptionHandler.ValidationException("TDS deduction " + id + " is " + d.getStatus()
                        + ": only an accepted (ACTIVE) deduction is a TDS receivable to certify"
                        + (d.getStatus() == TdsDeductionStatus.PENDING_ACCEPTANCE
                        ? "; record the " + TdsForms.certificate(d.getDeductionDate())
                        + " number on the claim as its evidence and have Finance accept it." : "."));
            }
            if (!d.getClientId().equals(certificate.getClientId()) || !d.getCustomerTan().equals(certificate.getCustomerTan())
                    || !d.getSectionCode().equals(certificate.getSectionCode())
                    || !d.getFinancialYear().equals(certificate.getFinancialYear())
                    || !d.getQuarter().equals(certificate.getQuarter())) {
                throw new GlobalExceptionHandler.ValidationException("TDS deduction on invoice " + d.getInvoiceNumber()
                        + " (" + d.getCustomerTan() + ", " + d.getSectionCode() + ", " + d.getFinancialYear() + " "
                        + d.getQuarter() + ") is not covered by certificate " + certificate.getCertificateNumber() + ".");
            }
            if (d.getCertificateId() != null && !d.getCertificateId().equals(certificate.getCertificateId())) {
                throw new GlobalExceptionHandler.ValidationException("TDS deduction on invoice " + d.getInvoiceNumber()
                        + " is already linked to another certificate.");
            }
            if (d.getCertificateId() == null) {
                d.setCertificateId(certificate.getCertificateId());
                d.setCertificateNumber(certificate.getCertificateNumber());
                linked.add(d);
            }
        }
        BigDecimal total = linked.stream().map(TdsSettlementService::inr).reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean agrees = total.subtract(certificate.getCertifiedAmount()).abs()
                .compareTo(properties.getTdsVarianceTolerance()) <= 0;
        for (CustomerTdsDeduction d : linked) {
            TdsReconciliationStatus from = d.getReconciliationStatus();
            // a certificate is customer evidence: it never reconciles (only a verified tax credit does)
            TdsReconciliationStatus to = !agrees ? TdsReconciliationStatus.MISMATCHED
                    : from == TdsReconciliationStatus.DEDUCTED_BY_CUSTOMER || from == TdsReconciliationStatus.CERTIFICATE_PENDING
                    ? TdsReconciliationStatus.CERTIFICATE_RECEIVED : from;
            String form = TdsForms.certificate(certificate.getFinancialYear());
            setStatus(d, to, agrees ? form + " " + certificate.getCertificateNumber() + " received"
                    : form + " " + certificate.getCertificateNumber() + " certifies " + certificate.getCertifiedAmount()
                    + " but linked deductions total " + total, actor);
        }
    }

    private TaxComplianceDtos.TdsCertificateView certificateView(CustomerTdsCertificate c) {
        List<CustomerTdsDeduction> linked = deductionRepository.findByCertificateId(c.getCertificateId());
        BigDecimal total = linked.stream().filter(d -> d.getStatus() == TdsDeductionStatus.ACTIVE)
                .map(TdsSettlementService::inr).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new TaxComplianceDtos.TdsCertificateView(c.getCertificateId(), c.getClientId(), c.getCertificateNumber(),
                c.getCustomerTan(), c.getSectionCode(), c.getFinancialYear(), c.getQuarter(), c.getCertificateDate(),
                c.getCertifiedAmount(), total, c.getCertifiedAmount().subtract(total), c.getDocumentId(), c.getRemarks(),
                c.getCreatedBy(), c.getCreatedAt(), linked.stream().map(CustomerTdsDeduction::getTdsDeductionId).toList());
    }

    private CustomerTdsCertificate certificate(UUID id) {
        return certificateRepository.findById(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Certificate not found."));
    }

    // ================================================================ manual reconciliation

    @Transactional
    public TaxComplianceDtos.TdsDeductionView reconcileManually(UUID deductionId,
                                                                TaxComplianceDtos.ManualReconciliationRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_RECONCILIATION);
        CustomerTdsDeduction d = deductionRepository.findByIdForUpdate(deductionId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("TDS deduction not found."));
        if (d.getStatus() != TdsDeductionStatus.ACTIVE) {
            throw new GlobalExceptionHandler.ValidationException("Only an accepted (ACTIVE) TDS deduction can be "
                    + "reconciled (this one is " + d.getStatus() + ").");
        }
        if (request.reconciliationStatus() == TdsReconciliationStatus.REVERSED) {
            throw new GlobalExceptionHandler.ValidationException("Reverse the deduction instead (it changes the balance).");
        }
        if (request.reconciliationStatus() == TdsReconciliationStatus.REJECTED) {
            throw new GlobalExceptionHandler.ValidationException("An accepted deduction is not rejected: reverse it "
                    + "(it changes the balance), or mark it MISMATCHED to follow up the discrepancy.");
        }
        setStatus(d, request.reconciliationStatus(), "Manual: " + request.note(), actor);
        if (request.reconciliationStatus() == TdsReconciliationStatus.RECONCILED) {
            d.setReconciledBy(actor.label());
            d.setReconciledAt(LocalDateTime.now());
        }
        return TdsSettlementService.view(deductionRepository.save(d));
    }

    // ================================================================ Form 26AS / AIS import

    /** Parses and validates the file and previews the matching; nothing about deductions changes yet. */
    @Transactional
    public TaxComplianceDtos.Form26asImportView importFile(MultipartFile file, String sourceType, String financialYear) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_RECONCILIATION);
        String fy = TaxIdentifiers.requireFinancialYear(financialYear);
        String source = sourceType == null || sourceType.isBlank() ? "FORM_26AS" : sourceType.trim().toUpperCase(Locale.ROOT);
        if (!source.equals("FORM_26AS") && !source.equals("AIS")) {
            throw new GlobalExceptionHandler.ValidationException("sourceType must be FORM_26AS or AIS.");
        }
        if (file == null || file.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("Select the CSV file to import.");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException ex) {
            throw new GlobalExceptionHandler.ValidationException("The file could not be read.");
        }
        String checksum = AttachmentInspector.sha256(content);
        if (importRepository.existsByActiveChecksum(checksum)) {
            throw new GlobalExceptionHandler.DuplicateResourceException("This file was already imported.");
        }
        List<String> lines = new String(content, StandardCharsets.UTF_8).lines()
                .map(String::strip).filter(l -> !l.isEmpty()).toList();
        String header = lines.isEmpty() ? "" : normalizeHeader(lines.get(0));
        boolean withPan = header.equals(CSV_HEADER_WITH_PAN);
        if (!withPan && !header.equals(CSV_HEADER)) {
            throw new GlobalExceptionHandler.ValidationException("The file must be CSV with the header: "
                    + CSV_HEADER_WITH_PAN + " (or, without PAN verification, " + CSV_HEADER + ")");
        }
        Form26asImport imp = importRepository.save(Form26asImport.builder()
                .sourceType(source).financialYear(fy).fileName(AttachmentInspector.sanitize(file.getOriginalFilename()))
                .checksumSha256(checksum).activeChecksum(checksum).status(Form26asImportStatus.PREVIEWED)
                .totalLines(lines.size() - 1).invalidLines(0).importedBy(actor.label())
                .importedByUserId(actor.userId()).build());
        imp.setDocumentId(audit.storeBytes(TaxRecordType.FORM26AS_IMPORT, imp.getForm26asImportId(), imp.getFileName(),
                "text/csv", content, actor).getTaxDocumentId());
        int invalid = 0;
        for (int i = 1; i < lines.size(); i++) {
            Form26asEntry entry = parse(imp.getForm26asImportId(), i, lines.get(i), fy, withPan);
            if (entry.getStatus() == Form26asEntryStatus.INVALID) {
                invalid++;
            }
            entryRepository.save(entry);
        }
        imp.setInvalidLines(invalid);
        match(imp, false, actor);
        audit.record(TaxRecordType.FORM26AS_IMPORT, imp.getForm26asImportId(), "PREVIEWED", null,
                Form26asImportStatus.PREVIEWED.name(), (lines.size() - 1) + " line(s), " + invalid + " invalid", actor);
        return importView(importRepository.save(imp));
    }

    /** Applies the (re-computed) matching to deduction reconciliation statuses. */
    @Transactional
    public TaxComplianceDtos.Form26asImportView confirmImport(UUID importId) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_RECONCILIATION);
        Form26asImport imp = importRepository.findById(importId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Import not found."));
        if (imp.getStatus() != Form26asImportStatus.PREVIEWED) {
            throw new GlobalExceptionHandler.ValidationException("Only a previewed import can be confirmed (current: "
                    + imp.getStatus() + ").");
        }
        match(imp, true, actor);
        imp.setStatus(Form26asImportStatus.CONFIRMED);
        imp.setConfirmedBy(actor.label());
        imp.setConfirmedAt(LocalDateTime.now());
        audit.record(TaxRecordType.FORM26AS_IMPORT, importId, "CONFIRMED", Form26asImportStatus.PREVIEWED.name(),
                Form26asImportStatus.CONFIRMED.name(), imp.getMatchedLines() + " line(s) matched", actor);
        return importView(importRepository.save(imp));
    }

    @Transactional
    public TaxComplianceDtos.Form26asImportView discardImport(UUID importId, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_RECONCILIATION);
        Form26asImport imp = importRepository.findById(importId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Import not found."));
        if (imp.getStatus() != Form26asImportStatus.PREVIEWED) {
            throw new GlobalExceptionHandler.ValidationException("Only a previewed import can be discarded.");
        }
        imp.setStatus(Form26asImportStatus.DISCARDED);
        imp.setActiveChecksum(null);
        audit.record(TaxRecordType.FORM26AS_IMPORT, importId, "DISCARDED", Form26asImportStatus.PREVIEWED.name(),
                Form26asImportStatus.DISCARDED.name(), reason, actor);
        return importView(importRepository.save(imp));
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.Form26asImportView> imports() {
        return importRepository.findAllByOrderByCreatedAtDesc().stream()
                .map(i -> new TaxComplianceDtos.Form26asImportView(i.getForm26asImportId(), i.getSourceType(),
                        i.getFinancialYear(), i.getFileName(), i.getStatus(), i.getTotalLines(), i.getInvalidLines(),
                        i.getMatchedLines(), i.getImportedBy(), i.getCreatedAt(), i.getConfirmedBy(),
                        i.getConfirmedAt(), List.of(), pendingLines(i), deducteePanStatus()))
                .toList();
    }

    @Transactional(readOnly = true)
    public TaxComplianceDtos.Form26asImportView getImport(UUID importId) {
        return importView(importRepository.findById(importId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Import not found.")));
    }

    /** Lines of confirmed imports that matched nothing in AR or disagree with it - Finance's follow-up list. */
    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.Form26asEntryView> unmatchedEntries() {
        List<TaxComplianceDtos.Form26asEntryView> result = new ArrayList<>();
        for (Form26asEntryStatus status : List.of(Form26asEntryStatus.UNMATCHED, Form26asEntryStatus.MISMATCHED,
                Form26asEntryStatus.PENDING_VERIFICATION)) {
            entryRepository.findByStatusOrderByFinancialYearAscQuarterAsc(status).stream()
                    .filter(e -> importRepository.findById(e.getForm26asImportId())
                            .map(i -> i.getStatus() == Form26asImportStatus.CONFIRMED).orElse(false))
                    // a pending line stops being a follow-up once its deductions were reconciled (e.g. by a later
                    // final entry)
                    .filter(e -> status != Form26asEntryStatus.PENDING_VERIFICATION || deductionRepository
                            .findActiveForMatching(e.getDeductorTan(), e.getSectionCode(), e.getFinancialYear(),
                                    e.getQuarter()).stream()
                            .anyMatch(d -> d.getReconciliationStatus() != TdsReconciliationStatus.RECONCILED))
                    .map(this::entryView).forEach(result::add);
        }
        return result;
    }

    private void match(Form26asImport imp, boolean apply, Actor actor) {
        List<Form26asEntry> entries = entryRepository.findByForm26asImportIdOrderByLineNumberAsc(imp.getForm26asImportId());
        Map<String, List<Form26asEntry>> byKey = new LinkedHashMap<>();
        LocalDate latest = null;
        for (Form26asEntry e : entries) {
            if (e.getStatus() == Form26asEntryStatus.INVALID) {
                continue;
            }
            byKey.computeIfAbsent(key(e.getDeductorTan(), e.getSectionCode(), e.getFinancialYear(), e.getQuarter()),
                    k -> new ArrayList<>()).add(e);
            if (latest == null || e.getTransactionDate().isAfter(latest)) {
                latest = e.getTransactionDate();
            }
        }
        int matched = 0;
        String companyPan = companyPan();
        // NOT_REFLECTED is concluded only from a statement proven to be the company's own (a line carries its PAN)
        boolean ownStatement = companyPan != null && entries.stream()
                .anyMatch(e -> e.getStatus() != Form26asEntryStatus.INVALID && companyPan.equals(e.getDeducteePan()));
        Map<UUID, Boolean> seen = new HashMap<>();
        for (List<Form26asEntry> group : byKey.values()) {
            Form26asEntry f = group.get(0);
            List<CustomerTdsDeduction> ar = deductionRepository.findActiveForMatching(f.getDeductorTan(),
                    f.getSectionCode(), f.getFinancialYear(), f.getQuarter());
            BigDecimal fileTotal = group.stream().map(Form26asEntry::getTdsAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal arTotal = ar.stream().map(TdsSettlementService::inr).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal difference = fileTotal.subtract(arTotal);
            boolean equal = difference.abs().compareTo(properties.getTdsVarianceTolerance()) <= 0;
            // a group-level amount match verifies the tax credit only when every line of the group is verified
            List<String> unverified = unverifiedReasons(group, companyPan);
            boolean verified = unverified.isEmpty();
            Form26asEntryStatus status = ar.isEmpty() ? Form26asEntryStatus.UNMATCHED
                    : !equal ? Form26asEntryStatus.MISMATCHED
                    : verified ? Form26asEntryStatus.MATCHED : Form26asEntryStatus.PENDING_VERIFICATION;
            UUID clientId = ar.isEmpty() ? null : ar.get(0).getClientId();
            for (Form26asEntry e : group) {
                e.setStatus(status);
                e.setClientId(clientId);
                e.setArTdsAmount(arTotal);
                e.setDifferenceAmount(difference);
                e.setMessage(ar.isEmpty() ? "No TDS deduction recorded in AR for this TAN / section / quarter."
                        : equal && !verified ? "Agrees with " + ar.size() + " AR deduction(s), but the tax credit is not "
                        + "verified: " + String.join("; ", unverified) + ". The deductions stay pending until a final "
                        + "entry carrying the company's PAN is imported."
                        : equal ? "Agrees with " + ar.size() + " AR deduction(s); booking final, deductee PAN verified."
                        : (imp.getSourceType() != null && imp.getSourceType().equals("AIS") ? "AIS"
                        : TdsForms.taxCreditStatement(f.getFinancialYear())) + " shows " + fileTotal + ", AR records "
                        + arTotal + " for this TAN / section / quarter.");
                entryRepository.save(e);
                if (status == Form26asEntryStatus.MATCHED) {
                    matched++;
                }
            }
            for (CustomerTdsDeduction d : ar) {
                seen.put(d.getTdsDeductionId(), Boolean.TRUE);
                if (!apply) {
                    continue;
                }
                if (equal && !verified) {
                    // pending: the deduction keeps its status until a verified (final, PAN-matched) entry is imported
                    continue;
                }
                if (equal) {
                    d.setMatchedForm26asEntryId(group.get(0).getForm26asEntryId());
                    setStatus(d, TdsReconciliationStatus.RECONCILED, imp.getSourceType() + " import "
                            + imp.getForm26asImportId() + ": tax credit verified (" + fileTotal + ", booking F, deductee PAN "
                            + companyPan + ")", actor);
                    d.setReconciledBy(actor.label());
                    d.setReconciledAt(LocalDateTime.now());
                } else {
                    setStatus(d, TdsReconciliationStatus.MISMATCHED, imp.getSourceType() + " shows " + fileTotal
                            + " for " + f.getDeductorTan() + " " + f.getSectionCode() + " " + f.getQuarter()
                            + ", AR records " + arTotal, actor);
                }
                deductionRepository.save(d);
            }
        }
        imp.setMatchedLines(matched);
        if (apply && latest != null && ownStatement) {
            LocalDate cutoff = latest;
            for (CustomerTdsDeduction d : deductionRepository.search(null, imp.getFinancialYear(), null, null,
                    TdsDeductionStatus.ACTIVE, null)) {
                if (!seen.containsKey(d.getTdsDeductionId()) && !d.getDeductionDate().isAfter(cutoff)
                        && d.getReconciliationStatus() != TdsReconciliationStatus.RECONCILED) {
                    setStatus(d, TdsReconciliationStatus.NOT_REFLECTED, imp.getSourceType() + " import "
                            + imp.getForm26asImportId() + " has no entry for " + d.getCustomerTan() + " "
                            + d.getSectionCode() + " " + d.getQuarter(), actor);
                    deductionRepository.save(d);
                }
            }
        }
    }

    private Form26asEntry parse(UUID importId, int lineNumber, String line, String fy, boolean withPan) {
        List<String> cells = splitCsv(line);
        Form26asEntry.Form26asEntryBuilder b = Form26asEntry.builder().form26asImportId(importId).lineNumber(lineNumber);
        List<String> problems = new ArrayList<>();
        int columns = withPan ? 8 : 7;
        if (cells.size() < columns) {
            return b.status(Form26asEntryStatus.INVALID).message("Expected " + columns + " columns, found " + cells.size()
                    + ".").build();
        }
        if (withPan) {
            String pan = TaxIdentifiers.normalize(cells.get(7));
            b.deducteePan(pan);
            String companyPan = companyPan();
            if (pan != null && !TaxIdentifiers.validPan(pan)) {
                problems.add("Deductee PAN '" + cells.get(7) + "' is not a valid PAN.");
            } else if (pan != null && companyPan != null && !pan.equals(companyPan)) {
                problems.add("Deductee PAN " + pan + " is not the company's PAN: the line belongs to another taxpayer's "
                        + "statement.");
            }
        }
        b.deductorName(cells.get(0));
        String tan = TaxIdentifiers.normalize(cells.get(1));
        b.deductorTan(tan);
        try {
            TaxIdentifiers.requireTan(tan, "Deductor TAN");
        } catch (GlobalExceptionHandler.ValidationException ex) {
            problems.add(ex.getMessage());
        }
        String section = TaxIdentifiers.normalize(cells.get(2));
        b.sectionCode(section);
        if (section == null) {
            problems.add("Section is missing.");
        }
        try {
            LocalDate date = LocalDate.parse(cells.get(3).trim(), DATE);
            b.transactionDate(date).financialYear(TaxIdentifiers.financialYear(date)).quarter(TaxIdentifiers.quarter(date));
            if (!TaxIdentifiers.financialYear(date).equals(fy)) {
                problems.add("Transaction date " + date + " is outside financial year " + fy + ".");
            }
        } catch (RuntimeException ex) {
            problems.add("Transaction date '" + cells.get(3) + "' is not a date (yyyy-MM-dd or dd-MMM-yyyy).");
        }
        b.amountPaid(amount(cells.get(4), "Amount paid", problems));
        BigDecimal tds = amount(cells.get(5), "TDS deposited", problems);
        b.tdsAmount(tds);
        b.bookingStatus(TaxIdentifiers.normalize(cells.get(6)));
        return b.status(problems.isEmpty() ? Form26asEntryStatus.UNMATCHED : Form26asEntryStatus.INVALID)
                .message(problems.isEmpty() ? null : String.join(" ", problems)).build();
    }

    private static BigDecimal amount(String value, String what, List<String> problems) {
        try {
            return new BigDecimal(value.trim().replace(",", "")).setScale(2, java.math.RoundingMode.HALF_UP);
        } catch (RuntimeException ex) {
            problems.add(what + " '" + value + "' is not a number.");
            return null;
        }
    }

    /** Comma-separated values with optional double quotes (a quoted value may contain commas). */
    static List<String> splitCsv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == ',' && !quoted) {
                cells.add(cell.toString().trim());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString().trim());
        return cells;
    }

    private static String normalizeHeader(String header) {
        return header.replace("﻿", "").replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String key(String tan, String section, String fy, String quarter) {
        return tan + "|" + section + "|" + fy + "|" + quarter;
    }

    private void setStatus(CustomerTdsDeduction d, TdsReconciliationStatus to, String note, Actor actor) {
        TdsReconciliationStatus from = d.getReconciliationStatus();
        d.setReconciliationStatus(to);
        d.setReconciliationNote(note.length() > 1000 ? note.substring(0, 1000) : note);
        audit.record(TaxRecordType.TDS_DEDUCTION, d.getTdsDeductionId(), "RECONCILIATION", from.name(), to.name(), note,
                actor);
        // certificate pending -> tax credit pending -> discrepancy / reconciled: one open TDS follow-up at a time
        if (followUps != null) {
            followUps.sync(d, actor);
        }
    }

    private TaxComplianceDtos.Form26asImportView importView(Form26asImport i) {
        return new TaxComplianceDtos.Form26asImportView(i.getForm26asImportId(), i.getSourceType(), i.getFinancialYear(),
                i.getFileName(), i.getStatus(), i.getTotalLines(), i.getInvalidLines(), i.getMatchedLines(),
                i.getImportedBy(), i.getCreatedAt(), i.getConfirmedBy(), i.getConfirmedAt(),
                entryRepository.findByForm26asImportIdOrderByLineNumberAsc(i.getForm26asImportId()).stream()
                        .map(this::entryView).toList(), pendingLines(i), deducteePanStatus());
    }

    private int pendingLines(Form26asImport i) {
        return (int) entryRepository.findByForm26asImportIdOrderByLineNumberAsc(i.getForm26asImportId()).stream()
                .filter(e -> e.getStatus() == Form26asEntryStatus.PENDING_VERIFICATION).count();
    }

    TaxComplianceDtos.Form26asEntryView entryView(Form26asEntry e) {
        String companyPan = companyPan();
        // true: the line carries the configured company PAN; false: another PAN; null: not verifiable (no PAN on the
        // line, or no valid PAN configured)
        Boolean panVerified = e.getDeducteePan() == null || companyPan == null ? null : companyPan.equals(e.getDeducteePan());
        return new TaxComplianceDtos.Form26asEntryView(e.getForm26asEntryId(), e.getLineNumber(), e.getDeductorName(),
                e.getDeductorTan(), e.getSectionCode(), e.getTransactionDate(), e.getFinancialYear(), e.getQuarter(),
                e.getAmountPaid(), e.getTdsAmount(), e.getBookingStatus(), e.getStatus(), e.getClientId(),
                e.getArTdsAmount(), e.getDifferenceAmount(), e.getMessage(), e.getDeducteePan(), panVerified,
                FINAL_BOOKING.equals(e.getBookingStatus()));
    }

    /** The configured company PAN (ar.tax-compliance.deductee-pan), or null when it is not configured or not valid. */
    String companyPan() {
        String pan = TaxIdentifiers.normalize(properties.getDeducteePan());
        return pan != null && TaxIdentifiers.validPan(pan) ? pan : null;
    }

    /** CONFIGURED, NOT_CONFIGURED or INVALID - for the import screen. */
    String deducteePanStatus() {
        String pan = TaxIdentifiers.normalize(properties.getDeducteePan());
        return pan == null ? "NOT_CONFIGURED" : TaxIdentifiers.validPan(pan) ? "CONFIGURED" : "INVALID";
    }

    /** Why the lines of one matching key do not verify a tax credit (empty: verified). */
    private List<String> unverifiedReasons(List<Form26asEntry> group, String companyPan) {
        java.util.LinkedHashSet<String> reasons = new java.util.LinkedHashSet<>();
        for (Form26asEntry e : group) {
            if (!FINAL_BOOKING.equals(e.getBookingStatus())) {
                reasons.add("booking status " + bookingLabel(e.getBookingStatus()) + " is not F (Final)");
            }
            if (companyPan == null) {
                reasons.add("INVALID".equals(deducteePanStatus())
                        ? "the configured company PAN (ar.tax-compliance.deductee-pan) is not a valid PAN"
                        : "the company PAN is not configured (ar.tax-compliance.deductee-pan)");
            } else if (e.getDeducteePan() == null) {
                reasons.add("the file has no deductee PAN");
            }
        }
        return new ArrayList<>(reasons);
    }

    private static String bookingLabel(String status) {
        if (status == null) {
            return "(missing)";
        }
        return switch (status) {
            case "P" -> "P (Provisional)";
            case "U" -> "U (Unmatched)";
            case "O" -> "O (Overbooked)";
            default -> status;
        };
    }
}
