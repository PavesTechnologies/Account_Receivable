package com.AccountReceivableManagement.service_Imple.payment;

import com.AccountReceivableManagement.config.properties.ImapProperties;
import com.AccountReceivableManagement.config.properties.PaymentProperties;
import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.incoming_email.PaymentConfirmation;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.payment.Payment;
import com.AccountReceivableManagement.entity.payment.PaymentAllocation;
import com.AccountReceivableManagement.entity.payment.PaymentDocument;
import com.AccountReceivableManagement.entity.payment.PaymentEvent;
import com.AccountReceivableManagement.entity.payment.PaymentReversal;
import com.AccountReceivableManagement.entity.receivable.Receivable;
import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentEventType;
import com.AccountReceivableManagement.entity_enums.payment.PaymentReversalStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.incoming_email.PaymentConfirmationRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.payment.PaymentAllocationRepository;
import com.AccountReceivableManagement.repo.payment.PaymentDocumentRepository;
import com.AccountReceivableManagement.repo.payment.PaymentEventRepository;
import com.AccountReceivableManagement.repo.payment.PaymentRepository;
import com.AccountReceivableManagement.repo.payment.PaymentReversalRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.CurrencyMasterRepository;
import com.AccountReceivableManagement.repo.receivable.ReceivableRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.incoming_email.AttachmentInspector;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailService;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailViews;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Payment Tracking: Finance verification of client payment confirmations, payment recording, approval (where
 * configured), posting, allocation to invoices, unallocation, reversal and invoice balances.
 * <p>
 * Financial rules enforced here:
 * <ul>
 *   <li>A client confirmation or receipt never changes a balance; only a POSTED payment's ACTIVE allocations do.</li>
 *   <li>Outstanding balance = invoice amount - ACTIVE allocations of POSTED payments; it is recomputed from those rows
 *       after every change (never adjusted incrementally) and can never go below zero.</li>
 *   <li>An allocation never exceeds the payment's unapplied amount nor the invoice's outstanding balance; any excess
 *       stays on the payment as unapplied (on-account) cash.</li>
 *   <li>Concurrency: the payment row and the affected receivable rows are locked (PESSIMISTIC_WRITE, receivables in id
 *       order) for every allocation, unallocation and reversal, and all checks run under those locks - two users
 *       cannot consume the same payment amount or the same outstanding balance.</li>
 *   <li>Nothing financial is deleted: rejected/reversed payments and unallocated/reversed allocations stay as history,
 *       with every action in {@code payment_event}.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final PaymentAllocationRepository allocationRepository;
    private final PaymentReversalRepository reversalRepository;
    private final PaymentEventRepository eventRepository;
    private final PaymentDocumentRepository documentRepository;
    private final ReceivableRepository receivableRepository;
    private final PaymentConfirmationRepository confirmationRepository;
    private final InvoiceRepository invoiceRepository;
    private final ClientRepository clientRepository;
    private final CurrencyMasterRepository currencyMasterRepository;
    private final FinancialActionAuthorizer authorizer;
    private final PaymentProperties paymentProperties;
    private final ImapProperties imapProperties;
    private final IncomingEmailViews incomingEmailViews;

    /**
     * Customer TDS settlement (GST/TDS compliance). Setter-injected and optional, so every existing construction of
     * this service keeps working: without it, allocation lines carrying TDS are refused and nothing else changes.
     * Balances always include ACTIVE TDS (read through {@link PaymentAllocationRepository#sumActiveTdsByReceivable}).
     */
    private com.AccountReceivableManagement.service_Imple.tax_compliance.TdsSettlementService tdsSettlement;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTdsSettlement(com.AccountReceivableManagement.service_Imple.tax_compliance.TdsSettlementService tdsSettlement) {
        this.tdsSettlement = tdsSettlement;
    }

    // ================================================================ confirmation review

    /**
     * Records Finance's positive verification of a client confirmation: the values entered are the ones checked
     * against the bank credit. Creates the payment (DRAFT) and marks the confirmation VERIFIED, atomically.
     */
    @Transactional
    public PaymentDtos.PaymentDetail verifyConfirmation(UUID confirmationId, PaymentDtos.VerifyConfirmationRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        PaymentConfirmation confirmation = confirmationRepository.findByIdForUpdate(confirmationId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment confirmation not found."));
        if (confirmation.getStatus() != PaymentConfirmationStatus.PENDING_VERIFICATION) {
            throw new GlobalExceptionHandler.ValidationException(
                    "This payment confirmation was already " + confirmation.getStatus() + ".");
        }
        UUID clientId = confirmation.getClientId() != null ? confirmation.getClientId()
                : invoiceRepository.findById(confirmation.getInvoiceId()).map(Invoice::getClientId).orElse(null);
        if (clientId == null) {
            throw new GlobalExceptionHandler.ValidationException("The confirmation's invoice has no client.");
        }

        Payment payment = buildPayment(clientId, request.amount(), request.currencyCode(), request.paymentDate(),
                request.valueDate(), request.paymentMethod(), request.bankAccountReference(),
                request.transactionReference(), request.payerName(), request.payerDetails(), request.remarks(), null,
                actor);
        payment.setPaymentConfirmationId(confirmationId);
        payment.setConfirmationKey(confirmationId);
        payment.setVerificationRemarks(trim(request.remarks(), 2000));
        payment = saveNew(payment);

        confirmation.setStatus(PaymentConfirmationStatus.VERIFIED);
        confirmation.setPaymentId(payment.getPaymentId());
        confirmation.setVerifiedBy(actor.label());
        confirmation.setVerifiedByUserId(actor.userId());
        confirmation.setVerifiedAt(LocalDateTime.now());
        confirmation.setVerificationRemarks(trim(request.remarks(), 2000));
        confirmation.setRejectionReason(null);
        confirmationRepository.save(confirmation);

        event(payment, PaymentEventType.CREATED, null, PaymentStatus.DRAFT, payment.getAmount(), null,
                "Recorded from client payment confirmation (verified against the bank credit)"
                        + note(request.remarks()), actor);
        return detail(payment.getPaymentId());
    }

    /** Rejects a client confirmation that could not be matched to a bank credit. No payment is created. */
    @Transactional
    public void rejectConfirmation(UUID confirmationId, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        PaymentConfirmation confirmation = confirmationRepository.findByIdForUpdate(confirmationId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment confirmation not found."));
        if (confirmation.getStatus() != PaymentConfirmationStatus.PENDING_VERIFICATION) {
            throw new GlobalExceptionHandler.ValidationException(
                    "This payment confirmation was already " + confirmation.getStatus() + ".");
        }
        confirmation.setStatus(PaymentConfirmationStatus.REJECTED);
        confirmation.setRejectionReason(requireText(reason, "A rejection reason is required.", 2000));
        confirmation.setRejectedBy(actor.label());
        confirmation.setRejectedAt(LocalDateTime.now());
        confirmationRepository.save(confirmation);
        log.info("[Payment] confirmation {} rejected by user {}", confirmationId, actor.userId());
    }

    // ================================================================ recording

    /** A payment recorded directly by Finance (no client confirmation). Idempotent on {@code idempotencyKey}. */
    @Transactional
    public PaymentDtos.PaymentDetail create(PaymentDtos.PaymentRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        String key = blankToNull(request.idempotencyKey());
        if (key != null) {
            var existing = paymentRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                return detail(existing.get().getPaymentId());
            }
        }
        Payment payment = saveNew(buildPayment(request.clientId(), request.amount(), request.currencyCode(),
                request.paymentDate(), request.valueDate(), request.paymentMethod(), request.bankAccountReference(),
                request.transactionReference(), request.payerName(), request.payerDetails(), request.remarks(), key,
                actor));
        event(payment, PaymentEventType.CREATED, null, PaymentStatus.DRAFT, payment.getAmount(), null,
                "Recorded manually (verified against the bank credit)" + note(request.remarks()), actor);
        return detail(payment.getPaymentId());
    }

    /** Corrects a DRAFT payment. Posted payments are never edited (they are reversed instead). */
    @Transactional
    public PaymentDtos.PaymentDetail updateDraft(UUID paymentId, PaymentDtos.PaymentRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        Payment payment = lock(paymentId);
        if (payment.getStatus() != PaymentStatus.DRAFT) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only a DRAFT payment can be changed (current: " + payment.getStatus() + ").");
        }
        if (payment.getPaymentConfirmationId() != null && !payment.getClientId().equals(request.clientId())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The client of a payment recorded from a client confirmation cannot be changed.");
        }
        Payment updated = buildPayment(request.clientId(), request.amount(), request.currencyCode(),
                request.paymentDate(), request.valueDate(), request.paymentMethod(), request.bankAccountReference(),
                request.transactionReference(), request.payerName(), request.payerDetails(), request.remarks(), null,
                actor);
        if (updated.getReferenceKey() != null && !updated.getReferenceKey().equals(payment.getReferenceKey())
                && paymentRepository.existsByReferenceKey(updated.getReferenceKey())) {
            throw duplicateReference(updated.getTransactionReference());
        }
        payment.setClientId(updated.getClientId());
        payment.setClientName(updated.getClientName());
        payment.setAmount(updated.getAmount());
        payment.setCurrencyCode(updated.getCurrencyCode());
        payment.setPaymentDate(updated.getPaymentDate());
        payment.setValueDate(updated.getValueDate());
        payment.setPaymentMethod(updated.getPaymentMethod());
        payment.setBankAccountReference(updated.getBankAccountReference());
        payment.setTransactionReference(updated.getTransactionReference());
        payment.setReferenceKey(updated.getReferenceKey());
        payment.setPayerName(updated.getPayerName());
        payment.setPayerDetails(updated.getPayerDetails());
        payment.setRemarks(updated.getRemarks());
        flushUnique(payment);
        event(payment, PaymentEventType.UPDATED, PaymentStatus.DRAFT, PaymentStatus.DRAFT, payment.getAmount(), null,
                "Draft details corrected" + note(request.remarks()), actor);
        return detail(paymentId);
    }

    // ================================================================ approval (where configured)

    @Transactional
    public PaymentDtos.PaymentDetail submit(UUID paymentId) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        if (!paymentProperties.isApprovalRequired()) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Payment approval is not configured (ar.payments.approval-required=false); post the payment directly.");
        }
        Payment payment = lock(paymentId);
        requireStatus(payment, PaymentStatus.DRAFT);
        payment.setStatus(PaymentStatus.PENDING_APPROVAL);
        payment.setSubmittedAt(LocalDateTime.now());
        paymentRepository.save(payment);
        event(payment, PaymentEventType.SUBMITTED, PaymentStatus.DRAFT, PaymentStatus.PENDING_APPROVAL, null, null,
                "Submitted for Finance Manager approval", actor);
        return detail(paymentId);
    }

    @Transactional
    public PaymentDtos.PaymentDetail approve(UUID paymentId, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.PAYMENT_APPROVAL);
        Payment payment = lock(paymentId);
        requireStatus(payment, PaymentStatus.PENDING_APPROVAL);
        authorizer.requireDifferentFromMaker(payment.getCreatedByUserId(), approver, "payment");
        authorizer.requireDifferentFromMaker(payment.getVerifiedByUserId(), approver, "payment");
        payment.setStatus(PaymentStatus.APPROVED);
        payment.setApprovedBy(approver.label());
        payment.setApprovedByUserId(approver.userId());
        payment.setApprovedAt(LocalDateTime.now());
        payment.setApprovalComment(trim(comment, 1000));
        paymentRepository.save(payment);
        event(payment, PaymentEventType.APPROVED, PaymentStatus.PENDING_APPROVAL, PaymentStatus.APPROVED, null, null,
                blankToNull(comment), approver);
        return detail(paymentId);
    }

    /**
     * Rejects a payment that is not posted: a DRAFT by its recorder (discard), or one awaiting/after approval by a
     * Finance Manager. Its transaction reference and confirmation become free for a corrected entry; a rejected
     * confirmation-based payment returns its confirmation to PENDING_VERIFICATION.
     */
    @Transactional
    public PaymentDtos.PaymentDetail reject(UUID paymentId, String reason) {
        Payment payment = lock(paymentId);
        Actor actor = payment.getStatus() == PaymentStatus.DRAFT
                ? authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING)
                : authorizer.requirePermission(FinancialAction.PAYMENT_APPROVAL);
        if (payment.getStatus() != PaymentStatus.DRAFT && payment.getStatus() != PaymentStatus.PENDING_APPROVAL
                && payment.getStatus() != PaymentStatus.APPROVED) {
            throw new GlobalExceptionHandler.ValidationException("A " + payment.getStatus()
                    + " payment cannot be rejected" + (payment.getStatus() == PaymentStatus.POSTED ? "; reverse it instead." : "."));
        }
        PaymentStatus from = payment.getStatus();
        payment.setStatus(PaymentStatus.REJECTED);
        payment.setRejectedBy(actor.label());
        payment.setRejectedAt(LocalDateTime.now());
        payment.setRejectionReason(requireText(reason, "A rejection reason is required.", 1000));
        payment.setReferenceKey(null);
        payment.setConfirmationKey(null);
        paymentRepository.save(payment);
        if (payment.getPaymentConfirmationId() != null) {
            confirmationRepository.findByIdForUpdate(payment.getPaymentConfirmationId()).ifPresent(c -> {
                if (payment.getPaymentId().equals(c.getPaymentId())) {
                    c.setStatus(PaymentConfirmationStatus.PENDING_VERIFICATION);
                    c.setPaymentId(null);
                    confirmationRepository.save(c);
                }
            });
        }
        event(payment, PaymentEventType.REJECTED, from, PaymentStatus.REJECTED, null, null, payment.getRejectionReason(), actor);
        return detail(paymentId);
    }

    // ================================================================ posting and allocation

    /**
     * Posts the payment (it then counts as received money) and optionally allocates it, in one transaction.
     * Idempotent: posting an already POSTED payment changes nothing.
     */
    @Transactional
    public PaymentDtos.PaymentDetail post(UUID paymentId, PaymentDtos.PostRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        Payment payment = lock(paymentId);
        if (payment.getStatus() == PaymentStatus.POSTED) {
            return detail(paymentId);
        }
        boolean approvalRequired = paymentProperties.isApprovalRequired();
        boolean postable = approvalRequired ? payment.getStatus() == PaymentStatus.APPROVED
                : payment.getStatus() == PaymentStatus.DRAFT || payment.getStatus() == PaymentStatus.APPROVED;
        if (!postable) {
            throw new GlobalExceptionHandler.ValidationException(approvalRequired && payment.getStatus() == PaymentStatus.DRAFT
                    ? "This payment must be approved by a Finance Manager before it can be posted."
                    : "A " + payment.getStatus() + " payment cannot be posted.");
        }
        PaymentStatus from = payment.getStatus();
        payment.setStatus(PaymentStatus.POSTED);
        payment.setPostedBy(actor.label());
        payment.setPostedByUserId(actor.userId());
        payment.setPostedAt(LocalDateTime.now());
        paymentRepository.save(payment);
        event(payment, PaymentEventType.POSTED, from, PaymentStatus.POSTED, payment.getAmount(), null, null, actor);

        if (request != null && request.allocations() != null && !request.allocations().isEmpty()) {
            applyAllocations(payment, request.allocations(), blankToNull(request.idempotencyKey()), actor);
        }
        return detail(paymentId);
    }

    /** Allocates (part of) a posted payment's unapplied amount to invoices of the same client. */
    @Transactional
    public PaymentDtos.PaymentDetail allocate(UUID paymentId, PaymentDtos.AllocateRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        Payment payment = lock(paymentId);
        if (payment.getStatus() != PaymentStatus.POSTED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only a POSTED payment can be allocated (current: " + payment.getStatus() + ").");
        }
        applyAllocations(payment, request.allocations(), blankToNull(request.idempotencyKey()), actor);
        return detail(paymentId);
    }

    /** Takes an allocation back: the amount returns to the payment's unapplied cash and to the invoice's balance. */
    @Transactional
    public PaymentDtos.PaymentDetail unallocate(UUID paymentId, UUID allocationId, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        String why = requireText(reason, "A reason is required to unallocate.", 1000);
        Payment payment = lock(paymentId);
        if (payment.getStatus() != PaymentStatus.POSTED) {
            throw new GlobalExceptionHandler.ValidationException("Only allocations of a POSTED payment can be undone.");
        }
        PaymentAllocation allocation = allocationRepository.findById(allocationId)
                .filter(a -> a.getPaymentId().equals(paymentId))
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Allocation not found."));
        if (allocation.getStatus() != PaymentAllocationStatus.ACTIVE) {
            throw new GlobalExceptionHandler.ValidationException("This allocation is already " + allocation.getStatus() + ".");
        }
        List<Receivable> locked = receivableRepository.lockByIds(List.of(allocation.getReceivableId()));
        allocation.setStatus(PaymentAllocationStatus.UNALLOCATED);
        allocation.setUnallocatedBy(actor.label());
        allocation.setUnallocatedAt(LocalDateTime.now());
        allocation.setUnallocationReason(why);
        allocationRepository.saveAndFlush(allocation);
        // TDS recorded together with this cash allocation is undone with it (same receivable, already locked).
        if (tdsSettlement != null) {
            for (var deduction : tdsSettlement.activeForAllocation(allocationId)) {
                tdsSettlement.reverseLocked(deduction, "Allocation undone: " + why, actor);
                event(payment, PaymentEventType.TDS_REVERSED, PaymentStatus.POSTED, PaymentStatus.POSTED,
                        deduction.getDeductedAmount(), deduction.getInvoiceId(), "TDS reversed with its allocation: " + why,
                        actor);
            }
        }
        locked.forEach(this::recompute);
        event(payment, PaymentEventType.UNALLOCATED, PaymentStatus.POSTED, PaymentStatus.POSTED, allocation.getAmount(),
                allocation.getInvoiceId(), why, actor);
        return detail(paymentId);
    }

    private void applyAllocations(Payment payment, List<PaymentDtos.AllocationLine> lines, String idempotencyKey,
                                  Actor actor) {
        if (idempotencyKey != null
                && !allocationRepository.findByPaymentIdAndIdempotencyKey(payment.getPaymentId(), idempotencyKey).isEmpty()) {
            return; // the same request was already applied
        }
        Map<UUID, BigDecimal> requested = new LinkedHashMap<>();
        Map<UUID, com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos.TdsLine> tdsLines = new LinkedHashMap<>();
        for (PaymentDtos.AllocationLine line : lines) {
            if (line.invoiceId() == null) {
                throw new GlobalExceptionHandler.ValidationException("Every allocation needs an invoice.");
            }
            BigDecimal amount;
            if (line.tds() == null) {
                amount = money(line.amount(), "Allocation amount");
            } else {
                if (tdsSettlement == null) {
                    throw new GlobalExceptionHandler.ValidationException("TDS settlement is not available.");
                }
                amount = moneyOrZero(line.amount(), "Allocation amount");
                tdsLines.put(line.invoiceId(), line.tds());
            }
            if (requested.put(line.invoiceId(), amount) != null) {
                throw new GlobalExceptionHandler.ValidationException("An invoice may appear only once per allocation request.");
            }
        }
        if (idempotencyKey != null && tdsSettlement != null && !tdsLines.isEmpty()
                && tdsSettlement.alreadyRecorded(tdsKey(idempotencyKey, tdsLines.keySet().iterator().next()))) {
            return; // the same request (TDS part) was already applied
        }

        // All checks below run under the payment lock (taken by the caller) and these receivable locks.
        List<Receivable> receivables = receivableRepository.lockByInvoiceIds(requested.keySet());
        Map<UUID, Receivable> byInvoice = new LinkedHashMap<>();
        for (Receivable r : receivables) {
            byInvoice.put(r.getInvoice().getInvoiceId(), r);
        }

        BigDecimal unapplied = payment.getAmount().subtract(allocationRepository.sumActiveByPayment(payment.getPaymentId()));
        BigDecimal total = requested.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(unapplied) > 0) {
            throw new GlobalExceptionHandler.ValidationException("The allocations total " + total
                    + " but only " + unapplied + " " + payment.getCurrencyCode() + " of this payment is unapplied.");
        }

        for (Map.Entry<UUID, BigDecimal> entry : requested.entrySet()) {
            Receivable receivable = byInvoice.get(entry.getKey());
            if (receivable == null) {
                throw new GlobalExceptionHandler.ValidationException("Invoice " + entry.getKey()
                        + " has no receivable: only invoices sent to the client can receive payments.");
            }
            if (!receivable.getClientId().equals(payment.getClientId())) {
                throw new GlobalExceptionHandler.ValidationException("Invoice " + receivable.getInvoiceNumber()
                        + " belongs to another client than the payment.");
            }
            if (receivable.getCurrencyCode() == null
                    || !receivable.getCurrencyCode().equalsIgnoreCase(payment.getCurrencyCode())) {
                throw new GlobalExceptionHandler.ValidationException("Invoice " + receivable.getInvoiceNumber()
                        + " is in " + receivable.getCurrencyCode() + "; the payment is in " + payment.getCurrencyCode() + ".");
            }
            BigDecimal outstanding = outstandingOf(receivable);
            if (outstanding.signum() <= 0) {
                throw new GlobalExceptionHandler.ValidationException("Invoice " + receivable.getInvoiceNumber()
                        + " is already fully paid.");
            }
            BigDecimal tds = tdsLines.containsKey(entry.getKey()) && tdsLines.get(entry.getKey()).tdsAmount() != null
                    ? tdsLines.get(entry.getKey()).tdsAmount() : BigDecimal.ZERO;
            if (entry.getValue().add(tds).compareTo(outstanding) > 0) {
                throw new GlobalExceptionHandler.ValidationException("Allocation " + entry.getValue()
                        + (tds.signum() > 0 ? " + TDS " + tds : "") + " to invoice "
                        + receivable.getInvoiceNumber() + " exceeds its outstanding balance " + outstanding
                        + "; the excess stays unapplied on the payment.");
            }
        }

        LocalDateTime now = LocalDateTime.now();
        Map<UUID, UUID> allocationIds = new LinkedHashMap<>();
        for (Map.Entry<UUID, BigDecimal> entry : requested.entrySet()) {
            if (entry.getValue().signum() == 0) {
                continue; // TDS-only line: no cash applied
            }
            Receivable receivable = byInvoice.get(entry.getKey());
            PaymentAllocation saved = allocationRepository.save(PaymentAllocation.builder()
                    .paymentId(payment.getPaymentId())
                    .invoiceId(entry.getKey())
                    .receivableId(receivable.getReceivableId())
                    .invoiceNumber(receivable.getInvoiceNumber())
                    .amount(entry.getValue())
                    .status(PaymentAllocationStatus.ACTIVE)
                    .idempotencyKey(idempotencyKey)
                    .allocatedBy(actor.label())
                    .allocatedByUserId(actor.userId())
                    .allocatedAt(now)
                    .build());
            allocationIds.put(entry.getKey(), saved.getPaymentAllocationId());
        }
        try {
            allocationRepository.flush();
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException("This allocation request was already applied.");
        }
        // TDS recorded in the same transaction, under the same payment and receivable locks.
        for (Map.Entry<UUID, com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos.TdsLine> entry
                : tdsLines.entrySet()) {
            var deduction = tdsSettlement.recordLocked(byInvoice.get(entry.getKey()), payment,
                    allocationIds.get(entry.getKey()), entry.getValue(), tdsKey(idempotencyKey, entry.getKey()), actor);
            event(payment, PaymentEventType.TDS_RECORDED, PaymentStatus.POSTED, PaymentStatus.POSTED,
                    deduction.getDeductedAmount(), entry.getKey(), "Customer TDS u/s " + deduction.getSectionCode()
                            + " settled on invoice " + deduction.getInvoiceNumber(), actor);
        }
        for (Map.Entry<UUID, BigDecimal> entry : requested.entrySet()) {
            recompute(byInvoice.get(entry.getKey()));
            if (entry.getValue().signum() > 0) {
                event(payment, PaymentEventType.ALLOCATED, PaymentStatus.POSTED, PaymentStatus.POSTED, entry.getValue(),
                        entry.getKey(), "Allocated to invoice " + byInvoice.get(entry.getKey()).getInvoiceNumber(), actor);
            }
        }
    }

    /**
     * The receivable's current outstanding balance, computed from its settlement rows (the rule of
     * {@link #recompute}): invoice total + approved debit notes - posted cash - active TDS - approved credit notes and
     * write-offs. Call under the receivable lock when the result guards a write.
     */
    public BigDecimal outstandingOf(Receivable receivable) {
        UUID id = receivable.getReceivableId();
        return receivable.getInvoiceAmount()
                .add(nz(allocationRepository.sumApprovedDebitNotesByReceivable(id)))
                .subtract(nz(allocationRepository.sumPostedByReceivable(id)))
                .subtract(nz(allocationRepository.sumActiveTdsByReceivable(id)))
                .subtract(nz(allocationRepository.sumApprovedReductionsByReceivable(id)));
    }

    private static String tdsKey(String idempotencyKey, UUID invoiceId) {
        return idempotencyKey == null ? null : idempotencyKey + ":" + invoiceId;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /**
     * Recomputes a (locked) receivable from its settlement: ACTIVE allocations of POSTED payments plus ACTIVE customer
     * TDS deductions - outstanding balance and payment status. A negative result is impossible by the checks above;
     * if it ever occurred the transaction is refused.
     */
    public void recompute(Receivable receivable) {
        UUID id = receivable.getReceivableId();
        // Settled = posted cash + active TDS + approved credit notes / write-offs; owed = invoice + approved debit notes.
        BigDecimal paid = nz(allocationRepository.sumPostedByReceivable(id))
                .add(nz(allocationRepository.sumActiveTdsByReceivable(id)))
                .add(nz(allocationRepository.sumApprovedReductionsByReceivable(id)));
        BigDecimal outstanding = receivable.getInvoiceAmount()
                .add(nz(allocationRepository.sumApprovedDebitNotesByReceivable(id))).subtract(paid);
        if (outstanding.signum() < 0) {
            throw new GlobalExceptionHandler.ValidationException("Invoice " + receivable.getInvoiceNumber()
                    + " would be over-allocated by " + outstanding.negate() + "; nothing was changed.");
        }
        receivable.setOutstandingBalance(outstanding);
        receivable.setStatus(paid.signum() == 0 ? ReceivableStatus.OUTSTANDING
                : outstanding.signum() == 0 ? ReceivableStatus.SETTLED : ReceivableStatus.PARTIALLY_PAID);
        receivableRepository.save(receivable);
    }

    // ================================================================ reversal

    /** Reverses a posted payment (returned, bounced or recorded in error) - immediately, or after approval if configured. */
    @Transactional
    public PaymentDtos.PaymentDetail requestReversal(UUID paymentId, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_REVERSAL);
        String why = requireText(reason, "A reversal reason is required.", 1000);
        Payment payment = lock(paymentId);
        if (payment.getStatus() != PaymentStatus.POSTED) {
            throw new GlobalExceptionHandler.ValidationException(payment.getStatus() == PaymentStatus.REVERSED
                    ? "This payment is already reversed." : "Only a POSTED payment can be reversed.");
        }
        if (reversalRepository.findByPaymentIdAndStatus(paymentId, PaymentReversalStatus.PENDING_APPROVAL).isPresent()) {
            throw new GlobalExceptionHandler.ValidationException("A reversal of this payment is already awaiting approval.");
        }
        PaymentReversal reversal;
        try {
            reversal = reversalRepository.saveAndFlush(PaymentReversal.builder()
                    .paymentId(paymentId)
                    .activeKey(paymentId)
                    .reason(why)
                    .status(PaymentReversalStatus.PENDING_APPROVAL)
                    .requestedBy(actor.label())
                    .requestedByUserId(actor.userId())
                    .requestedAt(LocalDateTime.now())
                    .build());
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException("This payment already has a reversal.");
        }
        event(payment, PaymentEventType.REVERSAL_REQUESTED, PaymentStatus.POSTED, PaymentStatus.POSTED, null, null, why, actor);
        if (!paymentProperties.isReversalApprovalRequired()) {
            executeReversal(payment, reversal, actor, null);
        }
        return detail(paymentId);
    }

    @Transactional
    public PaymentDtos.PaymentDetail approveReversal(UUID paymentId, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.PAYMENT_APPROVAL);
        Payment payment = lock(paymentId);
        PaymentReversal reversal = reversalRepository.findByPaymentIdAndStatus(paymentId, PaymentReversalStatus.PENDING_APPROVAL)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("No reversal of this payment is awaiting approval."));
        authorizer.requireDifferentFromMaker(reversal.getRequestedByUserId(), approver, "payment reversal");
        executeReversal(payment, reversal, approver, comment);
        return detail(paymentId);
    }

    @Transactional
    public PaymentDtos.PaymentDetail rejectReversal(UUID paymentId, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.PAYMENT_APPROVAL);
        Payment payment = lock(paymentId);
        PaymentReversal reversal = reversalRepository.findByPaymentIdAndStatus(paymentId, PaymentReversalStatus.PENDING_APPROVAL)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("No reversal of this payment is awaiting approval."));
        String why = requireText(reason, "A reason is required to reject a reversal.", 1000);
        reversal.setStatus(PaymentReversalStatus.REJECTED);
        reversal.setActiveKey(null);
        reversal.setDecidedBy(approver.label());
        reversal.setDecidedByUserId(approver.userId());
        reversal.setDecidedAt(LocalDateTime.now());
        reversal.setDecisionComment(why);
        reversalRepository.save(reversal);
        event(payment, PaymentEventType.REVERSAL_REJECTED, PaymentStatus.POSTED, PaymentStatus.POSTED, null, null, why, approver);
        return detail(paymentId);
    }

    /** Under the payment lock: releases every ACTIVE allocation (kept as REVERSED), recomputes the invoices. */
    private void executeReversal(Payment payment, PaymentReversal reversal, Actor actor, String comment) {
        List<PaymentAllocation> active = allocationRepository.findByPaymentIdAndStatus(payment.getPaymentId(),
                PaymentAllocationStatus.ACTIVE);
        Set<UUID> receivableIds = new HashSet<>();
        active.forEach(a -> receivableIds.add(a.getReceivableId()));
        // Customer TDS recorded with this payment is part of the same settlement and is reversed with it.
        List<com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction> tds = tdsSettlement == null
                ? List.of() : tdsSettlement.activeForPayment(payment.getPaymentId());
        tds.forEach(t -> receivableIds.add(t.getReceivableId()));
        List<Receivable> locked = receivableIds.isEmpty() ? List.of() : receivableRepository.lockByIds(receivableIds);
        for (var deduction : tds) {
            tdsSettlement.reverseLocked(deduction, "Payment reversed: " + reversal.getReason(), actor);
            event(payment, PaymentEventType.TDS_REVERSED, PaymentStatus.POSTED, PaymentStatus.POSTED,
                    deduction.getDeductedAmount(), deduction.getInvoiceId(), "TDS reversed with the payment", actor);
        }

        BigDecimal released = BigDecimal.ZERO;
        for (PaymentAllocation allocation : active) {
            allocation.setStatus(PaymentAllocationStatus.REVERSED);
            allocation.setPaymentReversalId(reversal.getPaymentReversalId());
            allocation.setUnallocatedBy(actor.label());
            allocation.setUnallocatedAt(LocalDateTime.now());
            allocation.setUnallocationReason("Payment reversed: " + reversal.getReason());
            allocationRepository.save(allocation);
            released = released.add(allocation.getAmount());
        }
        payment.setStatus(PaymentStatus.REVERSED);
        payment.setReversedAt(LocalDateTime.now());
        payment.setReferenceKey(null);
        paymentRepository.saveAndFlush(payment);
        locked.forEach(this::recompute);

        reversal.setStatus(PaymentReversalStatus.COMPLETED);
        reversal.setReversedAllocationAmount(released);
        reversal.setCompletedAt(LocalDateTime.now());
        // Who made it take effect: the requester (no approval configured) or the approving Finance Manager.
        reversal.setDecidedBy(actor.label());
        reversal.setDecidedByUserId(actor.userId());
        reversal.setDecidedAt(LocalDateTime.now());
        reversal.setDecisionComment(trim(comment, 1000));
        reversalRepository.save(reversal);
        event(payment, PaymentEventType.REVERSED, PaymentStatus.POSTED, PaymentStatus.REVERSED, released, null,
                "Reversed: " + reversal.getReason() + "; " + active.size() + " allocation(s) released", actor);
        log.info("[Payment] payment {} reversed by user {}; released {} on {} invoice(s)",
                payment.getPaymentId(), actor.userId(), released, receivableIds.size());
    }

    // ================================================================ documents

    @Transactional
    public PaymentDtos.PaymentDetail addDocument(UUID paymentId, MultipartFile file) {
        Actor actor = authorizer.requirePermission(FinancialAction.PAYMENT_RECORDING);
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment not found."));
        if (file == null || file.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("Select a file to upload.");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException ex) {
            throw new GlobalExceptionHandler.ValidationException("The file could not be read.");
        }
        String name = AttachmentInspector.sanitize(file.getOriginalFilename());
        AttachmentInspector.Verdict verdict = AttachmentInspector.inspect(name, content, imapProperties.getMaxAttachmentBytes());
        if (!verdict.accepted()) {
            throw new GlobalExceptionHandler.ValidationException(verdict.rejectionReason());
        }
        documentRepository.save(PaymentDocument.builder()
                .paymentId(paymentId)
                .originalFileName(name)
                .storedFileName(AttachmentInspector.storedName(verdict.contentType()))
                .contentType(verdict.contentType())
                .sizeBytes((long) content.length)
                .checksumSha256(AttachmentInspector.sha256(content))
                .content(content)
                .uploadedBy(actor.label())
                .uploadedByUserId(actor.userId())
                .build());
        event(payment, PaymentEventType.DOCUMENT_ADDED, payment.getStatus(), payment.getStatus(), null, null,
                "Supporting document " + name, actor);
        return detail(paymentId);
    }

    @Transactional(readOnly = true)
    public IncomingEmailService.StoredFile downloadDocument(UUID paymentId, UUID documentId) {
        PaymentDocument d = documentRepository.findByPaymentDocumentIdAndPaymentId(documentId, paymentId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Document not found."));
        log.info("[Payment] document {} of payment {} downloaded by user {}", documentId, paymentId,
                authorizer.currentActor().userId());
        return new IncomingEmailService.StoredFile(d.getOriginalFileName(), d.getContentType(), d.getContent());
    }

    // ================================================================ read

    @Transactional(readOnly = true)
    public List<PaymentDtos.PaymentSummary> list(PaymentStatus status, UUID clientId, int limit) {
        return list(status, clientId, null, limit);
    }

    /**
     * Payments, newest first. {@code applicationState} (UNAPPLIED, PARTIALLY_APPLIED, FULLY_APPLIED) only exists for
     * POSTED payments, so it implies status POSTED; the limit applies after the filter.
     */
    @Transactional(readOnly = true)
    public List<PaymentDtos.PaymentSummary> list(PaymentStatus status, UUID clientId,
                                                 PaymentDtos.ApplicationState applicationState, int limit) {
        int max = Math.max(1, Math.min(limit, 200));
        if (applicationState == null) {
            return paymentRepository.search(status, clientId, PageRequest.of(0, max)).stream().map(this::summary).toList();
        }
        if (status != null && status != PaymentStatus.POSTED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "applicationState applies to POSTED payments only; omit status or use status=POSTED.");
        }
        List<UUID> ids = postedApplication(clientId).stream()
                .filter(r -> r.state() == applicationState)
                .sorted(java.util.Comparator.comparing(PostedApplication::paymentDate)
                        .thenComparing(PostedApplication::createdAt, java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))
                        .reversed())
                .limit(max).map(PostedApplication::paymentId).toList();
        return summaries(ids);
    }

    /** A client's posted payments that still have unapplied (on-account) cash. */
    @Transactional(readOnly = true)
    public List<PaymentDtos.PaymentSummary> unapplied(UUID clientId) {
        return paymentRepository.findByClientIdAndStatusOrderByPaymentDateAsc(clientId, PaymentStatus.POSTED).stream()
                .map(this::summary)
                .filter(s -> s.unappliedAmount().signum() > 0)
                .toList();
    }

    /**
     * Posted payments with unapplied cash - of one client, or of every client when {@code clientId} is null - oldest
     * payment first, one page, with totals per currency over all matching payments. Same unapplied rule as
     * {@link #unapplied}: amount minus ACTIVE allocations.
     */
    @Transactional(readOnly = true)
    public PaymentDtos.UnappliedPayments unappliedPayments(UUID clientId, int page, int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new GlobalExceptionHandler.ValidationException("page must be >= 0 and size between 1 and 200.");
        }
        List<PostedApplication> open = postedApplication(clientId).stream()
                .filter(r -> r.unapplied().signum() > 0)
                .sorted(java.util.Comparator.comparing(PostedApplication::paymentDate)
                        .thenComparing(PostedApplication::createdAt, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                        .thenComparing(PostedApplication::paymentId))
                .toList();
        Map<String, BigDecimal> amounts = new java.util.TreeMap<>();
        Map<String, Long> counts = new java.util.TreeMap<>();
        for (PostedApplication r : open) {
            amounts.merge(r.currency(), r.unapplied(), BigDecimal::add);
            counts.merge(r.currency(), 1L, Long::sum);
        }
        int from = (int) Math.min((long) page * size, open.size());
        int to = Math.min(from + size, open.size());
        List<PaymentDtos.PaymentSummary> content = summaries(open.subList(from, to).stream()
                .map(PostedApplication::paymentId).toList());
        return new PaymentDtos.UnappliedPayments(
                com.AccountReceivableManagement.dto.centralizeddto.PagedResponse.of(
                        new org.springframework.data.domain.PageImpl<>(content, PageRequest.of(page, size), open.size()),
                        content),
                amounts.entrySet().stream().map(e -> new PaymentDtos.UnappliedCurrencyTotal(e.getKey(),
                        counts.get(e.getKey()), e.getValue())).toList());
    }

    /** A POSTED payment with its ACTIVE allocations (one grouped query for any number of payments). */
    private record PostedApplication(UUID paymentId, String currency, BigDecimal amount, BigDecimal allocated,
                                     LocalDate paymentDate, LocalDateTime createdAt) {
        BigDecimal unapplied() {
            return amount.subtract(allocated);
        }

        PaymentDtos.ApplicationState state() {
            return allocated.signum() == 0 ? PaymentDtos.ApplicationState.UNAPPLIED
                    : unapplied().signum() == 0 ? PaymentDtos.ApplicationState.FULLY_APPLIED
                    : PaymentDtos.ApplicationState.PARTIALLY_APPLIED;
        }
    }

    private List<PostedApplication> postedApplication(UUID clientId) {
        return paymentRepository.postedWithActiveAllocations(clientId).stream()
                .map(r -> new PostedApplication((UUID) r[0], (String) r[1], (BigDecimal) r[2], (BigDecimal) r[3],
                        (LocalDate) r[4], (LocalDateTime) r[5]))
                .toList();
    }

    /** Summaries of the given payments, in the given order. */
    private List<PaymentDtos.PaymentSummary> summaries(List<UUID> ids) {
        Map<UUID, Payment> byId = new java.util.HashMap<>();
        paymentRepository.findAllById(ids).forEach(p -> byId.put(p.getPaymentId(), p));
        return ids.stream().map(byId::get).filter(java.util.Objects::nonNull).map(this::summary).toList();
    }

    @Transactional(readOnly = true)
    public PaymentDtos.PaymentDetail detail(UUID paymentId) {
        Payment p = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment not found."));
        UUID emailId = p.getPaymentConfirmationId() == null ? null
                : confirmationRepository.findById(p.getPaymentConfirmationId())
                .map(PaymentConfirmation::getIncomingEmailId).orElse(null);
        List<IncomingEmailDtos.Attachment> receipts = emailId == null ? List.of()
                : incomingEmailViews.attachments(emailId, true);
        return new PaymentDtos.PaymentDetail(summary(p), p.getValueDate(), p.getBankAccountReference(),
                p.getPayerName(), p.getPayerDetails(), p.getRemarks(), p.getCreatedBy(), p.getVerifiedBy(),
                p.getVerifiedAt(), p.getVerificationRemarks(), p.getApprovedBy(), p.getApprovedAt(),
                p.getApprovalComment(), p.getRejectedBy(), p.getRejectedAt(), p.getRejectionReason(), p.getPostedBy(),
                p.getPostedAt(), p.getReversedAt(), paymentProperties.isApprovalRequired(),
                paymentProperties.isReversalApprovalRequired(), emailId, receipts,
                documentRepository.findByPaymentIdOrderByCreatedAtAsc(paymentId).stream()
                        .map(d -> new PaymentDtos.DocumentView(d.getPaymentDocumentId(), d.getOriginalFileName(),
                                d.getContentType(), d.getSizeBytes(), d.getUploadedBy(), d.getCreatedAt())).toList(),
                allocationRepository.findByPaymentIdOrderByAllocatedAtAsc(paymentId).stream()
                        .map(PaymentService::allocationView).toList(),
                reversalRepository.findByPaymentIdOrderByRequestedAtAsc(paymentId).stream()
                        .map(r -> new PaymentDtos.ReversalView(r.getPaymentReversalId(), r.getStatus(), r.getReason(),
                                r.getRequestedBy(), r.getRequestedAt(), r.getDecidedBy(), r.getDecidedAt(),
                                r.getDecisionComment(), r.getReversedAllocationAmount(), r.getCompletedAt())).toList(),
                eventRepository.findByPaymentIdOrderByOccurredAtAsc(paymentId).stream()
                        .map(e -> new PaymentDtos.EventView(e.getEventType(), e.getFromStatus(), e.getToStatus(),
                                e.getAmount(), e.getInvoiceId(), e.getNote(), e.getActorName(), e.getOccurredAt())).toList(),
                tdsSettlement == null ? List.of() : tdsSettlement.ofPayment(paymentId));
    }

    /** Invoice total, posted allocations, outstanding balance and payment status, with the allocation history. */
    @Transactional(readOnly = true)
    public PaymentDtos.InvoiceBalance invoiceBalance(UUID invoiceId) {
        Invoice invoice = invoiceRepository.findById(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Invoice not found."));
        Receivable receivable = receivableRepository.findByInvoiceId(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException(
                        "Invoice " + invoice.getInvoiceNumber() + " has not been sent to the client, so it has no balance yet."));
        BigDecimal posted = allocationRepository.sumPostedByReceivable(receivable.getReceivableId());
        BigDecimal tds = nz(allocationRepository.sumActiveTdsByReceivable(receivable.getReceivableId()));
        return new PaymentDtos.InvoiceBalance(invoiceId, invoice.getInvoiceNumber(), receivable.getClientId(),
                receivable.getClientName(), receivable.getCurrencyCode(), receivable.getInvoiceAmount(), posted,
                receivable.getOutstandingBalance(), paymentStatus(receivable),
                allocationRepository.findByInvoiceIdOrderByAllocatedAtAsc(invoiceId).stream()
                        .map(PaymentService::allocationView).toList(), tds, posted.add(tds));
    }

    /** Sent invoices of a client with an outstanding balance (optionally in one currency) - allocation targets. */
    @Transactional(readOnly = true)
    public List<PaymentDtos.EligibleInvoice> eligibleInvoices(UUID clientId, String currencyCode) {
        return receivableRepository.findOutstanding(clientId, null, null).stream()
                .filter(r -> currencyCode == null || currencyCode.isBlank() || currencyCode.equalsIgnoreCase(r.getCurrencyCode()))
                .map(r -> new PaymentDtos.EligibleInvoice(r.getInvoice().getInvoiceId(), r.getInvoiceNumber(),
                        r.getInvoiceDate(), r.getDueDate(), r.getCurrencyCode(), r.getInvoiceAmount(),
                        r.getOutstandingBalance(), paymentStatus(r)))
                .toList();
    }

    // ================================================================ helpers

    private Payment buildPayment(UUID clientId, BigDecimal amount, String currency, LocalDate paymentDate,
                                 LocalDate valueDate, com.AccountReceivableManagement.entity_enums.payment.PaymentMethod method,
                                 String bankAccountReference, String transactionReference, String payerName,
                                 String payerDetails, String remarks, String idempotencyKey, Actor actor) {
        if (clientId == null) {
            throw new GlobalExceptionHandler.ValidationException("The client is required.");
        }
        Client client = clientRepository.findById(clientId)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException("Client not found."));
        String code = currency == null ? null : currency.trim().toUpperCase(Locale.ROOT);
        if (code == null || code.isEmpty() || currencyMasterRepository.findByCurrencyCodeIgnoreCase(code).isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException("Currency " + currency + " is not a configured currency.");
        }
        if (paymentDate == null) {
            throw new GlobalExceptionHandler.ValidationException("The payment date is required.");
        }
        LocalDate today = LocalDate.now();
        if (paymentDate.isAfter(today) || (valueDate != null && valueDate.isAfter(today))) {
            throw new GlobalExceptionHandler.ValidationException("Payment and value dates cannot be in the future.");
        }
        if (method == null) {
            throw new GlobalExceptionHandler.ValidationException("The payment method is required.");
        }
        String reference = blankToNull(transactionReference);
        LocalDateTime now = LocalDateTime.now();
        return Payment.builder()
                .clientId(clientId)
                .clientName(client.getClientName())
                .amount(money(amount, "Payment amount"))
                .currencyCode(code)
                .paymentDate(paymentDate)
                .valueDate(valueDate)
                .paymentMethod(method)
                .bankAccountReference(trim(bankAccountReference, 100))
                .transactionReference(trim(reference, 100))
                .referenceKey(referenceKey(clientId, reference))
                .payerName(trim(payerName, 255))
                .payerDetails(trim(payerDetails, 500))
                .remarks(trim(remarks, 2000))
                .status(PaymentStatus.DRAFT)
                .idempotencyKey(idempotencyKey)
                .createdBy(actor.label())
                .createdByUserId(actor.userId())
                .verifiedBy(actor.label())
                .verifiedByUserId(actor.userId())
                .verifiedAt(now)
                .build();
    }

    private Payment saveNew(Payment payment) {
        if (payment.getReferenceKey() != null && paymentRepository.existsByReferenceKey(payment.getReferenceKey())) {
            throw duplicateReference(payment.getTransactionReference());
        }
        return flushUnique(payment);
    }

    /** Saves and flushes so the unique keys are checked now and reported as a business error. */
    private Payment flushUnique(Payment payment) {
        try {
            return paymentRepository.saveAndFlush(payment);
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "This payment is already recorded (same transaction reference, client confirmation or request).");
        }
    }

    private static GlobalExceptionHandler.DuplicateResourceException duplicateReference(String reference) {
        return new GlobalExceptionHandler.DuplicateResourceException(
                "A payment with transaction reference " + reference + " is already recorded for this client.");
    }

    /** {@code <client>:<reference without spaces/punctuation, upper case>}; null without a reference. */
    static String referenceKey(UUID clientId, String reference) {
        if (reference == null) {
            return null;
        }
        String normalized = reference.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        return normalized.isEmpty() ? null : clientId + ":" + normalized;
    }

    private Payment lock(UUID paymentId) {
        return paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException("Payment not found."));
    }

    private static void requireStatus(Payment payment, PaymentStatus expected) {
        if (payment.getStatus() != expected) {
            throw new GlobalExceptionHandler.ValidationException("The payment must be " + expected
                    + " for this action (current: " + payment.getStatus() + ").");
        }
    }

    private PaymentDtos.PaymentSummary summary(Payment p) {
        BigDecimal allocated = allocationRepository.sumActiveByPayment(p.getPaymentId());
        BigDecimal unapplied = p.getStatus() == PaymentStatus.POSTED ? p.getAmount().subtract(allocated) : BigDecimal.ZERO;
        PaymentDtos.ApplicationState state = p.getStatus() != PaymentStatus.POSTED ? null
                : allocated.signum() == 0 ? PaymentDtos.ApplicationState.UNAPPLIED
                : unapplied.signum() == 0 ? PaymentDtos.ApplicationState.FULLY_APPLIED
                : PaymentDtos.ApplicationState.PARTIALLY_APPLIED;
        return new PaymentDtos.PaymentSummary(p.getPaymentId(), p.getClientId(), p.getClientName(), p.getPaymentDate(),
                p.getAmount(), p.getCurrencyCode(), p.getPaymentMethod(), p.getTransactionReference(), p.getStatus(),
                allocated, unapplied, state, p.getPaymentConfirmationId(), p.getCreatedAt());
    }

    static PaymentDtos.AllocationView allocationView(PaymentAllocation a) {
        return new PaymentDtos.AllocationView(a.getPaymentAllocationId(), a.getPaymentId(), a.getInvoiceId(),
                a.getInvoiceNumber(), a.getAmount(), a.getStatus(), a.getAllocatedBy(), a.getAllocatedAt(),
                a.getUnallocatedBy(), a.getUnallocatedAt(), a.getUnallocationReason(), a.getPaymentReversalId());
    }

    static PaymentDtos.InvoicePaymentStatus paymentStatus(Receivable r) {
        if (r.getStatus() == ReceivableStatus.SETTLED || r.getOutstandingBalance().signum() == 0) {
            return PaymentDtos.InvoicePaymentStatus.PAID;
        }
        return r.getStatus() == ReceivableStatus.PARTIALLY_PAID
                ? PaymentDtos.InvoicePaymentStatus.PARTIALLY_PAID : PaymentDtos.InvoicePaymentStatus.OPEN;
    }

    private void event(Payment payment, PaymentEventType type, PaymentStatus from, PaymentStatus to, BigDecimal amount,
                       UUID invoiceId, String note, Actor actor) {
        eventRepository.save(PaymentEvent.builder()
                .paymentId(payment.getPaymentId())
                .eventType(type)
                .fromStatus(from)
                .toStatus(to)
                .amount(amount)
                .invoiceId(invoiceId)
                .note(trim(note, 2000))
                .actorUserId(actor.userId())
                .actorName(actor.label())
                .build());
    }

    /** Positive, at most 2 decimals. */
    private static BigDecimal money(BigDecimal value, String what) {
        if (value == null || value.signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException(what + " must be greater than zero.");
        }
        if (value.stripTrailingZeros().scale() > 2) {
            throw new GlobalExceptionHandler.ValidationException(what + " can have at most 2 decimal places.");
        }
        return value.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }

    /** Zero or positive, at most 2 decimals (cash part of a line that also carries TDS). */
    private static BigDecimal moneyOrZero(BigDecimal value, String what) {
        if (value == null || value.signum() == 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return money(value, what);
    }

    private static String requireText(String value, String message, int max) {
        if (value == null || value.isBlank()) {
            throw new GlobalExceptionHandler.ValidationException(message);
        }
        return trim(value, max);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String trim(String value, int max) {
        String v = blankToNull(value);
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }

    private static String note(String remarks) {
        String r = blankToNull(remarks);
        return r == null ? "" : ". " + r;
    }

    /** Snapshot of what must be verified for a confirmation (missing client-reported information). */
    public static List<String> missingInformation(PaymentConfirmation c) {
        List<String> missing = new ArrayList<>();
        if (c.getReportedAmount() == null) {
            missing.add("Amount not stated by the client.");
        }
        if (c.getReportedPaymentDate() == null) {
            missing.add("Payment date not stated.");
        }
        if (c.getTransactionReference() == null) {
            missing.add("No transaction reference / UTR.");
        }
        if (Boolean.TRUE.equals(c.getEvidenceMissing())) {
            missing.add("No payment receipt attached.");
        }
        return missing;
    }
}
