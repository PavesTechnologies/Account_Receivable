package com.AccountReceivableManagement.service_Imple.receivable;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.receivable.ReceivableAdjustmentDtos;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceTaxComponent;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity.receivable.ReceivableAdjustment;
import com.AccountReceivableManagement.entity.tax_compliance.InvoiceTaxSnapshot;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstDocumentType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstReturnStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableAdjustmentRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.repo.tax_compliance.GstReturnPeriodRepository;
import com.AccountReceivableManagement.repo.tax_compliance.InvoiceTaxSnapshotRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.payment.PaymentService;
import com.AccountReceivableManagement.service_Imple.tax_compliance.InvoiceTaxReviewService;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TaxAuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Credit notes, debit notes and write-offs - the "other approved adjustments" of AR settlement.
 * <ul>
 *   <li>Any finance role raises one (PENDING_APPROVAL, no balance effect); a Finance Manager other than the maker
 *       approves it (or rejects it). Only an APPROVED adjustment changes the invoice's outstanding balance, recomputed
 *       under the receivable lock by {@link PaymentService#recompute}.</li>
 *   <li>Credit / debit note GST is split at the original invoice's rates: from its frozen GST snapshot when it has one
 *       (INVOICE_TAX_SNAPSHOT), otherwise in proportion to the invoice's own tax components (INVOICE_TAX_PROPORTION).
 *       An approved note with a GST snapshot is reported in GSTR-1 as its own document. A write-off has no GST.</li>
 *   <li>Limits: a credit note or write-off never exceeds the outstanding balance (AR has no refund / customer-credit
 *       process), and credit notes never exceed the invoice's taxable value plus debit notes.</li>
 *   <li>An approved adjustment is cancelled, never deleted; a credit / debit note already in a FILED GST return
 *       cannot be cancelled (issue the opposite note instead).</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReceivableAdjustmentService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final ReceivableAdjustmentRepository adjustmentRepository;
    private final ReceivableRepository receivableRepository;
    private final InvoiceRepository invoiceRepository;
    private final InvoiceTaxSnapshotRepository snapshotRepository;
    private final GstReturnPeriodRepository returnPeriodRepository;
    private final PaymentService paymentService;
    private final InvoiceTaxReviewService invoiceTaxReviewService;
    private final FinancialActionAuthorizer authorizer;
    private final TaxAuditService audit;
    private final TaxComplianceProperties properties;

    @Transactional
    public ReceivableAdjustmentDtos.AdjustmentView create(ReceivableAdjustmentDtos.AdjustmentRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.RECEIVABLE_ADJUSTMENT);
        String key = blankToNull(request.idempotencyKey());
        if (key != null) {
            var existing = adjustmentRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                return view(existing.get());
            }
        }
        Receivable receivable = lockReceivable(request.invoiceId());
        Invoice invoice = invoiceRepository.findById(request.invoiceId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        ReceivableAdjustmentType type = request.adjustmentType();
        BigDecimal amount = money(request.amount());
        LocalDate date = request.documentDate() != null ? request.documentDate() : LocalDate.now();
        if (date.isAfter(LocalDate.now())) {
            throw new GlobalExceptionHandler.ValidationException("The document date cannot be in the future.");
        }
        if (receivable.getInvoiceDate() != null && date.isBefore(receivable.getInvoiceDate())) {
            throw new GlobalExceptionHandler.ValidationException("The document date " + date
                    + " is before the invoice date " + receivable.getInvoiceDate() + ".");
        }

        BigDecimal[] gst = new BigDecimal[]{zero(), zero(), zero(), zero()};
        String basis = "NONE";
        if (type.gstDocument()) {
            InvoiceTaxSnapshot original = invoiceTaxReviewService.frozenSnapshot(invoice.getInvoiceId()).orElse(null);
            if (original != null) {
                gst = new BigDecimal[]{pct(amount, original.getCgstRate()), pct(amount, original.getSgstRate()),
                        pct(amount, original.getIgstRate()), pct(amount, original.getCessRate())};
                basis = "INVOICE_TAX_SNAPSHOT";
            } else {
                gst = proportional(invoice, amount);
                basis = "INVOICE_TAX_PROPORTION";
            }
        }
        BigDecimal totalGst = gst[0].add(gst[1]).add(gst[2]).add(gst[3]);
        BigDecimal total = amount.add(totalGst);
        if (type == ReceivableAdjustmentType.CREDIT_NOTE) {
            requireCreditNoteWithinInvoice(invoice, amount);
        }
        if (type != ReceivableAdjustmentType.DEBIT_NOTE) {
            requireWithinOutstanding(receivable, total, type);
        }

        long sequence = adjustmentRepository.findByInvoiceIdOrderByCreatedAtAsc(invoice.getInvoiceId()).stream()
                .filter(a -> a.getAdjustmentType() == type).count() + 1;
        ReceivableAdjustment adjustment = ReceivableAdjustment.builder()
                .adjustmentNumber(type.numberPrefix() + "-" + invoice.getInvoiceNumber() + "-" + sequence)
                .adjustmentType(type)
                .invoiceId(invoice.getInvoiceId())
                .receivableId(receivable.getReceivableId())
                .invoiceNumber(receivable.getInvoiceNumber())
                .clientId(receivable.getClientId())
                .clientName(receivable.getClientName())
                .currencyCode(receivable.getCurrencyCode())
                .documentDate(date)
                .reason(request.reason().trim())
                .taxableAmount(amount)
                .cgstAmount(gst[0]).sgstAmount(gst[1]).igstAmount(gst[2]).cessAmount(gst[3])
                .totalGst(totalGst)
                .totalAmount(total)
                .gstBasis(basis)
                .status(ReceivableAdjustmentStatus.PENDING_APPROVAL)
                .idempotencyKey(key)
                .createdBy(actor.label())
                .createdByUserId(actor.userId())
                .createdAt(LocalDateTime.now())
                .build();
        try {
            adjustment = adjustmentRepository.saveAndFlush(adjustment);
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException("This adjustment request was already recorded.");
        }
        audit.record(TaxRecordType.RECEIVABLE_ADJUSTMENT, adjustment.getReceivableAdjustmentId(), "CREATED", null,
                ReceivableAdjustmentStatus.PENDING_APPROVAL.name(), type + " " + adjustment.getAdjustmentNumber() + " of "
                        + total + " " + adjustment.getCurrencyCode() + " on invoice " + invoice.getInvoiceNumber()
                        + ": " + adjustment.getReason(), actor);
        return view(adjustment);
    }

    @Transactional
    public ReceivableAdjustmentDtos.AdjustmentView approve(UUID adjustmentId, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.RECEIVABLE_ADJUSTMENT_APPROVAL);
        ReceivableAdjustment adjustment = lockAdjustment(adjustmentId);
        requireStatus(adjustment, ReceivableAdjustmentStatus.PENDING_APPROVAL);
        authorizer.requireDifferentFromMaker(adjustment.getCreatedByUserId(), approver, adjustment.getAdjustmentType()
                .name().toLowerCase().replace('_', ' '));
        Receivable receivable = lockReceivable(adjustment.getInvoiceId());
        Invoice invoice = invoiceRepository.findById(adjustment.getInvoiceId())
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        if (adjustment.getAdjustmentType() == ReceivableAdjustmentType.CREDIT_NOTE) {
            requireCreditNoteWithinInvoice(invoice, adjustment.getTaxableAmount());
        }
        if (adjustment.getAdjustmentType() != ReceivableAdjustmentType.DEBIT_NOTE) {
            requireWithinOutstanding(receivable, adjustment.getTotalAmount(), adjustment.getAdjustmentType());
        }
        adjustment.setStatus(ReceivableAdjustmentStatus.APPROVED);
        adjustment.setApprovedBy(approver.label());
        adjustment.setApprovedByUserId(approver.userId());
        adjustment.setApprovedAt(LocalDateTime.now());
        adjustment.setApprovalComment(blankToNull(comment));
        adjustmentRepository.saveAndFlush(adjustment);
        paymentService.recompute(receivable);

        String gstNote = "";
        if (adjustment.getAdjustmentType().gstDocument()) {
            InvoiceTaxSnapshot original = invoiceTaxReviewService.frozenSnapshot(invoice.getInvoiceId()).orElse(null);
            if (original != null) {
                invoiceTaxReviewService.snapshotNote(adjustment.getReceivableAdjustmentId(),
                        adjustment.getAdjustmentNumber(),
                        adjustment.getAdjustmentType() == ReceivableAdjustmentType.CREDIT_NOTE
                                ? GstDocumentType.CREDIT_NOTE : GstDocumentType.DEBIT_NOTE,
                        adjustment.getDocumentDate(), original, adjustment.getTaxableAmount(), adjustment.getCgstAmount(),
                        adjustment.getSgstAmount(), adjustment.getIgstAmount(), adjustment.getCessAmount(), approver);
                gstNote = "; reported as a GST " + adjustment.getAdjustmentType();
            } else {
                gstNote = "; the invoice has no GST snapshot, so this note is not in the GST register";
            }
        }
        audit.record(TaxRecordType.RECEIVABLE_ADJUSTMENT, adjustmentId, "APPROVED",
                ReceivableAdjustmentStatus.PENDING_APPROVAL.name(), ReceivableAdjustmentStatus.APPROVED.name(),
                (comment == null ? "" : comment) + gstNote, approver);
        return view(adjustment);
    }

    @Transactional
    public ReceivableAdjustmentDtos.AdjustmentView reject(UUID adjustmentId, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.RECEIVABLE_ADJUSTMENT_APPROVAL);
        ReceivableAdjustment adjustment = lockAdjustment(adjustmentId);
        requireStatus(adjustment, ReceivableAdjustmentStatus.PENDING_APPROVAL);
        authorizer.requireDifferentFromMaker(adjustment.getCreatedByUserId(), approver, "adjustment");
        String why = requireText(reason, "A rejection reason is required.");
        adjustment.setStatus(ReceivableAdjustmentStatus.REJECTED);
        adjustment.setRejectedBy(approver.label());
        adjustment.setRejectedAt(LocalDateTime.now());
        adjustment.setRejectionReason(why);
        adjustmentRepository.save(adjustment);
        audit.record(TaxRecordType.RECEIVABLE_ADJUSTMENT, adjustmentId, "REJECTED",
                ReceivableAdjustmentStatus.PENDING_APPROVAL.name(), ReceivableAdjustmentStatus.REJECTED.name(), why, approver);
        return view(adjustment);
    }

    /** Takes back an approved adjustment (kept as history); the invoice balance is recomputed. */
    @Transactional
    public ReceivableAdjustmentDtos.AdjustmentView cancel(UUID adjustmentId, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.RECEIVABLE_ADJUSTMENT_APPROVAL);
        String why = requireText(reason, "A cancellation reason is required.");
        ReceivableAdjustment adjustment = lockAdjustment(adjustmentId);
        requireStatus(adjustment, ReceivableAdjustmentStatus.APPROVED);
        Receivable receivable = lockReceivable(adjustment.getInvoiceId());
        InvoiceTaxSnapshot noteSnapshot = snapshotRepository.findByInvoiceId(adjustmentId).orElse(null);
        if (noteSnapshot != null && Boolean.TRUE.equals(noteSnapshot.getFrozen())
                && returnPeriodRepository.existsByGstinAndStatusAndPeriodStartLessThanEqualAndPeriodEndGreaterThanEqual(
                noteSnapshot.getSupplierGstin(), GstReturnStatus.FILED, noteSnapshot.getDocumentDate(),
                noteSnapshot.getDocumentDate())) {
            throw new GlobalExceptionHandler.ValidationException(adjustment.getAdjustmentNumber()
                    + " is in a filed GST return and cannot be cancelled; issue the opposite note instead.");
        }
        if (adjustment.getAdjustmentType() == ReceivableAdjustmentType.DEBIT_NOTE
                && paymentService.outstandingOf(receivable).compareTo(adjustment.getTotalAmount()) < 0) {
            throw new GlobalExceptionHandler.ValidationException("Debit note " + adjustment.getAdjustmentNumber()
                    + " is already (partly) paid; cancelling it would make the balance negative.");
        }
        adjustment.setStatus(ReceivableAdjustmentStatus.CANCELLED);
        adjustment.setCancelledBy(approver.label());
        adjustment.setCancelledByUserId(approver.userId());
        adjustment.setCancelledAt(LocalDateTime.now());
        adjustment.setCancellationReason(why);
        adjustmentRepository.saveAndFlush(adjustment);
        paymentService.recompute(receivable);
        if (noteSnapshot != null && Boolean.TRUE.equals(noteSnapshot.getFrozen())) {
            noteSnapshot.setFrozen(false);
            noteSnapshot.setValidationMessages("Cancelled: " + why);
            snapshotRepository.save(noteSnapshot);
        }
        audit.record(TaxRecordType.RECEIVABLE_ADJUSTMENT, adjustmentId, "CANCELLED",
                ReceivableAdjustmentStatus.APPROVED.name(), ReceivableAdjustmentStatus.CANCELLED.name(), why, approver);
        return view(adjustment);
    }

    @Transactional(readOnly = true)
    public List<ReceivableAdjustmentDtos.AdjustmentView> list(UUID clientId, UUID invoiceId, ReceivableAdjustmentType type,
                                                              ReceivableAdjustmentStatus status) {
        return adjustmentRepository.search(clientId, invoiceId, type, status).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public ReceivableAdjustmentDtos.AdjustmentView get(UUID adjustmentId) {
        return view(adjustmentRepository.findById(adjustmentId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Adjustment not found.")));
    }

    // ================================================================ helpers

    /** GST of a note in proportion to the invoice's own tax components (invoice without GST snapshot). */
    private BigDecimal[] proportional(Invoice invoice, BigDecimal taxable) {
        BigDecimal subtotal = invoice.getSubtotal();
        BigDecimal[] gst = new BigDecimal[]{zero(), zero(), zero(), zero()};
        if (subtotal == null || subtotal.signum() == 0) {
            return gst;
        }
        for (InvoiceTaxComponent c : invoice.getTaxComponents()) {
            BigDecimal share = c.getTaxAmount().multiply(taxable).divide(subtotal, 2, RoundingMode.HALF_UP);
            String code = c.getTaxTypeCode();
            int slot = code.equalsIgnoreCase(properties.getCgstTaxTypeCode()) ? 0
                    : code.equalsIgnoreCase(properties.getSgstTaxTypeCode()) ? 1
                    : code.equalsIgnoreCase(properties.getIgstTaxTypeCode()) ? 2
                    : code.equalsIgnoreCase(properties.getCessTaxTypeCode()) ? 3 : -1;
            if (slot < 0) {
                throw new GlobalExceptionHandler.ValidationException("Invoice " + invoice.getInvoiceNumber()
                        + " carries tax component " + code + ", which is not a GST component; a GST note cannot be split.");
            }
            gst[slot] = gst[slot].add(share);
        }
        return gst;
    }

    private void requireCreditNoteWithinInvoice(Invoice invoice, BigDecimal taxable) {
        BigDecimal credited = adjustmentRepository.sumApprovedTaxable(invoice.getInvoiceId(), ReceivableAdjustmentType.CREDIT_NOTE);
        BigDecimal debited = adjustmentRepository.sumApprovedTaxable(invoice.getInvoiceId(), ReceivableAdjustmentType.DEBIT_NOTE);
        BigDecimal limit = (invoice.getSubtotal() == null ? zero() : invoice.getSubtotal()).add(debited).subtract(credited);
        if (taxable.compareTo(limit) > 0) {
            throw new GlobalExceptionHandler.ValidationException("Credit notes on invoice " + invoice.getInvoiceNumber()
                    + " cannot exceed its taxable value plus debit notes: at most " + limit.max(zero()) + " remains.");
        }
    }

    private void requireWithinOutstanding(Receivable receivable, BigDecimal total, ReceivableAdjustmentType type) {
        BigDecimal outstanding = paymentService.outstandingOf(receivable);
        if (total.compareTo(outstanding) > 0) {
            throw new GlobalExceptionHandler.ValidationException("A " + type.name().toLowerCase().replace('_', ' ')
                    + " of " + total + " exceeds invoice " + receivable.getInvoiceNumber() + "'s outstanding balance "
                    + outstanding.max(zero()) + "; refunds and customer credit balances are not handled in AR.");
        }
    }

    private Receivable lockReceivable(UUID invoiceId) {
        List<Receivable> locked = receivableRepository.lockByInvoiceIds(List.of(invoiceId));
        if (locked.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The invoice has no receivable: only invoices sent to the client can be adjusted.");
        }
        return locked.get(0);
    }

    private ReceivableAdjustment lockAdjustment(UUID id) {
        return adjustmentRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Adjustment not found."));
    }

    private static void requireStatus(ReceivableAdjustment a, ReceivableAdjustmentStatus expected) {
        if (a.getStatus() != expected) {
            throw new GlobalExceptionHandler.ValidationException(a.getAdjustmentNumber() + " must be " + expected
                    + " for this action (current: " + a.getStatus() + ").");
        }
    }

    private ReceivableAdjustmentDtos.AdjustmentView view(ReceivableAdjustment a) {
        BigDecimal outstanding = receivableRepository.findById(a.getReceivableId())
                .map(Receivable::getOutstandingBalance).orElse(null);
        return new ReceivableAdjustmentDtos.AdjustmentView(a.getReceivableAdjustmentId(), a.getAdjustmentNumber(),
                a.getAdjustmentType(), a.getInvoiceId(), a.getInvoiceNumber(), a.getClientId(), a.getClientName(),
                a.getCurrencyCode(), a.getDocumentDate(), a.getReason(), a.getTaxableAmount(), a.getCgstAmount(),
                a.getSgstAmount(), a.getIgstAmount(), a.getCessAmount(), a.getTotalGst(), a.getTotalAmount(),
                a.getGstBasis(), a.getStatus(), a.getCreatedBy(), a.getCreatedAt(), a.getApprovedBy(), a.getApprovedAt(),
                a.getApprovalComment(), a.getRejectedBy(), a.getRejectedAt(), a.getRejectionReason(), a.getCancelledBy(),
                a.getCancelledAt(), a.getCancellationReason(), outstanding);
    }

    private static BigDecimal pct(BigDecimal amount, BigDecimal rate) {
        return rate == null ? zero() : amount.multiply(rate).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(BigDecimal value) {
        if (value == null || value.signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException("The amount must be greater than zero.");
        }
        if (value.stripTrailingZeros().scale() > 2) {
            throw new GlobalExceptionHandler.ValidationException("The amount can have at most 2 decimal places.");
        }
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO.setScale(2);
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new GlobalExceptionHandler.ValidationException(message);
        }
        String v = value.trim();
        return v.length() > 1000 ? v.substring(0, 1000) : v;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
