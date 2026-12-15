package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.payment.Payment;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction;
import com.AccountReceivableManagement.entity.tax_compliance.TdsSection;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsReconciliationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.payment.PaymentAllocationRepository;
import com.AccountReceivableManagement.repo.payment.PaymentRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.repo.tax_compliance.CustomerTdsDeductionRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.payment.PaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Customer TDS deduction during payment settlement (Level 5).
 * <p>
 * Settlement rule, the same everywhere in AR:
 * <pre>
 * Total settled = bank/cash (ACTIVE allocations of POSTED payments) + ACTIVE customer TDS deductions
 * Outstanding   = invoice grand total - total settled            (never below 0; the invoice total never changes)
 * </pre>
 * A deduction is valid only when: the invoice was sent (has a receivable) and is in the TDS currency; the deduction
 * date is not in the future nor before the invoice date; the customer's approved tax profile (if any) says TDS
 * applies; the section has an APPROVED version in force on the deduction date; the deductor TAN is well-formed (and
 * equals the profile's); the base does not take the invoice's cumulative TDS base above its TDS-able value (taxable
 * value or invoice total, per the section's basis) - which also prevents the same TDS being recorded twice; the amount
 * does not exceed the base nor the outstanding balance; a variance from base x expected rate above the configured
 * tolerance carries a remark. Everything runs under the receivable row lock (and the payment's, when linked), in the
 * same transaction as the cash allocation it accompanies.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TdsSettlementService {

    private final CustomerTdsDeductionRepository deductionRepository;
    private final ReceivableRepository receivableRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentAllocationRepository allocationRepository;
    private final InvoiceRepository invoiceRepository;
    private final TaxComplianceConfigurationService configuration;
    private final TaxComplianceProperties properties;
    private final FinancialActionAuthorizer authorizer;
    private final TaxAuditService audit;
    /** Provider: PaymentService also uses this service (TDS lines of allocations), so it is resolved lazily. */
    private final ObjectProvider<PaymentService> paymentService;
    private final InvoiceTaxReviewService invoiceTaxReviewService;

    // ================================================================ recording

    /** TDS-only settlement (or TDS recorded after the bank receipt was allocated). Idempotent on the key. */
    @Transactional
    public TaxComplianceDtos.TdsDeductionView record(TaxComplianceDtos.TdsDeductionRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_SETTLEMENT);
        String key = blankToNull(request.idempotencyKey());
        if (key != null) {
            var existing = deductionRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                return view(existing.get());
            }
        }
        Payment payment = null;
        if (request.paymentId() != null) {
            payment = paymentRepository.findByIdForUpdate(request.paymentId())
                    .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment not found."));
            if (payment.getStatus() != PaymentStatus.POSTED) {
                throw new GlobalExceptionHandler.ValidationException(
                        "TDS can only accompany a POSTED payment (current: " + payment.getStatus() + ").");
            }
        }
        List<Receivable> locked = receivableRepository.lockByInvoiceIds(List.of(request.invoiceId()));
        if (locked.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The invoice has no receivable: only invoices sent to the client can be settled.");
        }
        Receivable receivable = locked.get(0);
        CustomerTdsDeduction saved = recordLocked(receivable, payment, null, request.tds(), key, actor);
        paymentService.getObject().recompute(receivable);
        return view(saved);
    }

    /**
     * Records one deduction. The caller holds the receivable lock (and the payment lock when {@code payment} is
     * given) and recomputes the receivable afterwards.
     */
    public CustomerTdsDeduction recordLocked(Receivable receivable, Payment payment, UUID allocationId,
                                             TaxComplianceDtos.TdsLine line, String idempotencyKey, Actor actor) {
        if (line == null) {
            throw new GlobalExceptionHandler.ValidationException("TDS details are required.");
        }
        Invoice invoice = invoiceRepository.findById(receivable.getInvoice().getInvoiceId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        String invoiceLabel = "Invoice " + receivable.getInvoiceNumber();
        if (receivable.getCurrencyCode() == null || !receivable.getCurrencyCode().equalsIgnoreCase(properties.getTdsCurrency())) {
            throw new GlobalExceptionHandler.ValidationException(invoiceLabel + " is in " + receivable.getCurrencyCode()
                    + "; customer TDS is deducted in " + properties.getTdsCurrency() + " only.");
        }
        if (payment != null && !payment.getClientId().equals(receivable.getClientId())) {
            throw new GlobalExceptionHandler.ValidationException(invoiceLabel + " belongs to another client than the payment.");
        }
        BigDecimal amount = money(line.tdsAmount(), "TDS amount");
        LocalDate date = line.deductionDate() != null ? line.deductionDate()
                : payment != null ? payment.getPaymentDate() : LocalDate.now();
        if (date.isAfter(LocalDate.now())) {
            throw new GlobalExceptionHandler.ValidationException("The TDS deduction date cannot be in the future.");
        }
        if (receivable.getInvoiceDate() != null && date.isBefore(receivable.getInvoiceDate())) {
            throw new GlobalExceptionHandler.ValidationException("The TDS deduction date " + date
                    + " is before the invoice date " + receivable.getInvoiceDate() + ".");
        }

        CustomerTaxProfile profile = configuration.profileOn(receivable.getClientId(), date).orElse(null);
        if (profile != null && !Boolean.TRUE.equals(profile.getTdsApplicable())) {
            throw new GlobalExceptionHandler.ValidationException("The customer's approved tax profile says TDS does "
                    + "not apply; correct the profile (Finance Manager approval) before recording TDS.");
        }
        String sectionCode = firstNonBlank(line.sectionCode(), profile != null ? profile.getTdsSectionCode() : null);
        if (sectionCode == null) {
            throw new GlobalExceptionHandler.ValidationException("The TDS section is required (none on the customer's profile).");
        }
        TdsSection section = configuration.tdsSectionOn(sectionCode, date).orElseThrow(() ->
                new GlobalExceptionHandler.ValidationException("TDS section " + sectionCode
                        + " has no approved, active version in force on " + date + "."));
        String tan = TaxIdentifiers.requireTan(firstNonBlank(line.customerTan(), profile != null ? profile.getTan() : null),
                "Customer TAN");
        if (profile != null && profile.getTan() != null && !profile.getTan().equals(tan)) {
            throw new GlobalExceptionHandler.ValidationException("TAN " + tan + " differs from the customer's approved "
                    + "TAN " + profile.getTan() + ".");
        }

        BigDecimal tdsAble = TdsCalculator.base(section.getCalculationBasis(), invoice.getSubtotal(), invoice.getGrandTotal());
        BigDecimal claimedBase = nz(deductionRepository.sumActiveBaseByInvoice(invoice.getInvoiceId()));
        BigDecimal remainingBase = tdsAble.subtract(claimedBase);
        BigDecimal base = line.baseAmount() != null ? money(line.baseAmount(), "TDS base amount") : remainingBase;
        if (remainingBase.signum() <= 0 || base.compareTo(remainingBase) > 0) {
            throw new GlobalExceptionHandler.DuplicateResourceException(invoiceLabel + ": TDS is already recorded on "
                    + "a base of " + claimedBase + " of its TDS-able value " + tdsAble + " (" + section.getCalculationBasis()
                    + "); a further base of " + base + " would record TDS twice.");
        }
        if (amount.compareTo(base) > 0) {
            throw new GlobalExceptionHandler.ValidationException("TDS " + amount + " cannot exceed its base " + base + ".");
        }

        BigDecimal outstanding = paymentService.getObject().outstandingOf(receivable);
        if (amount.compareTo(outstanding) > 0) {
            throw new GlobalExceptionHandler.ValidationException("TDS " + amount + " on " + invoiceLabel
                    + " exceeds its outstanding balance " + outstanding.max(BigDecimal.ZERO)
                    + " (invoice total and debit notes - bank receipts - TDS already recorded - credit notes / write-offs).");
        }

        TdsCalculator.Rate expectedRate = TdsCalculator.rate(profile, section, date, base);
        BigDecimal expectedAmount = base.multiply(expectedRate.rate()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        BigDecimal variance = amount.subtract(expectedAmount);
        String remarks = blankToNull(line.remarks());
        if (variance.abs().compareTo(properties.getTdsVarianceTolerance()) > 0 && remarks == null) {
            throw new GlobalExceptionHandler.ValidationException("TDS " + amount + " differs from the expected "
                    + expectedAmount + " (" + expectedRate.rate() + "% of " + base + ", " + expectedRate.source()
                    + ") by " + variance + ": add a remark explaining the customer's deduction.");
        }

        CustomerTdsDeduction deduction = CustomerTdsDeduction.builder()
                .invoiceId(invoice.getInvoiceId())
                .receivableId(receivable.getReceivableId())
                .invoiceNumber(receivable.getInvoiceNumber())
                .clientId(receivable.getClientId())
                .clientName(receivable.getClientName())
                .paymentId(payment != null ? payment.getPaymentId() : null)
                .paymentAllocationId(allocationId)
                .currencyCode(receivable.getCurrencyCode().toUpperCase())
                .tdsSectionId(section.getTdsSectionId())
                .sectionCode(section.getSectionCode())
                .tdsRate(amount.multiply(BigDecimal.valueOf(100)).divide(base, 4, RoundingMode.HALF_UP))
                .expectedRate(expectedRate.rate())
                .baseAmount(base)
                .deductedAmount(amount)
                .rateVarianceAmount(variance)
                .deductionDate(date)
                .customerTan(tan)
                .financialYear(TaxIdentifiers.financialYear(date))
                .quarter(TaxIdentifiers.quarter(date))
                .certificateNumber(blankToNull(line.certificateNumber()))
                .supportingDocumentReference(blankToNull(line.supportingDocumentReference()))
                .status(TdsDeductionStatus.ACTIVE)
                .reconciliationStatus(TdsReconciliationStatus.DEDUCTED_BY_CUSTOMER)
                .activeKey(payment != null ? invoice.getInvoiceId() + ":" + payment.getPaymentId() : null)
                .idempotencyKey(idempotencyKey)
                .remarks(remarks)
                .recordedBy(actor.label())
                .recordedByUserId(actor.userId())
                .recordedAt(LocalDateTime.now())
                .build();
        try {
            deduction = deductionRepository.saveAndFlush(deduction);
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException("TDS for " + invoiceLabel
                    + (payment != null ? " is already recorded with this payment" : " was already recorded by this request")
                    + "; reverse it first to record a corrected deduction.");
        }
        audit.record(TaxRecordType.TDS_DEDUCTION, deduction.getTdsDeductionId(), "RECORDED", null,
                TdsReconciliationStatus.DEDUCTED_BY_CUSTOMER.name(), invoiceLabel + ": TDS " + amount + " u/s "
                        + section.getSectionCode() + " on base " + base + " (expected " + expectedAmount + ", "
                        + expectedRate.source() + ")" + (payment != null ? " with payment " + payment.getPaymentId() : " (TDS only)")
                        + (remarks != null ? ". " + remarks : ""), actor);
        log.info("[TDS] {} recorded {} u/s {} on invoice {} by user {}", deduction.getTdsDeductionId(), amount,
                section.getSectionCode(), receivable.getInvoiceNumber(), actor.userId());
        return deduction;
    }

    // ================================================================ reversal

    /** Reverses a deduction recorded in error: its amount returns to the invoice's outstanding balance. */
    @Transactional
    public TaxComplianceDtos.TdsDeductionView reverse(UUID deductionId, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_REVERSAL);
        String why = requireText(reason, "A reversal reason is required.");
        CustomerTdsDeduction deduction = deductionRepository.findByIdForUpdate(deductionId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("TDS deduction not found."));
        if (deduction.getStatus() == TdsDeductionStatus.REVERSED) {
            throw new GlobalExceptionHandler.ValidationException("This TDS deduction is already reversed.");
        }
        List<Receivable> locked = receivableRepository.lockByIds(List.of(deduction.getReceivableId()));
        reverseLocked(deduction, why, actor);
        locked.forEach(paymentService.getObject()::recompute);
        return view(deduction);
    }

    /** Whether a deduction with this request key exists (idempotent replays of allocation requests). */
    @Transactional(readOnly = true)
    public boolean alreadyRecorded(String idempotencyKey) {
        return idempotencyKey != null && deductionRepository.findByIdempotencyKey(idempotencyKey).isPresent();
    }

    /** ACTIVE deductions recorded with a payment (to reverse with it). */
    @Transactional(readOnly = true)
    public List<CustomerTdsDeduction> activeForPayment(UUID paymentId) {
        return deductionRepository.findByPaymentIdAndStatus(paymentId, TdsDeductionStatus.ACTIVE);
    }

    /** ACTIVE deductions recorded with one cash allocation (to reverse when it is unallocated). */
    @Transactional(readOnly = true)
    public List<CustomerTdsDeduction> activeForAllocation(UUID allocationId) {
        return deductionRepository.findByPaymentAllocationIdAndStatus(allocationId, TdsDeductionStatus.ACTIVE);
    }

    /** Under the caller's receivable lock; the caller recomputes the receivable. */
    public void reverseLocked(CustomerTdsDeduction deduction, String reason, Actor actor) {
        String from = deduction.getReconciliationStatus().name();
        deduction.setStatus(TdsDeductionStatus.REVERSED);
        deduction.setReconciliationStatus(TdsReconciliationStatus.REVERSED);
        deduction.setActiveKey(null);
        deduction.setReversedBy(actor.label());
        deduction.setReversedByUserId(actor.userId());
        deduction.setReversedAt(LocalDateTime.now());
        deduction.setReversalReason(reason.length() > 1000 ? reason.substring(0, 1000) : reason);
        deductionRepository.saveAndFlush(deduction);
        audit.record(TaxRecordType.TDS_DEDUCTION, deduction.getTdsDeductionId(), "REVERSED", from,
                TdsReconciliationStatus.REVERSED.name(), reason, actor);
    }

    // ================================================================ documents

    @Transactional
    public TaxComplianceDtos.TdsDeductionView addDocument(UUID deductionId, MultipartFile file) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_SETTLEMENT);
        CustomerTdsDeduction deduction = deductionRepository.findById(deductionId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("TDS deduction not found."));
        deduction.setSupportingDocumentId(audit.store(TaxRecordType.TDS_DEDUCTION, deductionId, file, actor).getTaxDocumentId());
        return view(deductionRepository.save(deduction));
    }

    // ================================================================ read

    @Transactional(readOnly = true)
    public TaxComplianceDtos.TdsDeductionView get(UUID deductionId) {
        return view(deductionRepository.findById(deductionId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("TDS deduction not found.")));
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.AuditEventView> history(UUID deductionId) {
        return audit.history(TaxRecordType.TDS_DEDUCTION, deductionId);
    }

    /** TDS receivable listing (every filter optional). */
    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.TdsDeductionView> list(UUID clientId, String financialYear, String quarter,
                                                         String sectionCode, TdsDeductionStatus status,
                                                         TdsReconciliationStatus reconciliationStatus) {
        return deductionRepository.search(clientId, blankToNull(financialYear), blankToNull(quarter),
                        blankToNull(sectionCode) == null ? null : sectionCode.trim().toUpperCase(), status,
                        reconciliationStatus).stream()
                .map(TdsSettlementService::view).toList();
    }

    /** ACTIVE TDS receivable grouped by FY / quarter / section / TAN / customer, split by reconciliation status. */
    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.TdsReceivableSummary> summary(UUID clientId, String financialYear) {
        Map<String, List<CustomerTdsDeduction>> groups = new LinkedHashMap<>();
        for (CustomerTdsDeduction d : deductionRepository.search(clientId, blankToNull(financialYear), null, null,
                TdsDeductionStatus.ACTIVE, null)) {
            groups.computeIfAbsent(d.getFinancialYear() + "|" + d.getQuarter() + "|" + d.getSectionCode() + "|"
                    + d.getCustomerTan() + "|" + d.getClientId(), k -> new ArrayList<>()).add(d);
        }
        List<TaxComplianceDtos.TdsReceivableSummary> result = new ArrayList<>();
        groups.values().forEach(list -> {
            CustomerTdsDeduction f = list.get(0);
            Map<TdsReconciliationStatus, BigDecimal> byStatus = new EnumMap<>(TdsReconciliationStatus.class);
            BigDecimal total = BigDecimal.ZERO;
            for (CustomerTdsDeduction d : list) {
                byStatus.merge(d.getReconciliationStatus(), d.getDeductedAmount(), BigDecimal::add);
                total = total.add(d.getDeductedAmount());
            }
            result.add(new TaxComplianceDtos.TdsReceivableSummary(f.getFinancialYear(), f.getQuarter(),
                    f.getSectionCode(), f.getCustomerTan(), f.getClientId(), f.getClientName(), list.size(), total, byStatus));
        });
        return result;
    }

    /** Invoice total = bank/cash + TDS + outstanding, with the TDS records and the (informational) expected TDS. */
    @Transactional(readOnly = true)
    public TaxComplianceDtos.InvoiceSettlement invoiceSettlement(UUID invoiceId) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        Receivable receivable = receivableRepository.findByInvoiceId(invoiceId).orElseThrow(() ->
                new GlobalExceptionHandler.ValidationException("Invoice " + invoice.getInvoiceNumber()
                        + " has not been sent to the client, so it has no settlement yet."));
        BigDecimal bank = nz(allocationRepository.sumPostedByReceivable(receivable.getReceivableId()));
        BigDecimal tds = nz(allocationRepository.sumActiveTdsByReceivable(receivable.getReceivableId()));
        BigDecimal reductions = nz(allocationRepository.sumApprovedReductionsByReceivable(receivable.getReceivableId()));
        BigDecimal debitNotes = nz(allocationRepository.sumApprovedDebitNotesByReceivable(receivable.getReceivableId()));
        BigDecimal settled = bank.add(tds).add(reductions);
        BigDecimal outstanding = receivable.getOutstandingBalance();
        String status = outstanding.signum() == 0 ? "FULLY_SETTLED" : settled.signum() == 0 ? "OPEN" : "PARTIALLY_SETTLED";
        return new TaxComplianceDtos.InvoiceSettlement(invoiceId, invoice.getInvoiceNumber(), receivable.getClientId(),
                receivable.getCurrencyCode(), receivable.getInvoiceAmount().add(debitNotes), bank, tds, reductions, settled,
                outstanding, status, invoiceTaxReviewService.expectedFor(invoice),
                deductionRepository.findByInvoiceIdOrderByRecordedAtAsc(invoiceId).stream()
                        .map(TdsSettlementService::view).toList());
    }

    @Transactional(readOnly = true)
    public List<TaxComplianceDtos.TdsDeductionView> ofPayment(UUID paymentId) {
        return deductionRepository.findByPaymentIdOrderByRecordedAtAsc(paymentId).stream()
                .map(TdsSettlementService::view).toList();
    }

    public static TaxComplianceDtos.TdsDeductionView view(CustomerTdsDeduction d) {
        boolean pending = d.getStatus() == TdsDeductionStatus.ACTIVE
                && d.getReconciliationStatus() != TdsReconciliationStatus.RECONCILED;
        return new TaxComplianceDtos.TdsDeductionView(d.getTdsDeductionId(), d.getInvoiceId(), d.getInvoiceNumber(),
                d.getClientId(), d.getClientName(), d.getPaymentId(), d.getPaymentAllocationId(), d.getCurrencyCode(),
                d.getSectionCode(), d.getTdsRate(), d.getExpectedRate(), d.getBaseAmount(), d.getDeductedAmount(),
                d.getRateVarianceAmount(), d.getDeductionDate(), d.getCustomerTan(), d.getFinancialYear(),
                d.getQuarter(), d.getCertificateId(), d.getCertificateNumber(), d.getSupportingDocumentId(),
                d.getSupportingDocumentReference(), d.getStatus(), d.getReconciliationStatus(), pending,
                d.getReconciliationNote(), d.getRemarks(), d.getRecordedBy(), d.getRecordedAt(), d.getReversedBy(),
                d.getReversedAt(), d.getReversalReason());
    }

    // ================================================================ helpers

    static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal money(BigDecimal value, String what) {
        if (value == null || value.signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException(what + " must be greater than zero.");
        }
        if (value.stripTrailingZeros().scale() > 2) {
            throw new GlobalExceptionHandler.ValidationException(what + " can have at most 2 decimal places.");
        }
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new GlobalExceptionHandler.ValidationException(message);
        }
        return value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String firstNonBlank(String a, String b) {
        return blankToNull(a) != null ? a.trim().toUpperCase() : blankToNull(b) != null ? b.trim().toUpperCase() : null;
    }
}
