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
 * A deduction is valid only when: the invoice was sent (has a receivable) - in INR, or in a foreign currency with an
 * exchange rate frozen at approval (the INR amount deducted is converted at that rate, {@link TdsFxConversion}); the deduction
 * date is not in the future nor before the invoice date; the customer's approved tax profile (if any) says TDS
 * applies; the section has an APPROVED version in force on the deduction date; the deductor TAN is well-formed (and
 * equals the profile's); the base does not take the invoice's cumulative TDS base above its TDS-able value (taxable
 * value or invoice total, per the section's basis) - which also prevents the same TDS being recorded twice; the amount
 * does not exceed the base nor the outstanding balance; a variance from base x expected rate above the configured
 * tolerance carries a remark. Everything runs under the receivable row lock (and the payment's, when linked), in the
 * same transaction as the cash allocation it accompanies.
 * <p>
 * Finance acceptance ({@code ar.tax-compliance.tds-acceptance-required}): when required, a recorded deduction is a
 * customer-confirmed claim (PENDING_ACCEPTANCE) - it reserves its base and amount (no duplicate claim, no
 * over-allocation) but settles nothing; another authorized user accepts it on evidence (ACTIVE: it settles) or rejects
 * it (REJECTED: it never settled). Only ACTIVE deductions are "Accepted TDS" in the settlement rule above. Expected TDS
 * (InvoiceExpectedTds) is informational and never settles anything.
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

    /**
     * TDS verification follow-ups (Payment Reminder / follow-up integration). Setter-injected and optional, so every
     * existing construction of this service keeps working; without it no follow-up is raised and nothing else changes.
     */
    private com.AccountReceivableManagement.service_Imple.collections.TdsFollowUpService followUps;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFollowUps(com.AccountReceivableManagement.service_Imple.collections.TdsFollowUpService followUps) {
        this.followUps = followUps;
    }

    /** Statuses that are still live for a payment / allocation (reversed or withdrawn with it). */
    private static final List<TdsDeductionStatus> LIVE = List.of(TdsDeductionStatus.ACTIVE,
            TdsDeductionStatus.PENDING_ACCEPTANCE);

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
        if (receivable.getCurrencyCode() == null || receivable.getCurrencyCode().isBlank()) {
            throw new GlobalExceptionHandler.ValidationException(invoiceLabel + " has no currency.");
        }
        if (payment != null && !payment.getClientId().equals(receivable.getClientId())) {
            throw new GlobalExceptionHandler.ValidationException(invoiceLabel + " belongs to another client than the payment.");
        }
        // TDS is deducted in INR (the TDS currency). On a foreign-currency invoice the INR amount is the source of
        // truth and settles the invoice at the rate frozen on the invoice at approval - never a later rate.
        String tdsCurrency = properties.getTdsCurrency().toUpperCase();
        String invoiceCurrency = receivable.getCurrencyCode().trim().toUpperCase();
        TdsFxConversion fx = null;
        BigDecimal amountInr;
        BigDecimal amount;
        if (invoiceCurrency.equals(tdsCurrency)) {
            amount = money(line.tdsAmount() != null ? line.tdsAmount() : line.tdsAmountInr(), "TDS amount");
            if (line.tdsAmount() != null && line.tdsAmountInr() != null
                    && money(line.tdsAmountInr(), "TDS amount (" + tdsCurrency + ")").compareTo(amount) != 0) {
                throw new GlobalExceptionHandler.ValidationException(invoiceLabel + " is in " + tdsCurrency + ": TDS "
                        + amount + " and TDS (" + tdsCurrency + ") " + line.tdsAmountInr() + " must be the same amount.");
            }
            amountInr = amount;
        } else {
            fx = invoiceTaxReviewService.frozenSnapshot(invoice.getInvoiceId()).flatMap(TdsFxConversion::of)
                    .filter(c -> invoiceCurrency.equals(c.currencyCode()) && tdsCurrency.equals(c.reportingCurrency()))
                    .orElseThrow(() -> new GlobalExceptionHandler.ValidationException(invoiceLabel + " is in "
                            + invoiceCurrency + " and has no " + invoiceCurrency + "/" + tdsCurrency + " exchange rate "
                            + "frozen at its approval; customer TDS (deducted in " + tdsCurrency + ") can only be "
                            + "converted at the invoice's frozen rate."));
            if (line.tdsAmountInr() == null) {
                throw new GlobalExceptionHandler.ValidationException(invoiceLabel + " is in " + invoiceCurrency
                        + ": enter the TDS the customer deducted in " + tdsCurrency + " (tdsAmountInr); it is converted "
                        + "at the invoice's frozen rate " + fx.rate().stripTrailingZeros().toPlainString() + ".");
            }
            amountInr = money(line.tdsAmountInr(), "TDS amount (" + tdsCurrency + ")");
            amount = fx.toInvoiceCurrency(amountInr);
            if (amount.signum() <= 0) {
                throw new GlobalExceptionHandler.ValidationException("TDS " + tdsCurrency + " " + amountInr
                        + " is less than the smallest " + invoiceCurrency + " amount at the frozen rate "
                        + fx.rate().stripTrailingZeros().toPlainString() + ".");
            }
            if (line.tdsAmount() != null && money(line.tdsAmount(), "TDS amount").compareTo(amount) != 0) {
                throw new GlobalExceptionHandler.ValidationException("TDS " + invoiceCurrency + " " + line.tdsAmount()
                        + " does not match " + tdsCurrency + " " + amountInr + " at the invoice's frozen rate "
                        + fx.rate().stripTrailingZeros().toPlainString() + " (= " + invoiceCurrency + " " + amount
                        + "); send the " + tdsCurrency + " amount only.");
            }
        }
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
        // ACTIVE deductions and claims awaiting acceptance both hold their base (no second claim of the same TDS)
        BigDecimal claimedBase = nz(deductionRepository.sumClaimedBaseByInvoice(invoice.getInvoiceId()));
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
        BigDecimal baseInr = fx == null ? base : fx.baseInr(section.getCalculationBasis(), base, tdsAble);
        if (amountInr.compareTo(baseInr) > 0) {
            throw new GlobalExceptionHandler.ValidationException("TDS " + tdsCurrency + " " + amountInr
                    + " cannot exceed its base " + tdsCurrency + " " + baseInr + ".");
        }

        // Claims awaiting acceptance do not settle, but they reserve their amount: bank + accepted TDS + pending
        // claims + other settlements can never exceed what the invoice is owed (no concurrent over-allocation).
        BigDecimal outstanding = paymentService.getObject().outstandingOf(receivable);
        BigDecimal pendingClaims = nz(deductionRepository.sumPendingAcceptanceByReceivable(receivable.getReceivableId()));
        BigDecimal available = outstanding.subtract(pendingClaims);
        if (amount.compareTo(available) > 0) {
            throw new GlobalExceptionHandler.ValidationException("TDS " + amount + " on " + invoiceLabel
                    + " exceeds its outstanding balance " + available.max(BigDecimal.ZERO)
                    + " (invoice total and debit notes - bank receipts - TDS already recorded - credit notes / write-offs"
                    + (pendingClaims.signum() > 0 ? " - TDS claims awaiting acceptance " + pendingClaims : "") + ").");
        }

        // expected TDS and the variance are INR rules (rates, certificate limits, tolerance): compared in INR
        TdsCalculator.Rate expectedRate = TdsCalculator.rate(profile, section, date, baseInr);
        BigDecimal expectedAmount = baseInr.multiply(expectedRate.rate()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        BigDecimal varianceInr = amountInr.subtract(expectedAmount);
        BigDecimal variance = fx == null ? varianceInr : amount.subtract(fx.toInvoiceCurrency(expectedAmount));
        String remarks = blankToNull(line.remarks());
        if (varianceInr.abs().compareTo(properties.getTdsVarianceTolerance()) > 0 && remarks == null) {
            String unit = fx == null ? "" : tdsCurrency + " ";
            throw new GlobalExceptionHandler.ValidationException("TDS " + unit + amountInr + " differs from the expected "
                    + unit + expectedAmount + " (" + expectedRate.rate() + "% of " + unit + baseInr + ", "
                    + expectedRate.source() + ") by " + unit + varianceInr
                    + ": add a remark explaining the customer's deduction.");
        }

        boolean claimOnly = properties.isTdsAcceptanceRequired();
        LocalDateTime now = LocalDateTime.now();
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
                .tdsRate(amountInr.multiply(BigDecimal.valueOf(100)).divide(baseInr, 4, RoundingMode.HALF_UP))
                .expectedRate(expectedRate.rate())
                .baseAmount(base)
                .deductedAmount(amount)
                .rateVarianceAmount(variance)
                .deductedAmountInr(amountInr)
                .baseAmountInr(baseInr)
                .rateVarianceAmountInr(varianceInr)
                .exchangeRate(fx != null ? fx.rate() : null)
                .exchangeRateId(fx != null ? fx.rateId() : null)
                .exchangeRateRevision(fx != null ? fx.rateRevision() : null)
                .exchangeRateDate(fx != null ? fx.rateEffectiveDate() : null)
                .deductionDate(date)
                .customerTan(tan)
                .financialYear(TaxIdentifiers.financialYear(date))
                .quarter(TaxIdentifiers.quarter(date))
                .certificateNumber(blankToNull(line.certificateNumber()))
                .supportingDocumentReference(blankToNull(line.supportingDocumentReference()))
                // acceptance required: a customer-confirmed claim that settles nothing until Finance accepts it;
                // otherwise the recording Finance user's decision is the acceptance (the behaviour before the policy)
                .status(claimOnly ? TdsDeductionStatus.PENDING_ACCEPTANCE : TdsDeductionStatus.ACTIVE)
                .reconciliationStatus(TdsReconciliationStatus.DEDUCTED_BY_CUSTOMER)
                .acceptedAt(claimOnly ? null : now)
                .acceptedBy(claimOnly ? null : actor.label())
                .acceptedByUserId(claimOnly ? null : actor.userId())
                .activeKey(payment != null ? invoice.getInvoiceId() + ":" + payment.getPaymentId() : null)
                .idempotencyKey(idempotencyKey)
                .remarks(remarks)
                .recordedBy(actor.label())
                .recordedByUserId(actor.userId())
                .recordedAt(now)
                .build();
        try {
            deduction = deductionRepository.saveAndFlush(deduction);
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException("TDS for " + invoiceLabel
                    + (payment != null ? " is already recorded with this payment" : " was already recorded by this request")
                    + "; reverse it first to record a corrected deduction.");
        }
        audit.record(TaxRecordType.TDS_DEDUCTION, deduction.getTdsDeductionId(), "RECORDED", null,
                claimOnly ? TdsDeductionStatus.PENDING_ACCEPTANCE.name() : TdsReconciliationStatus.DEDUCTED_BY_CUSTOMER.name(),
                (claimOnly ? "Customer TDS claim awaiting Finance acceptance (does not settle the invoice yet). " : "")
                        + invoiceLabel + ": TDS " + amount + " u/s "
                        + section.getSectionCode() + " on base " + base + " (expected " + expectedAmount + ", "
                        + expectedRate.source() + ")"
                        + (fx == null ? "" : " = " + tdsCurrency + " " + amountInr + " on base " + tdsCurrency + " "
                        + baseInr + " (expected " + tdsCurrency + " " + expectedAmount + ") / frozen rate "
                        + fx.rate().stripTrailingZeros().toPlainString() + " (rate " + fx.rateId() + " rev "
                        + fx.rateRevision() + ", effective " + fx.rateEffectiveDate() + ")")
                        + (payment != null ? " with payment " + payment.getPaymentId() : " (TDS only)")
                        + (remarks != null ? ". " + remarks : "")
                        + evidenceNote(deduction), actor);
        log.info("[TDS] {} recorded {} u/s {} on invoice {} by user {} ({})", deduction.getTdsDeductionId(), amount,
                section.getSectionCode(), receivable.getInvoiceNumber(), actor.userId(), deduction.getStatus());
        syncFollowUps(deduction, actor);
        return deduction;
    }

    // ================================================================ Finance acceptance (maker-checker)

    /**
     * Accepts a customer TDS claim: from now on it settles the invoice (outstanding falls by its amount) and is a TDS
     * receivable pending verification. Refused for the user who recorded it (maker-checker), without evidence (a
     * supporting document, its reference, or a Form 16A number), or when the invoice no longer owes the amount.
     */
    @Transactional
    public TaxComplianceDtos.TdsDeductionView accept(UUID deductionId, String note) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_ACCEPTANCE);
        CustomerTdsDeduction deduction = deductionRepository.findByIdForUpdate(deductionId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("TDS deduction not found."));
        if (deduction.getStatus() != TdsDeductionStatus.PENDING_ACCEPTANCE) {
            throw new GlobalExceptionHandler.ValidationException("Only a TDS claim awaiting acceptance can be accepted "
                    + "(this one is " + deduction.getStatus() + ").");
        }
        authorizer.requireDifferentFromMaker(deduction.getRecordedByUserId(), actor, "TDS claim");
        if (!hasEvidence(deduction)) {
            throw new GlobalExceptionHandler.ValidationException("TDS claim on invoice " + deduction.getInvoiceNumber()
                    + " has no supporting evidence: attach the customer's confirmation / challan (document or its "
                    + "reference) or the " + TdsForms.certificate(deduction.getDeductionDate())
                    + " before accepting it, or reject the claim.");
        }
        List<Receivable> locked = receivableRepository.lockByIds(List.of(deduction.getReceivableId()));
        Receivable receivable = locked.get(0);
        BigDecimal outstanding = paymentService.getObject().outstandingOf(receivable);
        if (deduction.getDeductedAmount().compareTo(outstanding) > 0) {
            throw new GlobalExceptionHandler.ValidationException("TDS " + deduction.getDeductedAmount() + " on invoice "
                    + deduction.getInvoiceNumber() + " exceeds its outstanding balance " + outstanding.max(BigDecimal.ZERO)
                    + ": the invoice has been settled otherwise since the claim was recorded. Reject the claim.");
        }
        deduction.setStatus(TdsDeductionStatus.ACTIVE);
        deduction.setAcceptedAt(LocalDateTime.now());
        deduction.setAcceptedBy(actor.label());
        deduction.setAcceptedByUserId(actor.userId());
        deduction.setAcceptanceNote(truncate(blankToNull(note)));
        deductionRepository.saveAndFlush(deduction);
        audit.record(TaxRecordType.TDS_DEDUCTION, deduction.getTdsDeductionId(), "ACCEPTED",
                TdsDeductionStatus.PENDING_ACCEPTANCE.name(), deduction.getReconciliationStatus().name(),
                "Accepted by Finance: TDS " + deduction.getDeductedAmount() + " now settles invoice "
                        + deduction.getInvoiceNumber() + " and is pending verification"
                        + (blankToNull(note) != null ? ". " + note.trim() : "") + evidenceNote(deduction), actor);
        paymentService.getObject().recompute(receivable);
        syncFollowUps(deduction, actor);
        return view(deduction);
    }

    /** Rejects a customer TDS claim: it never settles the invoice (the customer still owes the amount). */
    @Transactional
    public TaxComplianceDtos.TdsDeductionView reject(UUID deductionId, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_ACCEPTANCE);
        String why = requireText(reason, "A rejection reason is required.");
        CustomerTdsDeduction deduction = deductionRepository.findByIdForUpdate(deductionId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("TDS deduction not found."));
        if (deduction.getStatus() != TdsDeductionStatus.PENDING_ACCEPTANCE) {
            throw new GlobalExceptionHandler.ValidationException("Only a TDS claim awaiting acceptance can be rejected "
                    + "(this one is " + deduction.getStatus() + "; reverse an accepted deduction instead).");
        }
        authorizer.requireDifferentFromMaker(deduction.getRecordedByUserId(), actor, "TDS claim");
        rejectLocked(deduction, "REJECTED", why, actor);
        return view(deduction);
    }

    private void rejectLocked(CustomerTdsDeduction deduction, String action, String reason, Actor actor) {
        deduction.setStatus(TdsDeductionStatus.REJECTED);
        deduction.setReconciliationStatus(TdsReconciliationStatus.REJECTED);
        deduction.setActiveKey(null);
        deduction.setRejectedAt(LocalDateTime.now());
        deduction.setRejectedBy(actor.label());
        deduction.setRejectedByUserId(actor.userId());
        deduction.setRejectionReason(truncate(reason));
        deductionRepository.saveAndFlush(deduction);
        audit.record(TaxRecordType.TDS_DEDUCTION, deduction.getTdsDeductionId(), action,
                TdsDeductionStatus.PENDING_ACCEPTANCE.name(), TdsReconciliationStatus.REJECTED.name(),
                "TDS claim not accepted; it never settled invoice " + deduction.getInvoiceNumber() + ": " + reason, actor);
        syncFollowUps(deduction, actor);
    }

    /** Evidence Finance can accept a claim on: a stored document, its reference, or a TDS certificate (131 / 16A). */
    public static boolean hasEvidence(CustomerTdsDeduction d) {
        return d.getSupportingDocumentId() != null || d.getCertificateId() != null
                || blankToNull(d.getSupportingDocumentReference()) != null || blankToNull(d.getCertificateNumber()) != null;
    }

    private static String evidenceNote(CustomerTdsDeduction d) {
        List<String> parts = new ArrayList<>();
        if (d.getSupportingDocumentReference() != null) {
            parts.add("evidence ref " + d.getSupportingDocumentReference());
        }
        if (d.getSupportingDocumentId() != null) {
            parts.add("document " + d.getSupportingDocumentId());
        }
        if (d.getCertificateNumber() != null) {
            parts.add(TdsForms.certificate(d.getDeductionDate()) + " " + d.getCertificateNumber());
        }
        return parts.isEmpty() ? "" : " [" + String.join(", ", parts) + "]";
    }

    private void syncFollowUps(CustomerTdsDeduction deduction, Actor actor) {
        if (followUps != null) {
            followUps.sync(deduction, actor);
        }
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
        if (deduction.getStatus() == TdsDeductionStatus.REJECTED) {
            throw new GlobalExceptionHandler.ValidationException("This TDS claim was rejected; it never settled the invoice.");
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

    /** ACTIVE deductions and pending claims recorded with a payment (to reverse / withdraw with it). */
    @Transactional(readOnly = true)
    public List<CustomerTdsDeduction> activeForPayment(UUID paymentId) {
        return deductionRepository.findByPaymentIdAndStatusIn(paymentId, LIVE);
    }

    /** ACTIVE deductions and pending claims recorded with one cash allocation (undone when it is unallocated). */
    @Transactional(readOnly = true)
    public List<CustomerTdsDeduction> activeForAllocation(UUID allocationId) {
        return deductionRepository.findByPaymentAllocationIdAndStatusIn(allocationId, LIVE);
    }

    /**
     * Under the caller's receivable lock; the caller recomputes the receivable. A claim never accepted is withdrawn
     * (REJECTED - it never settled anything); an accepted deduction is REVERSED (it settled until now).
     */
    public void reverseLocked(CustomerTdsDeduction deduction, String reason, Actor actor) {
        if (deduction.getStatus() == TdsDeductionStatus.PENDING_ACCEPTANCE) {
            rejectLocked(deduction, "WITHDRAWN", "Withdrawn before acceptance: " + reason, actor);
            return;
        }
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
        syncFollowUps(deduction, actor);
    }

    // ================================================================ documents

    @Transactional
    public TaxComplianceDtos.TdsDeductionView addDocument(UUID deductionId, MultipartFile file) {
        Actor actor = authorizer.requirePermission(FinancialAction.TDS_SETTLEMENT);
        CustomerTdsDeduction deduction = deductionRepository.findByIdForUpdate(deductionId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("TDS deduction not found."));
        deduction.setSupportingDocumentId(audit.store(TaxRecordType.TDS_DEDUCTION, deductionId, file, actor).getTaxDocumentId());
        deduction = deductionRepository.saveAndFlush(deduction);
        // a claim that just became evidenced is now reviewable: its Finance review task starts (no-op otherwise)
        syncFollowUps(deduction, actor);
        return view(deduction);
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
                // statutory (INR) figure: a foreign-currency deduction counts with the INR amount deducted
                byStatus.merge(d.getReconciliationStatus(), inr(d), BigDecimal::add);
                total = total.add(inr(d));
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
        List<CustomerTdsDeduction> deductions = deductionRepository.findByInvoiceIdOrderByRecordedAtAsc(invoiceId);
        BigDecimal pendingAcceptance = BigDecimal.ZERO;
        BigDecimal reconciled = BigDecimal.ZERO;
        for (CustomerTdsDeduction d : deductions) {
            if (d.getStatus() == TdsDeductionStatus.PENDING_ACCEPTANCE) {
                pendingAcceptance = pendingAcceptance.add(d.getDeductedAmount());
            } else if (d.getStatus() == TdsDeductionStatus.ACTIVE
                    && d.getReconciliationStatus() == TdsReconciliationStatus.RECONCILED) {
                reconciled = reconciled.add(d.getDeductedAmount());
            }
        }
        TaxComplianceDtos.ExpectedTdsView expected = invoiceTaxReviewService.expectedFor(invoice);
        BigDecimal invoiceTotal = receivable.getInvoiceAmount().add(debitNotes);
        BigDecimal expectedNet = expected != null && expected.tdsApplicable() && expected.expectedAmount() != null
                ? invoiceTotal.subtract(expected.expectedAmount()) : invoiceTotal;
        return new TaxComplianceDtos.InvoiceSettlement(invoiceId, invoice.getInvoiceNumber(), receivable.getClientId(),
                receivable.getCurrencyCode(), invoiceTotal, bank, tds, reductions, settled,
                outstanding, status, expected, deductions.stream().map(TdsSettlementService::view).toList(),
                pendingAcceptance, tds.subtract(reconciled), reconciled, expectedNet);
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
                d.getReversedAt(), d.getReversalReason(),
                com.AccountReceivableManagement.entity_enums.tax_compliance.TdsVerificationStage.of(d.getStatus(),
                        d.getReconciliationStatus()), d.getStatus() == TdsDeductionStatus.ACTIVE, d.getAcceptedBy(),
                d.getAcceptedAt(), d.getAcceptanceNote(), d.getRejectedBy(), d.getRejectedAt(), d.getRejectionReason(),
                TDS_CURRENCY, d.inrAmount(), d.getBaseAmountInr() != null ? d.getBaseAmountInr()
                        : d.inrAmount() != null && d.getExchangeRate() == null ? d.getBaseAmount() : null,
                d.getRateVarianceAmountInr() != null ? d.getRateVarianceAmountInr()
                        : d.inrAmount() != null && d.getExchangeRate() == null ? d.getRateVarianceAmount() : null,
                d.getExchangeRate(), d.getExchangeRateId(), d.getExchangeRateRevision(), d.getExchangeRateDate(),
                com.AccountReceivableManagement.entity_enums.tax_compliance.TdsEvidenceStatus.of(d),
                com.AccountReceivableManagement.entity_enums.tax_compliance.TdsTaxCreditStatus.of(d.getStatus(),
                        d.getReconciliationStatus()));
    }

    /** The currency customer TDS is deducted, certified and reported in. */
    static final String TDS_CURRENCY = "INR";

    /** A deduction's statutory (INR) amount; deducted_amount for a row that predates V34 (INR only then). */
    public static BigDecimal inr(CustomerTdsDeduction d) {
        return d.inrAmount() != null ? d.inrAmount() : d.getDeductedAmount();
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

    private static String truncate(String value) {
        return value == null || value.length() <= 1000 ? value : value.substring(0, 1000);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String firstNonBlank(String a, String b) {
        return blankToNull(a) != null ? a.trim().toUpperCase() : blankToNull(b) != null ? b.trim().toUpperCase() : null;
    }
}
