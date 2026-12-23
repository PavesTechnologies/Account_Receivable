package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUp;
import com.AccountReceivableManagement.entity.collections.CustomerFollowUpEvent;
import com.AccountReceivableManagement.entity.collections.PaymentReminderPolicy;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction;
import com.AccountReceivableManagement.entity_enums.collections.CommunicationChannel;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpCategory;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpEventType;
import com.AccountReceivableManagement.entity_enums.collections.FollowUpStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsVerificationStage;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpEventRepository;
import com.AccountReceivableManagement.repo.collections.CustomerFollowUpRepository;
import com.AccountReceivableManagement.repo.collections.PaymentReminderPolicyRepository;
import com.AccountReceivableManagement.repo.tax_compliance.CustomerTdsDeductionRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TaxIdentifiers;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TdsForms;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TdsSettlementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * TDS follow-ups. They reuse the existing customer follow-up (task, assignment, completion, history) with a TDS
 * category, one per deduction and open item - they ask for tax evidence or a Finance decision, never for money, and
 * are never payment reminders:
 * <pre>
 * PENDING_ACCEPTANCE with supporting evidence                              -> TDS_ACCEPTANCE_REVIEW (internal Finance task)
 * ACTIVE + DEDUCTED_BY_CUSTOMER / CERTIFICATE_PENDING / CERTIFICATE_RECEIVED / REFLECTED_IN_26AS
 *                                                                         -> TDS_TAX_CREDIT  (verified Form 168 / 26AS / AIS credit awaited)
 * (TDS_CERTIFICATE is no longer raised: a certificate is customer evidence, not a verification step; an open one is
 *  completed as superseded on the deduction's next sync)
 * ACTIVE + MISMATCHED / NOT_REFLECTED                                     -> TDS_DISCREPANCY
 * ACTIVE + RECONCILED, PENDING_ACCEPTANCE without evidence, REJECTED, REVERSED -> none (open ones are completed)
 * </pre>
 * {@link #sync} is idempotent: at most one OPEN follow-up per deduction and category (also enforced by the unique
 * {@code open_key}), so repeated status changes or sweeps never duplicate an item. An open follow-up of another
 * category is completed automatically with the reason - so accepting or rejecting a claim closes its review task.
 * Completing a TDS follow-up by hand while the item is still open does not end it: the next sync raises a new one.
 * <p>
 * Scheduling. Review task: due {@code ar.tax-compliance.tds-acceptance-review-sla-business-days} business days
 * (Monday-Friday) after the claim became reviewable, escalated by {@link #escalateOverdueReviews()} to the Finance
 * Manager once overdue. Certificate: 15 days after the quarterly TDS statement (Q1 Aug 15, Q2 Nov 15, Q3 Feb 15, Q4 Jun
 * 15); tax credit: from the statement due date (Jul 31, Oct 31, Jan 31, May 31); discrepancy: at once. The dates are the
 * same for the renumbered forms of tax year 2026-27 onward ({@link TdsForms}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TdsFollowUpService {

    static final Set<FollowUpStatus> OPEN = EnumSet.of(FollowUpStatus.PENDING, FollowUpStatus.IN_PROGRESS);

    private final CustomerFollowUpRepository repository;
    private final CustomerFollowUpEventRepository eventRepository;
    private final CustomerTdsDeductionRepository deductionRepository;
    private final FinancialActionAuthorizer authorizer;
    private final TaxComplianceProperties properties;
    private final PaymentReminderPolicyRepository reminderPolicyRepository;

    /** The follow-up a deduction needs in its current state, or null. */
    public static FollowUpCategory requiredCategory(CustomerTdsDeduction d) {
        if (d.getStatus() == TdsDeductionStatus.PENDING_ACCEPTANCE) {
            // a claim Finance can decide on; without evidence there is nothing to review yet (and reminders continue)
            return TdsSettlementService.hasEvidence(d) ? FollowUpCategory.TDS_ACCEPTANCE_REVIEW : null;
        }
        if (d.getStatus() != TdsDeductionStatus.ACTIVE || d.getReconciliationStatus() == null) {
            return null;
        }
        return switch (d.getReconciliationStatus()) {
            case DEDUCTED_BY_CUSTOMER, CERTIFICATE_PENDING, CERTIFICATE_RECEIVED, REFLECTED_IN_26AS ->
                    FollowUpCategory.TDS_TAX_CREDIT;
            case MISMATCHED, NOT_REFLECTED -> FollowUpCategory.TDS_DISCREPANCY;
            case RECONCILED, REVERSED, REJECTED -> null;
        };
    }

    /**
     * Brings the deduction's open TDS follow-ups in line with its state, in the caller's transaction (the caller holds
     * the deduction's row lock or has just created it). Returns {created, closed}.
     */
    public int[] sync(CustomerTdsDeduction d, Actor actor) {
        FollowUpCategory required = requiredCategory(d);
        TdsVerificationStage stage = TdsVerificationStage.of(d.getStatus(), d.getReconciliationStatus());
        boolean kept = false;
        int closed = 0;
        for (CustomerFollowUp f : repository.findByTdsDeductionIdAndStatusIn(d.getTdsDeductionId(), OPEN)) {
            if (!kept && f.getCategory() == required) {
                kept = true;
                continue;
            }
            String outcome = f.getCategory() == FollowUpCategory.TDS_ACCEPTANCE_REVIEW
                    ? "Closed automatically: Finance review finished - the TDS claim is now " + stage + "."
                    : required == null
                    ? "Closed automatically: the TDS deduction is now " + stage + (stage == TdsVerificationStage.RECONCILED
                    ? " (tax credit verified)." : "; there is no TDS evidence left to follow up.")
                    : "Closed automatically: superseded by a " + required + " follow-up (TDS now " + stage + ").";
            f.setStatus(FollowUpStatus.COMPLETED);
            f.setOutcome(outcome);
            f.setCompletedAt(LocalDateTime.now());
            f.setCompletedBy(actor.label());
            f.setUpdatedBy(actor.label());
            f.setOpenKey(null);
            repository.save(f);
            event(f, FollowUpEventType.COMPLETED, outcome, actor);
            closed++;
        }
        if (required == null || kept) {
            return new int[]{0, closed};
        }
        boolean review = required == FollowUpCategory.TDS_ACCEPTANCE_REVIEW;
        LocalDate today = LocalDate.now();
        CustomerFollowUp created = repository.saveAndFlush(CustomerFollowUp.builder()
                .clientId(d.getClientId())
                .clientName(d.getClientName())
                .invoiceId(d.getInvoiceId())
                .invoiceNumber(d.getInvoiceNumber())
                .assignedToUserId(review ? properties.getTdsAcceptanceReviewerUserId() : null)
                .assignedToName(review ? reviewerName() : null)
                .scheduledDate(review ? addBusinessDays(today, slaBusinessDays())
                        : scheduledDate(required, d.getFinancialYear(), d.getQuarter(), today))
                .communicationChannel(review ? CommunicationChannel.OTHER : CommunicationChannel.EMAIL)
                .subject(truncate(subject(required, d), 255))
                .notes(truncate(notes(required, d), 4000))
                .status(FollowUpStatus.PENDING)
                .category(required)
                .tdsDeductionId(d.getTdsDeductionId())
                .openKey(openKey(d.getTdsDeductionId(), required))
                .createdBy(actor.label())
                .createdByUserId(actor.userId())
                .updatedBy(actor.label())
                .build());
        event(created, FollowUpEventType.CREATED, (review ? "Finance review task" : "TDS verification follow-up") + " "
                + required + " raised for deduction " + d.getTdsDeductionId() + " (" + stage + ")"
                + (review ? ", due " + created.getScheduledDate() + " (" + slaBusinessDays() + " business days)" : ""),
                actor);
        log.info("[TdsFollowUp] {} raised for TDS {} on invoice {}", required, d.getTdsDeductionId(), d.getInvoiceNumber());
        return new int[]{1, closed};
    }

    /**
     * Sweep: every ACTIVE deduction, every claim awaiting acceptance, and every deduction that still has an open TDS
     * follow-up; then escalates overdue Finance reviews. Idempotent.
     */
    @Transactional
    public TaxComplianceDtos.TdsFollowUpSyncResult syncAll() {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_RECONCILIATION);
        Set<UUID> ids = new LinkedHashSet<>();
        deductionRepository.findByStatusOrderByRecordedAtAsc(TdsDeductionStatus.ACTIVE)
                .forEach(d -> ids.add(d.getTdsDeductionId()));
        deductionRepository.findByStatusOrderByRecordedAtAsc(TdsDeductionStatus.PENDING_ACCEPTANCE)
                .forEach(d -> ids.add(d.getTdsDeductionId()));
        repository.findTdsFollowUps(null, OPEN).forEach(f -> ids.add(f.getTdsDeductionId()));
        int created = 0;
        int closed = 0;
        for (UUID id : ids) {
            CustomerTdsDeduction d = deductionRepository.findByIdForUpdate(id).orElse(null);
            if (d == null) {
                continue;
            }
            int[] r = sync(d, actor);
            created += r[0];
            closed += r[1];
        }
        int escalated = escalateOverdue(actor, LocalDate.now());
        return new TaxComplianceDtos.TdsFollowUpSyncResult(ids.size(), created, closed,
                repository.findTdsFollowUps(null, OPEN).size(), escalated);
    }

    // ================================================================ Finance review escalation

    /**
     * Escalates every open TDS acceptance review whose deadline has passed and that was not escalated yet: assigns it
     * to the Finance Manager ({@code ar.tax-compliance.tds-acceptance-escalation-*}, else the payment reminder policy's
     * escalation assignee) and records an ESCALATED event. Run by the collections scheduler and by {@link #syncAll()}.
     * Concurrent runs: the follow-up's version makes the second one fail and retry on its next run.
     */
    @Transactional
    public int escalateOverdueReviews() {
        return escalateOverdue(Actor.SYSTEM, LocalDate.now());
    }

    int escalateOverdue(Actor actor, LocalDate today) {
        int escalated = 0;
        for (CustomerFollowUp f : repository.findByCategoryAndStatusInAndScheduledDateBefore(
                FollowUpCategory.TDS_ACCEPTANCE_REVIEW, OPEN, today)) {
            if (escalatedAt(f) != null) {
                continue;
            }
            Long managerId = properties.getTdsAcceptanceEscalationUserId();
            String managerName = blank(properties.getTdsAcceptanceEscalationName());
            if (managerId == null && managerName == null) {
                PaymentReminderPolicy policy = reminderPolicyRepository.findByPolicyKey(PaymentReminderPolicy.DEFAULT_KEY)
                        .orElse(null);
                if (policy != null) {
                    managerId = policy.getEscalationAssigneeUserId();
                    managerName = blank(policy.getEscalationAssigneeName());
                }
            }
            if (managerId != null && managerName == null) {
                managerName = "user " + managerId;
            }
            String before = f.getAssignedToName() != null ? f.getAssignedToName() : "(Finance queue, unassigned)";
            if (managerName != null) {
                f.setAssignedToUserId(managerId);
                f.setAssignedToName(truncate(managerName, 100));
            }
            f.setUpdatedBy(actor.label());
            repository.saveAndFlush(f);
            String note = "Finance review overdue: due " + f.getScheduledDate() + " (" + slaBusinessDays()
                    + " business days). Escalated " + (managerName != null ? "from " + before + " to Finance Manager "
                    + managerName : "to the Finance Manager queue (no escalation assignee configured)") + ".";
            event(f, FollowUpEventType.ESCALATED, note, actor);
            log.warn("[TdsFollowUp] review of TDS claim {} on invoice {} overdue since {}: escalated to {}",
                    f.getTdsDeductionId(), f.getInvoiceNumber(), f.getScheduledDate(),
                    managerName != null ? managerName : "the Finance Manager queue");
            escalated++;
        }
        return escalated;
    }

    // ================================================================ read

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.TdsFollowUpView> list(UUID clientId, boolean includeClosed) {
        Set<FollowUpStatus> statuses = includeClosed ? EnumSet.allOf(FollowUpStatus.class) : OPEN;
        return repository.findTdsFollowUps(clientId, statuses).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.TdsFollowUpView> ofDeduction(UUID deductionId) {
        return repository.findByTdsDeductionIdAndStatusIn(deductionId, EnumSet.allOf(FollowUpStatus.class)).stream()
                .map(this::view).toList();
    }

    TaxComplianceDtos.TdsFollowUpView view(CustomerFollowUp f) {
        return new TaxComplianceDtos.TdsFollowUpView(f.getCustomerFollowUpId(), f.effectiveCategory(), f.getTdsDeductionId(),
                f.getClientId(), f.getClientName(), f.getInvoiceId(), f.getInvoiceNumber(), f.getScheduledDate(),
                f.getSubject(), f.getNotes(), f.getStatus(), f.getOutcome(), f.getCreatedAt(), f.getCompletedAt(),
                f.getAssignedToUserId(), f.getAssignedToName(),
                f.getCategory() == FollowUpCategory.TDS_ACCEPTANCE_REVIEW ? escalatedAt(f) : null);
    }

    private LocalDateTime escalatedAt(CustomerFollowUp f) {
        return eventRepository.findFirstByCustomerFollowUpIdAndEventTypeOrderByOccurredAtDesc(f.getCustomerFollowUpId(),
                FollowUpEventType.ESCALATED).map(CustomerFollowUpEvent::getOccurredAt).orElse(null);
    }

    // ================================================================ helpers

    static String openKey(UUID deductionId, FollowUpCategory category) {
        return "TDS:" + deductionId + ":" + category.name();
    }

    /** The date {@code days} business days (Monday-Friday) after {@code start}. AR has no holiday calendar. */
    static LocalDate addBusinessDays(LocalDate start, int days) {
        LocalDate date = start;
        int added = 0;
        while (added < days) {
            date = date.plusDays(1);
            if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY) {
                added++;
            }
        }
        return date;
    }

    private int slaBusinessDays() {
        return Math.max(0, properties.getTdsAcceptanceReviewSlaBusinessDays());
    }

    private String reviewerName() {
        String name = blank(properties.getTdsAcceptanceReviewerName());
        Long id = properties.getTdsAcceptanceReviewerUserId();
        return name != null ? truncate(name, 100) : id != null ? "user " + id : null;
    }

    /** Statutory follow-up date of the deduction's quarter, never before today. */
    static LocalDate scheduledDate(FollowUpCategory category, String financialYear, String quarter, LocalDate today) {
        if (category == FollowUpCategory.TDS_DISCREPANCY || financialYear == null || quarter == null) {
            return today;
        }
        int startYear;
        try {
            startYear = TaxIdentifiers.financialYearStart(financialYear).getYear();
        } catch (RuntimeException ex) {
            return today;
        }
        boolean certificate = category == FollowUpCategory.TDS_CERTIFICATE;
        LocalDate due = switch (quarter) {
            case "Q1" -> certificate ? LocalDate.of(startYear, 8, 15) : LocalDate.of(startYear, 7, 31);
            case "Q2" -> certificate ? LocalDate.of(startYear, 11, 15) : LocalDate.of(startYear, 10, 31);
            case "Q3" -> certificate ? LocalDate.of(startYear + 1, 2, 15) : LocalDate.of(startYear + 1, 1, 31);
            case "Q4" -> certificate ? LocalDate.of(startYear + 1, 6, 15) : LocalDate.of(startYear + 1, 5, 31);
            default -> today;
        };
        return due.isBefore(today) ? today : due;
    }

    /** "Form 168" from tax year 2026-27; "Form 26AS / AIS" before. */
    private static String taxCreditStatement(CustomerTdsDeduction d) {
        boolean renumbered = TdsForms.renumbered(d.getDeductionDate());
        return renumbered ? TdsForms.taxCreditStatement(true) : TdsForms.taxCreditStatement(false) + " / AIS";
    }

    static String subject(FollowUpCategory category, CustomerTdsDeduction d) {
        String what = "TDS " + d.getCurrencyCode() + " " + d.getDeductedAmount().toPlainString() + " on invoice "
                + d.getInvoiceNumber() + " (u/s " + d.getSectionCode() + ", " + d.getFinancialYear() + " " + d.getQuarter() + ")";
        return switch (category) {
            case TDS_CERTIFICATE -> "Obtain " + TdsForms.certificate(d.getDeductionDate()) + ": " + what;
            case TDS_TAX_CREDIT -> "Verify tax credit in " + taxCreditStatement(d) + ": " + what;
            case TDS_DISCREPANCY -> "Resolve TDS discrepancy: " + what;
            case TDS_ACCEPTANCE_REVIEW -> "Finance review: accept or reject customer TDS claim - " + what;
            case PAYMENT -> what;
        };
    }

    private String notes(FollowUpCategory category, CustomerTdsDeduction d) {
        String certificate = TdsForms.certificate(d.getDeductionDate());
        String context = "Deductor TAN " + d.getCustomerTan() + ", deduction date " + d.getDeductionDate()
                + ", TDS deduction " + d.getTdsDeductionId() + ". This is a TDS verification task, not a payment "
                + "reminder: the accepted TDS is not part of the customer's cash outstanding.";
        return switch (category) {
            case TDS_CERTIFICATE -> "Ask the customer for the " + certificate + " covering this deduction. " + context;
            case TDS_TAX_CREDIT -> "Confirm the credit appears in " + taxCreditStatement(d) + " as a final (F) entry "
                    + "under the company's PAN, and import the statement (Tax Credit Import)"
                    + (d.getCertificateNumber() != null ? "; customer evidence: " + certificate + " "
                    + d.getCertificateNumber() : "") + ". " + context;
            case TDS_DISCREPANCY -> "The tax statement or certificate does not agree with the customer's deduction: "
                    + (d.getReconciliationNote() != null ? d.getReconciliationNote() : d.getReconciliationStatus().name())
                    + ". Ask the customer to correct its TDS return (" + TdsForms.statement(TdsForms.renumbered(d.getDeductionDate()))
                    + "), or correct / reverse the deduction in AR. " + context;
            case TDS_ACCEPTANCE_REVIEW -> "Internal Finance task, not a customer communication. The customer claims it "
                    + "deducted TDS " + d.getCurrencyCode() + " " + d.getDeductedAmount().toPlainString() + " on invoice "
                    + d.getInvoiceNumber() + " (evidence: " + evidence(d, certificate) + "). Accept it (TDS_ACCEPTANCE, "
                    + "another user than " + d.getRecordedBy() + "; it then settles the invoice) or reject it (the amount "
                    + "stays owed) within " + slaBusinessDays() + " business days; an overdue review is escalated to the "
                    + "Finance Manager. While the claim is under review no ordinary payment reminder asks the customer "
                    + "for the claimed amount; it remains in the outstanding balance and aging until accepted. Deductor TAN "
                    + d.getCustomerTan() + ", deduction date " + d.getDeductionDate() + ", TDS deduction "
                    + d.getTdsDeductionId() + ".";
            case PAYMENT -> context;
        };
    }

    private static String evidence(CustomerTdsDeduction d, String certificate) {
        List<String> parts = new java.util.ArrayList<>();
        if (d.getSupportingDocumentReference() != null) {
            parts.add("reference " + d.getSupportingDocumentReference());
        }
        if (d.getSupportingDocumentId() != null) {
            parts.add("document " + d.getSupportingDocumentId());
        }
        if (d.getCertificateNumber() != null) {
            parts.add(certificate + " " + d.getCertificateNumber());
        }
        return parts.isEmpty() ? "certificate on file" : String.join(", ", parts);
    }

    private void event(CustomerFollowUp f, FollowUpEventType type, String note, Actor actor) {
        eventRepository.save(CustomerFollowUpEvent.builder().customerFollowUpId(f.getCustomerFollowUpId())
                .eventType(type).note(truncate(note, 4000)).actorUserId(actor.userId()).actorName(actor.label()).build());
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
