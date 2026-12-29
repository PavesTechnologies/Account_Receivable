package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.tax_compliance.ApprovableTaxRecord;
import com.AccountReceivableManagement.entity.tax_compliance.CompanyGstRegistration;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import com.AccountReceivableManagement.entity.tax_compliance.GstRateConfiguration;
import com.AccountReceivableManagement.entity.tax_compliance.LutRegistration;
import com.AccountReceivableManagement.entity.tax_compliance.SacCode;
import com.AccountReceivableManagement.entity.tax_compliance.TaxDocument;
import com.AccountReceivableManagement.entity.tax_compliance.TdsSection;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstRegistrationType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.LutVerificationStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsThresholdType;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.tax_compliance.CompanyGstRegistrationRepository;
import com.AccountReceivableManagement.repo.tax_compliance.CustomerTaxProfileRepository;
import com.AccountReceivableManagement.repo.tax_compliance.GstRateConfigurationRepository;
import com.AccountReceivableManagement.repo.tax_compliance.LutRegistrationRepository;
import com.AccountReceivableManagement.repo.tax_compliance.SacCodeRepository;
import com.AccountReceivableManagement.repo.tax_compliance.TdsSectionRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * Centralized tax configuration (Level 1) and customer tax profiles (Level 2), all maker-checker:
 * <ul>
 *   <li>Any finance role creates or corrects a record; it is saved PENDING_APPROVAL and used by nothing.</li>
 *   <li>A Finance Manager other than the maker approves it (or rejects it with a reason). Approval re-validates it
 *       and refuses an effective period overlapping another APPROVED, active version of the same key (section code,
 *       GSTIN, SAC, customer, LUT registration) - so every date resolves to exactly one version.</li>
 *   <li>An APPROVED record is never edited: a change is a new version (new effective dates). A record can be
 *       deactivated by a Finance Manager with a reason. Every action is in {@code tax_audit_event}.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class TaxComplianceConfigurationService {

    private final TdsSectionRepository tdsSectionRepository;
    private final CompanyGstRegistrationRepository registrationRepository;
    private final SacCodeRepository sacCodeRepository;
    private final GstRateConfigurationRepository gstRateRepository;
    private final LutRegistrationRepository lutRepository;
    private final CustomerTaxProfileRepository profileRepository;
    private final ClientRepository clientRepository;
    private final FinancialActionAuthorizer authorizer;
    private final TaxAuditService audit;
    private final TaxComplianceProperties properties;

    // ================================================================ TDS sections

    @Transactional
    public TaxComplianceDtos.TdsSectionView createTdsSection(TaxComplianceDtos.TdsSectionRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        TdsSection section = TdsSection.builder().approvalStatus(ApprovalStatus.PENDING_APPROVAL)
                .createdBy(actor.label()).createdByUserId(actor.userId()).build();
        applyTdsSection(section, request);
        section = tdsSectionRepository.save(section);
        audit.record(TaxRecordType.TDS_SECTION, section.getTdsSectionId(), "CREATED", null,
                ApprovalStatus.PENDING_APPROVAL.name(), describe(section), actor);
        return tdsSectionView(section);
    }

    @Transactional
    public TaxComplianceDtos.TdsSectionView updateTdsSection(UUID id, TaxComplianceDtos.TdsSectionRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        TdsSection section = find(tdsSectionRepository.findById(id), "TDS section");
        ApprovalStatus from = requireEditable(section);
        applyTdsSection(section, request);
        resubmit(section, actor);
        audit.record(TaxRecordType.TDS_SECTION, id, "UPDATED", from.name(), ApprovalStatus.PENDING_APPROVAL.name(),
                describe(section), actor);
        return tdsSectionView(tdsSectionRepository.save(section));
    }

    @Transactional
    public TaxComplianceDtos.TdsSectionView approveTdsSection(UUID id, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        TdsSection section = find(tdsSectionRepository.findById(id), "TDS section");
        requirePending(section);
        authorizer.requireDifferentFromMaker(section.getCreatedByUserId(), approver, "TDS section");
        requireNoOverlap(tdsSectionRepository.findBySectionCodeIgnoreCaseOrderByEffectiveFromDesc(section.getSectionCode()),
                section, TdsSection::getTdsSectionId, TdsSection::getEffectiveFrom, TdsSection::getEffectiveTo,
                "TDS section " + section.getSectionCode());
        approve(section, approver);
        audit.record(TaxRecordType.TDS_SECTION, id, "APPROVED", ApprovalStatus.PENDING_APPROVAL.name(),
                ApprovalStatus.APPROVED.name(), comment, approver);
        return tdsSectionView(tdsSectionRepository.save(section));
    }

    @Transactional
    public TaxComplianceDtos.TdsSectionView rejectTdsSection(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        TdsSection section = find(tdsSectionRepository.findById(id), "TDS section");
        reject(section, reason, approver, TaxRecordType.TDS_SECTION, id);
        return tdsSectionView(tdsSectionRepository.save(section));
    }

    @Transactional
    public TaxComplianceDtos.TdsSectionView deactivateTdsSection(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        TdsSection section = find(tdsSectionRepository.findById(id), "TDS section");
        deactivate(section, reason, approver, TaxRecordType.TDS_SECTION, id);
        return tdsSectionView(tdsSectionRepository.save(section));
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.TdsSectionView> listTdsSections() {
        return tdsSectionRepository.findAllByOrderBySectionCodeAscEffectiveFromDesc().stream()
                .map(s -> tdsSectionView(s, false)).toList();
    }

    @Transactional(readOnly = true)
    public TaxComplianceDtos.TdsSectionView getTdsSection(UUID id) {
        return tdsSectionView(find(tdsSectionRepository.findById(id), "TDS section"));
    }

    /** The APPROVED, active version of a section in force on a date. */
    @Transactional(readOnly = true)
    public java.util.Optional<TdsSection> tdsSectionOn(String sectionCode, LocalDate date) {
        if (sectionCode == null) {
            return java.util.Optional.empty();
        }
        return tdsSectionRepository.findBySectionCodeIgnoreCaseOrderByEffectiveFromDesc(sectionCode.trim()).stream()
                .filter(s -> s.usable(date)).findFirst();
    }

    private void applyTdsSection(TdsSection s, TaxComplianceDtos.TdsSectionRequest r) {
        requirePeriod(r.effectiveFrom(), r.effectiveTo());
        if (r.thresholdType() != TdsThresholdType.NONE
                && (r.thresholdAmount() == null || r.thresholdAmount().signum() <= 0)) {
            throw new GlobalExceptionHandler.ValidationException(
                    "A threshold amount greater than zero is required for threshold type " + r.thresholdType() + ".");
        }
        boolean panRequired = r.panRequired() == null || r.panRequired();
        if (panRequired && r.rateWithoutPan() != null && r.rateWithoutPan().compareTo(r.tdsRate()) < 0) {
            throw new GlobalExceptionHandler.ValidationException("The rate without PAN cannot be lower than the normal rate.");
        }
        s.setSectionCode(r.sectionCode().trim().toUpperCase());
        s.setSectionName(r.sectionName().trim());
        s.setOldSection(r.oldSection() == null || r.oldSection().isBlank() ? null : r.oldSection().trim().toUpperCase());
        s.setNatureOfPayment(blankToNull(r.natureOfPayment()));
        s.setDescription(blankToNull(r.description()));
        s.setTdsRate(r.tdsRate());
        s.setRateWithoutPan(r.rateWithoutPan());
        s.setPanRequired(panRequired);
        s.setThresholdAmount(r.thresholdType() == TdsThresholdType.NONE ? null : r.thresholdAmount());
        s.setThresholdType(r.thresholdType());
        s.setCalculationBasis(r.calculationBasis());
        s.setLowerDeductionAllowed(r.lowerDeductionAllowed() == null || r.lowerDeductionAllowed());
        s.setDeductionConditions(blankToNull(r.deductionConditions()));
        s.setEffectiveFrom(r.effectiveFrom());
        s.setEffectiveTo(r.effectiveTo());
    }

    private TaxComplianceDtos.TdsSectionView tdsSectionView(TdsSection s) {
        return tdsSectionView(s, true);
    }

    private TaxComplianceDtos.TdsSectionView tdsSectionView(TdsSection s, boolean withHistory) {
        return new TaxComplianceDtos.TdsSectionView(s.getTdsSectionId(), s.getSectionCode(), s.getSectionName(),
                s.getNatureOfPayment(), s.getDescription(), s.getTdsRate(), s.getRateWithoutPan(),
                Boolean.TRUE.equals(s.getPanRequired()), s.getThresholdAmount(), s.getThresholdType(),
                s.getCalculationBasis(), Boolean.TRUE.equals(s.getLowerDeductionAllowed()), s.getDeductionConditions(),
                s.getEffectiveFrom(), s.getEffectiveTo(), approvalView(s),
                withHistory ? audit.history(TaxRecordType.TDS_SECTION, s.getTdsSectionId()) : List.of(),
                s.getOldSection());
    }

    private static String describe(TdsSection s) {
        return s.getSectionCode() + " @ " + s.getTdsRate() + "% from " + s.getEffectiveFrom()
                + (s.getEffectiveTo() != null ? " to " + s.getEffectiveTo() : "") + ", basis " + s.getCalculationBasis()
                + ", threshold " + s.getThresholdType()
                + (s.getThresholdAmount() != null ? " " + s.getThresholdAmount() : "");
    }

    // ------------------------------------------------------------ TDS section import (Excel / CSV, read by the browser)

    private static final jakarta.validation.Validator ROW_VALIDATOR =
            jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator();

    /** Validates an import without saving anything: every row is NEW, DUPLICATE or ERROR. */
    @Transactional(readOnly = true)
    public TaxComplianceDtos.TdsSectionImportResult previewTdsSectionImport(TaxComplianceDtos.TdsSectionImportRequest request) {
        authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        return evaluateTdsSectionImport(request).result(request.fileName(), false);
    }

    /**
     * Imports a TDS section master. All-or-nothing: any ERROR row refuses the whole file. NEW rows are created exactly
     * like a single create - PENDING_APPROVAL, audited, approved later by a Finance Manager other than the maker;
     * DUPLICATE rows (identical to an existing version) are skipped. Existing records are never changed.
     */
    @Transactional
    public TaxComplianceDtos.TdsSectionImportResult importTdsSections(TaxComplianceDtos.TdsSectionImportRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        SectionImport evaluation = evaluateTdsSectionImport(request);
        if (evaluation.errors() > 0) {
            throw new GlobalExceptionHandler.ValidationException(evaluation.errors() + " row(s) of the file have errors, "
                    + "so nothing was imported. Preview the file, fix those rows and upload it again.");
        }
        String file = request.fileName() == null || request.fileName().isBlank() ? "the uploaded file" : request.fileName().trim();
        List<TaxComplianceDtos.TdsSectionImportRowResult> rows = new java.util.ArrayList<>();
        for (SectionImportRow row : evaluation.rows()) {
            if (row.outcome() != TaxComplianceDtos.TdsSectionImportOutcome.NEW) {
                rows.add(row.view(null));
                continue;
            }
            TdsSection section = TdsSection.builder().approvalStatus(ApprovalStatus.PENDING_APPROVAL)
                    .createdBy(actor.label()).createdByUserId(actor.userId()).build();
            applyTdsSection(section, row.request());
            section = tdsSectionRepository.save(section);
            audit.record(TaxRecordType.TDS_SECTION, section.getTdsSectionId(), "CREATED", null,
                    ApprovalStatus.PENDING_APPROVAL.name(), "Imported from " + file + " (row " + row.rowNumber() + "): "
                            + describe(section), actor);
            rows.add(row.view(section.getTdsSectionId()));
        }
        return new SectionImport(evaluation.rows()).result(request.fileName(), true, rows);
    }

    private record SectionImportRow(int rowNumber, TaxComplianceDtos.TdsSectionRequest request, String sectionCode,
                                    TaxComplianceDtos.TdsSectionImportOutcome outcome, List<String> messages,
                                    TdsSection candidate) {
        TaxComplianceDtos.TdsSectionImportRowResult view(UUID createdId) {
            return new TaxComplianceDtos.TdsSectionImportRowResult(rowNumber, sectionCode, outcome, messages, createdId);
        }
    }

    private record SectionImport(List<SectionImportRow> rows) {
        long count(TaxComplianceDtos.TdsSectionImportOutcome outcome) {
            return rows.stream().filter(r -> r.outcome() == outcome).count();
        }

        long errors() {
            return count(TaxComplianceDtos.TdsSectionImportOutcome.ERROR);
        }

        TaxComplianceDtos.TdsSectionImportResult result(String fileName, boolean imported) {
            return result(fileName, imported, rows.stream().map(r -> r.view(null)).toList());
        }

        TaxComplianceDtos.TdsSectionImportResult result(String fileName, boolean imported,
                                                       List<TaxComplianceDtos.TdsSectionImportRowResult> views) {
            return new TaxComplianceDtos.TdsSectionImportResult(fileName, imported, rows.size(),
                    (int) count(TaxComplianceDtos.TdsSectionImportOutcome.NEW),
                    (int) count(TaxComplianceDtos.TdsSectionImportOutcome.DUPLICATE), (int) errors(), views);
        }
    }

    private SectionImport evaluateTdsSectionImport(TaxComplianceDtos.TdsSectionImportRequest request) {
        if (request == null || request.rows() == null || request.rows().isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("The file has no section rows.");
        }
        List<SectionImportRow> rows = new java.util.ArrayList<>();
        List<SectionImportRow> accepted = new java.util.ArrayList<>(); // NEW rows, for overlaps inside the file
        int index = 0;
        for (TaxComplianceDtos.TdsSectionImportRow input : request.rows()) {
            index++;
            int rowNumber = input != null && input.rowNumber() != null ? input.rowNumber() : index;
            TaxComplianceDtos.TdsSectionRequest r = input == null ? null : input.section();
            List<String> messages = new java.util.ArrayList<>();
            String code = r == null || r.sectionCode() == null ? null : r.sectionCode().trim().toUpperCase();
            if (r == null) {
                rows.add(new SectionImportRow(rowNumber, null, null, TaxComplianceDtos.TdsSectionImportOutcome.ERROR,
                        List.of("The row is empty."), null));
                continue;
            }
            ROW_VALIDATOR.validate(r).stream()
                    .map(v -> label(v.getPropertyPath().toString()) + ": " + v.getMessage())
                    .sorted().forEach(messages::add);
            TdsSection candidate = null;
            if (messages.isEmpty()) {
                candidate = new TdsSection();
                try {
                    applyTdsSection(candidate, r);
                } catch (GlobalExceptionHandler.ValidationException e) {
                    messages.add(e.getMessage());
                    candidate = null;
                }
            }
            TaxComplianceDtos.TdsSectionImportOutcome outcome = TaxComplianceDtos.TdsSectionImportOutcome.NEW;
            if (candidate != null) {
                for (TdsSection existing : tdsSectionRepository.findBySectionCodeIgnoreCaseOrderByEffectiveFromDesc(code)) {
                    boolean live = Boolean.TRUE.equals(existing.getIsActive())
                            && (existing.getApprovalStatus() == ApprovalStatus.APPROVED
                            || existing.getApprovalStatus() == ApprovalStatus.PENDING_APPROVAL);
                    if (!live) {
                        continue;
                    }
                    if (sameSection(existing, candidate)) {
                        outcome = TaxComplianceDtos.TdsSectionImportOutcome.DUPLICATE;
                        messages.add("Already exists (" + existing.getApprovalStatus() + ", from "
                                + existing.getEffectiveFrom() + "): skipped.");
                        break;
                    }
                    if (overlaps(existing.getEffectiveFrom(), existing.getEffectiveTo(), candidate.getEffectiveFrom(),
                            candidate.getEffectiveTo())) {
                        messages.add("Overlaps the " + existing.getApprovalStatus() + " version of " + code + " ("
                                + existing.getEffectiveFrom() + " .. " + (existing.getEffectiveTo() != null
                                ? existing.getEffectiveTo() : "open") + ") with different values. End that version, "
                                + "or give this row other effective dates or another section code.");
                    }
                }
                for (SectionImportRow earlier : accepted) {
                    if (earlier.sectionCode().equals(code) && overlaps(earlier.candidate().getEffectiveFrom(),
                            earlier.candidate().getEffectiveTo(), candidate.getEffectiveFrom(), candidate.getEffectiveTo())) {
                        messages.add("Overlaps row " + earlier.rowNumber() + " of this file (same section code). Each "
                                + "date must resolve to one version: use different codes or effective dates.");
                    }
                }
            }
            boolean error = candidate == null || (outcome == TaxComplianceDtos.TdsSectionImportOutcome.NEW && !messages.isEmpty());
            if (error) {
                outcome = TaxComplianceDtos.TdsSectionImportOutcome.ERROR;
            }
            SectionImportRow row = new SectionImportRow(rowNumber, r, code, outcome, List.copyOf(messages), candidate);
            rows.add(row);
            if (outcome == TaxComplianceDtos.TdsSectionImportOutcome.NEW) {
                accepted.add(row);
            }
        }
        return new SectionImport(rows);
    }

    private static String label(String property) {
        return switch (property) {
            case "sectionCode" -> "Section code";
            case "sectionName" -> "Section name";
            case "oldSection" -> "Old section";
            case "natureOfPayment" -> "Nature of payment";
            case "tdsRate" -> "TDS rate";
            case "rateWithoutPan" -> "Rate without PAN";
            case "thresholdAmount" -> "Threshold amount";
            case "thresholdType" -> "Threshold type";
            case "calculationBasis" -> "Calculation basis";
            case "deductionConditions" -> "Deduction conditions";
            case "effectiveFrom" -> "Effective from";
            default -> property;
        };
    }

    private static boolean overlaps(LocalDate aFrom, LocalDate aTo, LocalDate bFrom, LocalDate bTo) {
        LocalDate aEnd = aTo != null ? aTo : LocalDate.MAX;
        LocalDate bEnd = bTo != null ? bTo : LocalDate.MAX;
        return !aFrom.isAfter(bEnd) && !bFrom.isAfter(aEnd);
    }

    /** Same version: every value a calculation reads, plus the period and names. Notes and descriptions are ignored. */
    private static boolean sameSection(TdsSection a, TdsSection b) {
        return a.getSectionCode().equalsIgnoreCase(b.getSectionCode())
                && Objects.equals(a.getSectionName(), b.getSectionName())
                && Objects.equals(a.getNatureOfPayment(), b.getNatureOfPayment())
                && sameAmount(a.getTdsRate(), b.getTdsRate())
                && sameAmount(a.getRateWithoutPan(), b.getRateWithoutPan())
                && Objects.equals(a.getPanRequired(), b.getPanRequired())
                && sameAmount(a.getThresholdAmount(), b.getThresholdAmount())
                && a.getThresholdType() == b.getThresholdType()
                && a.getCalculationBasis() == b.getCalculationBasis()
                && Objects.equals(a.getLowerDeductionAllowed(), b.getLowerDeductionAllowed())
                && Objects.equals(a.getEffectiveFrom(), b.getEffectiveFrom())
                && Objects.equals(a.getEffectiveTo(), b.getEffectiveTo());
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    // ================================================================ GST registrations

    @Transactional
    public TaxComplianceDtos.GstRegistrationView createRegistration(TaxComplianceDtos.GstRegistrationRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        CompanyGstRegistration r = CompanyGstRegistration.builder().approvalStatus(ApprovalStatus.PENDING_APPROVAL)
                .createdBy(actor.label()).createdByUserId(actor.userId()).build();
        applyRegistration(r, request);
        r = registrationRepository.save(r);
        audit.record(TaxRecordType.GST_REGISTRATION, r.getGstRegistrationId(), "CREATED", null,
                ApprovalStatus.PENDING_APPROVAL.name(), r.getGstin() + " (" + r.getStateName() + ")", actor);
        return registrationView(r);
    }

    @Transactional
    public TaxComplianceDtos.GstRegistrationView updateRegistration(UUID id, TaxComplianceDtos.GstRegistrationRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        CompanyGstRegistration r = find(registrationRepository.findById(id), "GST registration");
        ApprovalStatus from = requireEditable(r);
        applyRegistration(r, request);
        resubmit(r, actor);
        audit.record(TaxRecordType.GST_REGISTRATION, id, "UPDATED", from.name(), ApprovalStatus.PENDING_APPROVAL.name(),
                r.getGstin(), actor);
        return registrationView(registrationRepository.save(r));
    }

    @Transactional
    public TaxComplianceDtos.GstRegistrationView approveRegistration(UUID id, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        CompanyGstRegistration r = find(registrationRepository.findById(id), "GST registration");
        requirePending(r);
        authorizer.requireDifferentFromMaker(r.getCreatedByUserId(), approver, "GST registration");
        requireNoOverlap(registrationRepository.findByGstinIgnoreCaseOrderByEffectiveFromDesc(r.getGstin()), r,
                CompanyGstRegistration::getGstRegistrationId, CompanyGstRegistration::getEffectiveFrom,
                CompanyGstRegistration::getEffectiveTo, "GST registration " + r.getGstin());
        if (Boolean.TRUE.equals(r.getIsDefault())) {
            requireNoOverlap(registrationRepository.findByIsDefaultTrue(), r, CompanyGstRegistration::getGstRegistrationId,
                    CompanyGstRegistration::getEffectiveFrom, CompanyGstRegistration::getEffectiveTo,
                    "the default GST registration");
        }
        approve(r, approver);
        audit.record(TaxRecordType.GST_REGISTRATION, id, "APPROVED", ApprovalStatus.PENDING_APPROVAL.name(),
                ApprovalStatus.APPROVED.name(), comment, approver);
        return registrationView(registrationRepository.save(r));
    }

    @Transactional
    public TaxComplianceDtos.GstRegistrationView rejectRegistration(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        CompanyGstRegistration r = find(registrationRepository.findById(id), "GST registration");
        reject(r, reason, approver, TaxRecordType.GST_REGISTRATION, id);
        return registrationView(registrationRepository.save(r));
    }

    @Transactional
    public TaxComplianceDtos.GstRegistrationView deactivateRegistration(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        CompanyGstRegistration r = find(registrationRepository.findById(id), "GST registration");
        deactivate(r, reason, approver, TaxRecordType.GST_REGISTRATION, id);
        return registrationView(registrationRepository.save(r));
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.GstRegistrationView> listRegistrations() {
        return registrationRepository.findAllByOrderByStateCodeAscEffectiveFromDesc().stream()
                .map(this::registrationView).toList();
    }

    /** The APPROVED default registration in force on a date (the supplier of AR invoices), if configured. */
    @Transactional(readOnly = true)
    public java.util.Optional<CompanyGstRegistration> defaultRegistrationOn(LocalDate date) {
        return registrationRepository.findByIsDefaultTrue().stream().filter(r -> r.usable(date)).findFirst();
    }

    /** Every registration marked default, whatever its status or dates; used only to explain why none is usable. */
    @Transactional(readOnly = true)
    public List<CompanyGstRegistration> defaultRegistrations() {
        return registrationRepository.findByIsDefaultTrue();
    }

    private void applyRegistration(CompanyGstRegistration r, TaxComplianceDtos.GstRegistrationRequest q) {
        requirePeriod(q.effectiveFrom(), q.effectiveTo());
        String gstin = TaxIdentifiers.requireGstin(q.gstin(), "Company GSTIN");
        String state = TaxIdentifiers.requireStateCode(q.stateCode(), "State code");
        TaxIdentifiers.requireGstinConsistent(gstin, state, null);
        if (q.registrationType() == GstRegistrationType.UNREGISTERED || q.registrationType() == GstRegistrationType.OVERSEAS) {
            throw new GlobalExceptionHandler.ValidationException(
                    "A company GST registration cannot be of type " + q.registrationType() + ".");
        }
        r.setGstin(gstin);
        r.setLegalName(q.legalName().trim());
        r.setTradeName(blankToNull(q.tradeName()));
        r.setStateName(q.stateName().trim());
        r.setStateCode(state);
        r.setRegistrationType(q.registrationType());
        r.setDefaultSacCode(blankToNull(q.defaultSacCode()));
        r.setIsDefault(Boolean.TRUE.equals(q.isDefault()));
        r.setEffectiveFrom(q.effectiveFrom());
        r.setEffectiveTo(q.effectiveTo());
    }

    private TaxComplianceDtos.GstRegistrationView registrationView(CompanyGstRegistration r) {
        return new TaxComplianceDtos.GstRegistrationView(r.getGstRegistrationId(), r.getGstin(), r.getLegalName(),
                r.getTradeName(), r.getStateName(), r.getStateCode(), r.getRegistrationType(), r.getDefaultSacCode(),
                Boolean.TRUE.equals(r.getIsDefault()), r.getEffectiveFrom(), r.getEffectiveTo(), approvalView(r),
                audit.history(TaxRecordType.GST_REGISTRATION, r.getGstRegistrationId()));
    }

    // ================================================================ SAC codes

    @Transactional
    public TaxComplianceDtos.SacCodeView createSacCode(TaxComplianceDtos.SacCodeRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        String code = requireSac(request.sacCode());
        if (sacCodeRepository.findBySacCode(code).isPresent()) {
            throw new GlobalExceptionHandler.DuplicateResourceException("SAC " + code + " already exists.");
        }
        SacCode sac = sacCodeRepository.save(SacCode.builder().sacCode(code).description(request.description().trim())
                .approvalStatus(ApprovalStatus.PENDING_APPROVAL).createdBy(actor.label())
                .createdByUserId(actor.userId()).build());
        audit.record(TaxRecordType.SAC_CODE, sac.getSacCodeId(), "CREATED", null, ApprovalStatus.PENDING_APPROVAL.name(),
                code + " " + sac.getDescription(), actor);
        return sacView(sac);
    }

    @Transactional
    public TaxComplianceDtos.SacCodeView approveSacCode(UUID id, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        SacCode sac = find(sacCodeRepository.findById(id), "SAC code");
        requirePending(sac);
        authorizer.requireDifferentFromMaker(sac.getCreatedByUserId(), approver, "SAC code");
        approve(sac, approver);
        audit.record(TaxRecordType.SAC_CODE, id, "APPROVED", ApprovalStatus.PENDING_APPROVAL.name(),
                ApprovalStatus.APPROVED.name(), comment, approver);
        return sacView(sacCodeRepository.save(sac));
    }

    @Transactional
    public TaxComplianceDtos.SacCodeView rejectSacCode(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        SacCode sac = find(sacCodeRepository.findById(id), "SAC code");
        reject(sac, reason, approver, TaxRecordType.SAC_CODE, id);
        return sacView(sacCodeRepository.save(sac));
    }

    /** A project-level SAC chosen at billing setup must be an approved, active SAC of the master. */
    @Transactional(readOnly = true)
    public void requireApprovedSac(String sacCode) {
        String code = requireSac(sacCode);
        SacCode sac = sacCodeRepository.findBySacCode(code).orElse(null);
        if (sac == null || !sac.approvedAndActive()) {
            throw new GlobalExceptionHandler.ValidationException("SAC " + code
                    + " is not an approved, active SAC in the tax master.");
        }
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.SacCodeView> listSacCodes() {
        return sacCodeRepository.findAllByOrderBySacCodeAsc().stream().map(this::sacView).toList();
    }

    private TaxComplianceDtos.SacCodeView sacView(SacCode s) {
        return new TaxComplianceDtos.SacCodeView(s.getSacCodeId(), s.getSacCode(), s.getDescription(), approvalView(s));
    }

    // ================================================================ GST rates

    @Transactional
    public TaxComplianceDtos.GstRateView createGstRate(TaxComplianceDtos.GstRateRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        GstRateConfiguration rate = GstRateConfiguration.builder().approvalStatus(ApprovalStatus.PENDING_APPROVAL)
                .createdBy(actor.label()).createdByUserId(actor.userId()).build();
        applyGstRate(rate, request);
        rate = gstRateRepository.save(rate);
        audit.record(TaxRecordType.GST_RATE, rate.getGstRateId(), "CREATED", null,
                ApprovalStatus.PENDING_APPROVAL.name(), describe(rate), actor);
        return gstRateView(rate);
    }

    @Transactional
    public TaxComplianceDtos.GstRateView updateGstRate(UUID id, TaxComplianceDtos.GstRateRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        GstRateConfiguration rate = find(gstRateRepository.findById(id), "GST rate");
        ApprovalStatus from = requireEditable(rate);
        applyGstRate(rate, request);
        resubmit(rate, actor);
        audit.record(TaxRecordType.GST_RATE, id, "UPDATED", from.name(), ApprovalStatus.PENDING_APPROVAL.name(),
                describe(rate), actor);
        return gstRateView(gstRateRepository.save(rate));
    }

    @Transactional
    public TaxComplianceDtos.GstRateView approveGstRate(UUID id, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        GstRateConfiguration rate = find(gstRateRepository.findById(id), "GST rate");
        requirePending(rate);
        authorizer.requireDifferentFromMaker(rate.getCreatedByUserId(), approver, "GST rate");
        SacCode sac = sacCodeRepository.findBySacCode(rate.getSacCode()).orElse(null);
        if (sac == null || !sac.approvedAndActive()) {
            throw new GlobalExceptionHandler.ValidationException("SAC " + rate.getSacCode()
                    + " must be approved and active before a rate can be approved for it.");
        }
        requireNoOverlap(gstRateRepository.findBySacCodeOrderByEffectiveFromDesc(rate.getSacCode()), rate,
                GstRateConfiguration::getGstRateId, GstRateConfiguration::getEffectiveFrom,
                GstRateConfiguration::getEffectiveTo, "GST rate of SAC " + rate.getSacCode());
        approve(rate, approver);
        audit.record(TaxRecordType.GST_RATE, id, "APPROVED", ApprovalStatus.PENDING_APPROVAL.name(),
                ApprovalStatus.APPROVED.name(), comment, approver);
        return gstRateView(gstRateRepository.save(rate));
    }

    @Transactional
    public TaxComplianceDtos.GstRateView rejectGstRate(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        GstRateConfiguration rate = find(gstRateRepository.findById(id), "GST rate");
        reject(rate, reason, approver, TaxRecordType.GST_RATE, id);
        return gstRateView(gstRateRepository.save(rate));
    }

    @Transactional
    public TaxComplianceDtos.GstRateView deactivateGstRate(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        GstRateConfiguration rate = find(gstRateRepository.findById(id), "GST rate");
        deactivate(rate, reason, approver, TaxRecordType.GST_RATE, id);
        return gstRateView(gstRateRepository.save(rate));
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.GstRateView> listGstRates() {
        return gstRateRepository.findAllByOrderBySacCodeAscEffectiveFromDesc().stream().map(this::gstRateView).toList();
    }

    /** The APPROVED, active rate of a SAC in force on a date. */
    @Transactional(readOnly = true)
    public java.util.Optional<GstRateConfiguration> gstRateOn(String sacCode, LocalDate date) {
        return gstRateRepository.findBySacCodeOrderByEffectiveFromDesc(sacCode).stream()
                .filter(r -> r.usable(date)).findFirst();
    }

    private void applyGstRate(GstRateConfiguration rate, TaxComplianceDtos.GstRateRequest r) {
        requirePeriod(r.effectiveFrom(), r.effectiveTo());
        if (r.cgstRate().add(r.sgstRate()).compareTo(r.igstRate()) != 0) {
            throw new GlobalExceptionHandler.ValidationException("CGST " + r.cgstRate() + "% + SGST " + r.sgstRate()
                    + "% must equal IGST " + r.igstRate() + "%.");
        }
        if (r.gstRate().compareTo(r.igstRate()) != 0) {
            throw new GlobalExceptionHandler.ValidationException("The GST rate must equal the IGST rate.");
        }
        rate.setSacCode(requireSac(r.sacCode()));
        rate.setGstRate(r.gstRate());
        rate.setCgstRate(r.cgstRate());
        rate.setSgstRate(r.sgstRate());
        rate.setIgstRate(r.igstRate());
        rate.setCessRate(r.cessRate() != null ? r.cessRate() : BigDecimal.ZERO);
        rate.setEffectiveFrom(r.effectiveFrom());
        rate.setEffectiveTo(r.effectiveTo());
    }

    private static String describe(GstRateConfiguration r) {
        return "SAC " + r.getSacCode() + ": GST " + r.getGstRate() + "% (CGST " + r.getCgstRate() + " + SGST "
                + r.getSgstRate() + " / IGST " + r.getIgstRate() + ", cess " + r.getCessRate() + ") from "
                + r.getEffectiveFrom();
    }

    private TaxComplianceDtos.GstRateView gstRateView(GstRateConfiguration r) {
        return new TaxComplianceDtos.GstRateView(r.getGstRateId(), r.getSacCode(), r.getGstRate(), r.getCgstRate(),
                r.getSgstRate(), r.getIgstRate(), r.getCessRate(), r.getEffectiveFrom(), r.getEffectiveTo(),
                approvalView(r), audit.history(TaxRecordType.GST_RATE, r.getGstRateId()));
    }

    // ================================================================ LUT

    @Transactional
    public TaxComplianceDtos.LutView createLut(TaxComplianceDtos.LutRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        if (lutRepository.existsByLutReferenceNumberIgnoreCase(request.lutReferenceNumber().trim())) {
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "LUT " + request.lutReferenceNumber() + " is already recorded.");
        }
        LutRegistration lut = LutRegistration.builder().approvalStatus(ApprovalStatus.PENDING_APPROVAL)
                .verificationStatus(LutVerificationStatus.UNVERIFIED)
                .createdBy(actor.label()).createdByUserId(actor.userId()).build();
        applyLut(lut, request);
        lut = lutRepository.save(lut);
        audit.record(TaxRecordType.LUT, lut.getLutId(), "CREATED", null, ApprovalStatus.PENDING_APPROVAL.name(),
                lut.getLutReferenceNumber() + " FY " + lut.getFinancialYear() + " valid " + lut.getValidFrom() + " to "
                        + lut.getValidTo(), actor);
        return lutView(lut);
    }

    @Transactional
    public TaxComplianceDtos.LutView updateLut(UUID id, TaxComplianceDtos.LutRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        LutRegistration lut = find(lutRepository.findById(id), "LUT");
        ApprovalStatus from = requireEditable(lut);
        if (!lut.getLutReferenceNumber().equalsIgnoreCase(request.lutReferenceNumber().trim())
                && lutRepository.existsByLutReferenceNumberIgnoreCase(request.lutReferenceNumber().trim())) {
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "LUT " + request.lutReferenceNumber() + " is already recorded.");
        }
        applyLut(lut, request);
        lut.setVerificationStatus(LutVerificationStatus.UNVERIFIED);
        resubmit(lut, actor);
        audit.record(TaxRecordType.LUT, id, "UPDATED", from.name(), ApprovalStatus.PENDING_APPROVAL.name(),
                lut.getLutReferenceNumber(), actor);
        return lutView(lutRepository.save(lut));
    }

    @Transactional
    public TaxComplianceDtos.LutView uploadLutDocument(UUID id, MultipartFile file) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        LutRegistration lut = find(lutRepository.findById(id), "LUT");
        TaxDocument doc = audit.store(TaxRecordType.LUT, id, file, actor);
        lut.setDocumentId(doc.getTaxDocumentId());
        return lutView(lutRepository.save(lut));
    }

    /** Finance Manager's verification of the LUT acknowledgement (document / GST portal) - maker-checker. */
    @Transactional
    public TaxComplianceDtos.LutView verifyLut(UUID id, TaxComplianceDtos.LutVerificationRequest request) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        LutRegistration lut = find(lutRepository.findById(id), "LUT");
        authorizer.requireDifferentFromMaker(lut.getCreatedByUserId(), approver, "LUT");
        if (request.verificationStatus() == LutVerificationStatus.UNVERIFIED) {
            throw new GlobalExceptionHandler.ValidationException("Verification must be VERIFIED or REJECTED.");
        }
        if (request.verificationStatus() == LutVerificationStatus.VERIFIED && lut.getDocumentId() == null
                && lut.getDocumentReference() == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Upload the LUT acknowledgement or record its document reference before verifying it.");
        }
        LutVerificationStatus from = lut.getVerificationStatus();
        lut.setVerificationStatus(request.verificationStatus());
        lut.setVerifiedBy(approver.label());
        lut.setVerifiedAt(LocalDateTime.now());
        audit.record(TaxRecordType.LUT, id, "VERIFICATION", from.name(), request.verificationStatus().name(),
                request.remarks(), approver);
        return lutView(lutRepository.save(lut));
    }

    @Transactional
    public TaxComplianceDtos.LutView approveLut(UUID id, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        LutRegistration lut = find(lutRepository.findById(id), "LUT");
        requirePending(lut);
        authorizer.requireDifferentFromMaker(lut.getCreatedByUserId(), approver, "LUT");
        requireNoOverlap(lutRepository.findByGstRegistrationIdOrderByValidFromDesc(lut.getGstRegistrationId()), lut,
                LutRegistration::getLutId, LutRegistration::getValidFrom, LutRegistration::getValidTo,
                "LUT of this GST registration");
        approve(lut, approver);
        audit.record(TaxRecordType.LUT, id, "APPROVED", ApprovalStatus.PENDING_APPROVAL.name(),
                ApprovalStatus.APPROVED.name(), comment, approver);
        return lutView(lutRepository.save(lut));
    }

    @Transactional
    public TaxComplianceDtos.LutView rejectLut(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        LutRegistration lut = find(lutRepository.findById(id), "LUT");
        reject(lut, reason, approver, TaxRecordType.LUT, id);
        return lutView(lutRepository.save(lut));
    }

    @Transactional
    public TaxComplianceDtos.LutView deactivateLut(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        LutRegistration lut = find(lutRepository.findById(id), "LUT");
        deactivate(lut, reason, approver, TaxRecordType.LUT, id);
        return lutView(lutRepository.save(lut));
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.LutView> listLuts() {
        return lutRepository.findAllByOrderByValidFromDesc().stream().map(this::lutView).toList();
    }

    @Transactional(readOnly = true)
    public TaxComplianceDtos.LutView getLut(UUID id) {
        return lutView(find(lutRepository.findById(id), "LUT"));
    }

    /** The LUT of a registration valid on a date (approved, active, verified, date within validity), if any. */
    @Transactional(readOnly = true)
    public java.util.Optional<LutRegistration> validLutOn(UUID gstRegistrationId, LocalDate date) {
        return lutRepository.findByGstRegistrationIdOrderByValidFromDesc(gstRegistrationId).stream()
                .filter(l -> l.validOn(date)).findFirst();
    }

    private void applyLut(LutRegistration lut, TaxComplianceDtos.LutRequest r) {
        String fy = TaxIdentifiers.requireFinancialYear(r.financialYear());
        if (r.validTo().isBefore(r.validFrom())) {
            throw new GlobalExceptionHandler.ValidationException("valid-to cannot be before valid-from.");
        }
        LocalDate fyStart = TaxIdentifiers.financialYearStart(fy);
        LocalDate fyEnd = fyStart.plusYears(1).minusDays(1);
        if (r.validFrom().isBefore(fyStart) || r.validTo().isAfter(fyEnd)) {
            throw new GlobalExceptionHandler.ValidationException("An LUT is furnished for one financial year: its "
                    + "validity must lie within " + fyStart + " .. " + fyEnd + ".");
        }
        CompanyGstRegistration registration = find(registrationRepository.findById(r.gstRegistrationId()),
                "GST registration");
        lut.setLutReferenceNumber(r.lutReferenceNumber().trim().toUpperCase());
        lut.setGstRegistrationId(registration.getGstRegistrationId());
        lut.setFinancialYear(fy);
        lut.setValidFrom(r.validFrom());
        lut.setValidTo(r.validTo());
        lut.setDocumentReference(blankToNull(r.documentReference()));
        lut.setRemarks(blankToNull(r.remarks()));
    }

    TaxComplianceDtos.LutView lutView(LutRegistration l) {
        LocalDate today = LocalDate.now();
        String state;
        Long days = null;
        if (!l.approvedAndActive() || l.getVerificationStatus() != LutVerificationStatus.VERIFIED) {
            state = "NOT_USABLE";
        } else if (today.isBefore(l.getValidFrom())) {
            state = "NOT_YET_VALID";
        } else if (today.isAfter(l.getValidTo())) {
            state = "EXPIRED";
        } else {
            days = ChronoUnit.DAYS.between(today, l.getValidTo());
            state = days <= properties.getLutExpiryWarningDays() ? "EXPIRING_SOON" : "VALID";
        }
        String gstin = registrationRepository.findById(l.getGstRegistrationId())
                .map(CompanyGstRegistration::getGstin).orElse(null);
        return new TaxComplianceDtos.LutView(l.getLutId(), l.getLutReferenceNumber(), l.getGstRegistrationId(), gstin,
                l.getFinancialYear(), l.getValidFrom(), l.getValidTo(), l.getDocumentReference(), l.getDocumentId(),
                l.getVerificationStatus(), l.getVerifiedBy(), l.getVerifiedAt(), l.getRemarks(), state, days,
                approvalView(l), audit.documents(TaxRecordType.LUT, l.getLutId()),
                audit.history(TaxRecordType.LUT, l.getLutId()));
    }

    // ================================================================ customer tax profiles (Level 2)

    @Transactional
    public TaxComplianceDtos.CustomerTaxProfileView createProfile(TaxComplianceDtos.CustomerTaxProfileRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        CustomerTaxProfile p = CustomerTaxProfile.builder().approvalStatus(ApprovalStatus.PENDING_APPROVAL)
                .createdBy(actor.label()).createdByUserId(actor.userId()).build();
        applyProfile(p, request);
        p = profileRepository.save(p);
        audit.record(TaxRecordType.CUSTOMER_TAX_PROFILE, p.getCustomerTaxProfileId(), "CREATED", null,
                ApprovalStatus.PENDING_APPROVAL.name(), describe(p), actor);
        return profileView(p);
    }

    @Transactional
    public TaxComplianceDtos.CustomerTaxProfileView updateProfile(UUID id, TaxComplianceDtos.CustomerTaxProfileRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        CustomerTaxProfile p = find(profileRepository.findById(id), "Customer tax profile");
        ApprovalStatus from = requireEditable(p);
        if (!p.getClientId().equals(request.clientId())) {
            throw new GlobalExceptionHandler.ValidationException("The customer of a tax profile cannot be changed.");
        }
        applyProfile(p, request);
        resubmit(p, actor);
        audit.record(TaxRecordType.CUSTOMER_TAX_PROFILE, id, "UPDATED", from.name(),
                ApprovalStatus.PENDING_APPROVAL.name(), describe(p), actor);
        return profileView(profileRepository.save(p));
    }

    @Transactional
    public TaxComplianceDtos.CustomerTaxProfileView uploadProfileDocument(UUID id, MultipartFile file) {
        Actor actor = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_MAINTENANCE);
        CustomerTaxProfile p = find(profileRepository.findById(id), "Customer tax profile");
        TaxDocument doc = audit.store(TaxRecordType.CUSTOMER_TAX_PROFILE, id, file, actor);
        p.setSupportingDocumentId(doc.getTaxDocumentId());
        return profileView(profileRepository.save(p));
    }

    @Transactional
    public TaxComplianceDtos.CustomerTaxProfileView approveProfile(UUID id, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        CustomerTaxProfile p = find(profileRepository.findById(id), "Customer tax profile");
        requirePending(p);
        authorizer.requireDifferentFromMaker(p.getCreatedByUserId(), approver, "customer tax profile");
        requireNoOverlap(profileRepository.findByClientIdOrderByEffectiveFromDesc(p.getClientId()), p,
                CustomerTaxProfile::getCustomerTaxProfileId, CustomerTaxProfile::getEffectiveFrom,
                CustomerTaxProfile::getEffectiveTo, "tax profile of this customer");
        if (Boolean.TRUE.equals(p.getTdsApplicable()) && tdsSectionOn(p.getTdsSectionCode(), p.getEffectiveFrom()).isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("TDS section " + p.getTdsSectionCode()
                    + " has no approved, active version in force on " + p.getEffectiveFrom() + ".");
        }
        approve(p, approver);
        audit.record(TaxRecordType.CUSTOMER_TAX_PROFILE, id, "APPROVED", ApprovalStatus.PENDING_APPROVAL.name(),
                ApprovalStatus.APPROVED.name(), comment, approver);
        return profileView(profileRepository.save(p));
    }

    @Transactional
    public TaxComplianceDtos.CustomerTaxProfileView rejectProfile(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        CustomerTaxProfile p = find(profileRepository.findById(id), "Customer tax profile");
        reject(p, reason, approver, TaxRecordType.CUSTOMER_TAX_PROFILE, id);
        return profileView(profileRepository.save(p));
    }

    @Transactional
    public TaxComplianceDtos.CustomerTaxProfileView deactivateProfile(UUID id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.TAX_CONFIGURATION_APPROVAL);
        CustomerTaxProfile p = find(profileRepository.findById(id), "Customer tax profile");
        deactivate(p, reason, approver, TaxRecordType.CUSTOMER_TAX_PROFILE, id);
        return profileView(profileRepository.save(p));
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.CustomerTaxProfileView> listProfiles(UUID clientId) {
        List<CustomerTaxProfile> rows = clientId != null ? profileRepository.findByClientIdOrderByEffectiveFromDesc(clientId)
                : profileRepository.findAllByOrderByClientNameAscEffectiveFromDesc();
        return rows.stream().map(this::profileView).toList();
    }

    @Transactional(readOnly = true)
    public TaxComplianceDtos.CustomerTaxProfileView getProfile(UUID id) {
        return profileView(find(profileRepository.findById(id), "Customer tax profile"));
    }

    /** The customer's APPROVED, active tax profile in force on a date, if any. */
    @Transactional(readOnly = true)
    public java.util.Optional<CustomerTaxProfile> profileOn(UUID clientId, LocalDate date) {
        if (clientId == null) {
            return java.util.Optional.empty();
        }
        return profileRepository.findByClientIdOrderByEffectiveFromDesc(clientId).stream()
                .filter(p -> p.usable(date)).findFirst();
    }

    /** Every tax profile of a client, newest first, whatever its status; used only to explain why none is usable. */
    @Transactional(readOnly = true)
    public List<CustomerTaxProfile> profilesOf(UUID clientId) {
        return clientId == null ? List.of() : profileRepository.findByClientIdOrderByEffectiveFromDesc(clientId);
    }

    private void applyProfile(CustomerTaxProfile p, TaxComplianceDtos.CustomerTaxProfileRequest r) {
        requirePeriod(r.effectiveFrom(), r.effectiveTo());
        Client client = clientRepository.findById(r.clientId())
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("Client not found."));
        GstRegistrationType type = r.registrationType();
        String gstin = TaxIdentifiers.normalize(r.gstin());
        String pan = TaxIdentifiers.normalize(r.pan());
        String tan = TaxIdentifiers.normalize(r.tan());
        String state = TaxIdentifiers.normalize(r.stateCode());
        boolean overseas = type == GstRegistrationType.OVERSEAS;
        boolean needsGstin = !overseas && type != GstRegistrationType.UNREGISTERED;
        if (needsGstin) {
            gstin = TaxIdentifiers.requireGstin(gstin, "Customer GSTIN");
        } else if (gstin != null) {
            throw new GlobalExceptionHandler.ValidationException("A " + type + " customer has no GSTIN; leave it empty.");
        }
        if (pan != null) {
            pan = TaxIdentifiers.requirePan(pan, "Customer PAN");
        }
        if (overseas) {
            if (state != null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "An overseas customer has no Indian state; the supply is an export of services.");
            }
            if (TaxIdentifiers.normalize(r.countryCode()) == null) {
                throw new GlobalExceptionHandler.ValidationException("The country of an overseas customer is required.");
            }
        } else {
            state = TaxIdentifiers.requireStateCode(state, "Customer state code (place of supply)");
            if (r.stateName() == null || r.stateName().isBlank()) {
                throw new GlobalExceptionHandler.ValidationException("The customer state name is required.");
            }
        }
        if (gstin != null) {
            TaxIdentifiers.requireGstinConsistent(gstin, state, pan);
        }
        boolean tds = Boolean.TRUE.equals(r.tdsApplicable());
        if (tds) {
            if (r.tdsSectionCode() == null || r.tdsSectionCode().isBlank()) {
                throw new GlobalExceptionHandler.ValidationException("A TDS section is required when TDS applies.");
            }
            if (tdsSectionRepository.findBySectionCodeIgnoreCaseOrderByEffectiveFromDesc(r.tdsSectionCode().trim()).isEmpty()) {
                throw new GlobalExceptionHandler.ValidationException("TDS section " + r.tdsSectionCode() + " is not configured.");
            }
            tan = TaxIdentifiers.requireTan(tan, "Customer TAN (the deductor)");
        } else if (tan != null) {
            tan = TaxIdentifiers.requireTan(tan, "Customer TAN");
        }
        if (r.tdsRateOverride() != null && (r.tdsRateOverrideReason() == null || r.tdsRateOverrideReason().isBlank())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "A TDS rate override needs the reason / authority for it (it is approved by a Finance Manager).");
        }
        boolean anyCertificate = r.lowerDeductionCertificateNumber() != null || r.lowerDeductionRate() != null
                || r.certificateValidFrom() != null || r.certificateValidTo() != null;
        if (anyCertificate) {
            if (r.lowerDeductionCertificateNumber() == null || r.lowerDeductionRate() == null
                    || r.certificateValidFrom() == null || r.certificateValidTo() == null) {
                throw new GlobalExceptionHandler.ValidationException("A lower/nil deduction certificate needs its number, "
                        + "rate and validity (from and to).");
            }
            if (r.certificateValidTo().isBefore(r.certificateValidFrom())) {
                throw new GlobalExceptionHandler.ValidationException("Certificate valid-to cannot be before valid-from.");
            }
            if (!tds) {
                throw new GlobalExceptionHandler.ValidationException(
                        "A lower deduction certificate only applies to a customer who deducts TDS.");
            }
        }
        p.setClientId(client.getClientId());
        p.setClientName(client.getClientName());
        p.setRegistrationType(type);
        p.setGstin(gstin);
        p.setPan(pan);
        p.setTan(tan);
        p.setStateName(blankToNull(r.stateName()));
        p.setStateCode(state);
        p.setCountryCode(TaxIdentifiers.normalize(r.countryCode()));
        p.setGstApplicable(r.gstApplicable() == null || r.gstApplicable());
        p.setDefaultSacCode(blankToNull(r.defaultSacCode()));
        p.setTdsApplicable(tds);
        p.setTdsSectionCode(tds ? r.tdsSectionCode().trim().toUpperCase() : null);
        p.setTdsRateOverride(tds ? r.tdsRateOverride() : null);
        p.setTdsRateOverrideReason(tds ? blankToNull(r.tdsRateOverrideReason()) : null);
        p.setLowerDeductionCertificateNumber(blankToNull(r.lowerDeductionCertificateNumber()));
        p.setLowerDeductionRate(r.lowerDeductionRate());
        p.setCertificateValidFrom(r.certificateValidFrom());
        p.setCertificateValidTo(r.certificateValidTo());
        p.setCertificateAmountLimit(r.certificateAmountLimit());
        p.setSupportingDocumentReference(blankToNull(r.supportingDocumentReference()));
        p.setEffectiveFrom(r.effectiveFrom());
        p.setEffectiveTo(r.effectiveTo());
    }

    private static String describe(CustomerTaxProfile p) {
        return p.getClientName() + ": " + p.getRegistrationType() + (p.getGstin() != null ? " " + p.getGstin() : "")
                + (p.getStateCode() != null ? ", state " + p.getStateCode() : "")
                + (Boolean.TRUE.equals(p.getTdsApplicable()) ? ", TDS " + p.getTdsSectionCode()
                + (p.getTdsRateOverride() != null ? " override " + p.getTdsRateOverride() + "%" : "") : ", no TDS")
                + ", from " + p.getEffectiveFrom();
    }

    private TaxComplianceDtos.CustomerTaxProfileView profileView(CustomerTaxProfile p) {
        return new TaxComplianceDtos.CustomerTaxProfileView(p.getCustomerTaxProfileId(), p.getClientId(),
                p.getClientName(), p.getRegistrationType(), p.getGstin(), p.getPan(), p.getTan(), p.getStateName(),
                p.getStateCode(), p.getCountryCode(), Boolean.TRUE.equals(p.getGstApplicable()), p.getDefaultSacCode(),
                Boolean.TRUE.equals(p.getTdsApplicable()), p.getTdsSectionCode(), p.getTdsRateOverride(),
                p.getTdsRateOverrideReason(), p.getLowerDeductionCertificateNumber(), p.getLowerDeductionRate(),
                p.getCertificateValidFrom(), p.getCertificateValidTo(), p.getCertificateAmountLimit(),
                p.getSupportingDocumentReference(), p.getSupportingDocumentId(), p.getEffectiveFrom(),
                p.getEffectiveTo(), approvalView(p),
                audit.documents(TaxRecordType.CUSTOMER_TAX_PROFILE, p.getCustomerTaxProfileId()),
                audit.history(TaxRecordType.CUSTOMER_TAX_PROFILE, p.getCustomerTaxProfileId()));
    }

    // ================================================================ maker-checker helpers

    private static ApprovalStatus requireEditable(ApprovableTaxRecord r) {
        if (r.getApprovalStatus() == ApprovalStatus.APPROVED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "An approved record is never changed; create a new version with new effective dates.");
        }
        return r.getApprovalStatus();
    }

    private static void resubmit(ApprovableTaxRecord r, Actor actor) {
        r.setApprovalStatus(ApprovalStatus.PENDING_APPROVAL);
        r.setRejectionReason(null);
        // The latest editor is the maker the checker must differ from.
        r.setCreatedBy(actor.label());
        r.setCreatedByUserId(actor.userId());
    }

    private static void requirePending(ApprovableTaxRecord r) {
        if (r.getApprovalStatus() != ApprovalStatus.PENDING_APPROVAL) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only a record pending approval can be approved (current: " + r.getApprovalStatus() + ").");
        }
    }

    private static void approve(ApprovableTaxRecord r, Actor approver) {
        r.setApprovalStatus(ApprovalStatus.APPROVED);
        r.setApprovedBy(approver.label());
        r.setApprovedByUserId(approver.userId());
        r.setApprovedAt(LocalDateTime.now());
        r.setRejectionReason(null);
    }

    private void reject(ApprovableTaxRecord r, String reason, Actor approver, TaxRecordType type, UUID id) {
        requirePending(r);
        authorizer.requireDifferentFromMaker(r.getCreatedByUserId(), approver, "record");
        String why = requireText(reason, "A rejection reason is required.");
        r.setApprovalStatus(ApprovalStatus.REJECTED);
        r.setRejectionReason(why);
        audit.record(type, id, "REJECTED", ApprovalStatus.PENDING_APPROVAL.name(), ApprovalStatus.REJECTED.name(),
                why, approver);
    }

    private void deactivate(ApprovableTaxRecord r, String reason, Actor approver, TaxRecordType type, UUID id) {
        String why = requireText(reason, "A reason is required to deactivate.");
        if (!Boolean.TRUE.equals(r.getIsActive())) {
            throw new GlobalExceptionHandler.ValidationException("This record is already inactive.");
        }
        r.setIsActive(Boolean.FALSE);
        audit.record(type, id, "DEACTIVATED", "ACTIVE", "INACTIVE", why, approver);
    }

    /** Refuses when another APPROVED, active version of the same key overlaps this record's period. */
    private static <T extends ApprovableTaxRecord> void requireNoOverlap(List<T> versions, T record,
                                                                         Function<T, UUID> id,
                                                                         Function<T, LocalDate> from,
                                                                         Function<T, LocalDate> to, String what) {
        for (T other : versions) {
            if (Objects.equals(id.apply(other), id.apply(record)) || !other.approvedAndActive()) {
                continue;
            }
            LocalDate aFrom = from.apply(record);
            LocalDate aTo = to.apply(record) != null ? to.apply(record) : LocalDate.MAX;
            LocalDate bFrom = from.apply(other);
            LocalDate bTo = to.apply(other) != null ? to.apply(other) : LocalDate.MAX;
            if (!aFrom.isAfter(bTo) && !bFrom.isAfter(aTo)) {
                throw new GlobalExceptionHandler.ValidationException("The effective period overlaps an approved "
                        + what + " (" + bFrom + " .. " + (to.apply(other) != null ? bTo : "open") + "). End that "
                        + "version first so each date resolves to exactly one version.");
            }
        }
    }

    static TaxComplianceDtos.ApprovalView approvalView(ApprovableTaxRecord r) {
        return new TaxComplianceDtos.ApprovalView(Boolean.TRUE.equals(r.getIsActive()), r.getApprovalStatus(),
                r.getCreatedBy(), r.getApprovedBy(), r.getApprovedAt(), r.getRejectionReason(), r.getCreatedAt(),
                r.getUpdatedAt());
    }

    private static void requirePeriod(LocalDate from, LocalDate to) {
        if (from == null) {
            throw new GlobalExceptionHandler.ValidationException("The effective-from date is required.");
        }
        if (to != null && to.isBefore(from)) {
            throw new GlobalExceptionHandler.ValidationException("Effective-to cannot be before effective-from.");
        }
    }

    private static String requireSac(String value) {
        String v = value == null ? null : value.trim();
        if (v == null || !v.matches("^[0-9]{4,8}$")) {
            throw new GlobalExceptionHandler.ValidationException("A SAC is 4 to 8 digits (e.g. 998314).");
        }
        return v;
    }

    private static <T> T find(java.util.Optional<T> value, String what) {
        return value.orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(what + " not found."));
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new GlobalExceptionHandler.ValidationException(message);
        }
        String v = value.trim();
        return v.length() > 1000 ? v.substring(0, 1000) : v;
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
