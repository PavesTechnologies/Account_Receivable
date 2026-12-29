package com.AccountReceivableManagement.dto.payment;

import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity_enums.payment.PaymentAllocationStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentEventType;
import com.AccountReceivableManagement.entity_enums.payment.PaymentMethod;
import com.AccountReceivableManagement.entity_enums.payment.PaymentReversalStatus;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** Request/response contracts of Payment Tracking. Persistence entities are never exposed. */
public final class PaymentDtos {

    private PaymentDtos() {
    }

    // ------------------------------------------------------------------ requests

    /**
     * Finance's verification of a client payment confirmation: the values checked against the actual bank credit
     * (not the client's email). Creates the payment record (DRAFT).
     */
    public record VerifyConfirmationRequest(
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(max = 10) String currencyCode,
            @NotNull LocalDate paymentDate,
            LocalDate valueDate,
            @NotNull PaymentMethod paymentMethod,
            @Size(max = 100) String bankAccountReference,
            @Size(max = 100) String transactionReference,
            @Size(max = 255) String payerName,
            @Size(max = 500) String payerDetails,
            @Size(max = 2000) String remarks) {
    }

    public record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    public record CommentRequest(@Size(max = 1000) String comment) {
    }

    /** A payment recorded directly by Finance (no client confirmation), after checking the bank credit. */
    public record PaymentRequest(
            @NotNull UUID clientId,
            @NotNull @DecimalMin("0.01") BigDecimal amount,
            @NotBlank @Size(max = 10) String currencyCode,
            @NotNull LocalDate paymentDate,
            LocalDate valueDate,
            @NotNull PaymentMethod paymentMethod,
            @Size(max = 100) String bankAccountReference,
            @Size(max = 100) String transactionReference,
            @Size(max = 255) String payerName,
            @Size(max = 500) String payerDetails,
            @Size(max = 2000) String remarks,
            @Size(max = 100) String idempotencyKey) {
    }

    /**
     * Settlement of one invoice from this payment: {@code amount} is bank/cash applied (consumes the payment's
     * unapplied cash); optional {@code tds} is the customer's TDS deduction on the same invoice, recorded with it in
     * the same transaction (it does not consume cash). {@code amount} may be 0 only when {@code tds} is given.
     * Cash + TDS can never exceed the invoice's outstanding balance.
     */
    public record AllocationLine(@NotNull UUID invoiceId, @NotNull @DecimalMin("0.00") BigDecimal amount,
                                 @Valid com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos.TdsLine tds) {

        /** Cash-only line (the contract before TDS settlement). */
        public AllocationLine(UUID invoiceId, BigDecimal amount) {
            this(invoiceId, amount, null);
        }
    }

    /** {@code idempotencyKey}: repeating the same request returns the earlier result instead of allocating again. */
    public record AllocateRequest(@NotEmpty @Valid List<AllocationLine> allocations,
                                  @Size(max = 100) String idempotencyKey) {
    }

    /** Posting, optionally with allocations applied in the same transaction. */
    public record PostRequest(@Valid List<AllocationLine> allocations, @Size(max = 100) String idempotencyKey) {
    }

    // ------------------------------------------------------------------ responses

    /** UNAPPLIED (nothing allocated), PARTIALLY_APPLIED or FULLY_APPLIED - for POSTED payments. */
    public enum ApplicationState { UNAPPLIED, PARTIALLY_APPLIED, FULLY_APPLIED }

    /** Payment status of an invoice, derived from its receivable (kept apart from approval/delivery status). */
    public enum InvoicePaymentStatus { OPEN, PARTIALLY_PAID, PAID }

    public record PaymentSummary(UUID paymentId, UUID clientId, String clientName, LocalDate paymentDate,
                                 BigDecimal amount, String currencyCode, PaymentMethod paymentMethod,
                                 String transactionReference, PaymentStatus status, BigDecimal allocatedAmount,
                                 BigDecimal unappliedAmount, ApplicationState applicationState,
                                 UUID paymentConfirmationId, LocalDateTime createdAt) {
    }

    public record AllocationView(UUID allocationId, UUID paymentId, UUID invoiceId, String invoiceNumber,
                                 BigDecimal amount, PaymentAllocationStatus status, String allocatedBy,
                                 LocalDateTime allocatedAt, String unallocatedBy, LocalDateTime unallocatedAt,
                                 String unallocationReason, UUID paymentReversalId) {
    }

    public record ReversalView(UUID reversalId, PaymentReversalStatus status, String reason, String requestedBy,
                               LocalDateTime requestedAt, String decidedBy, LocalDateTime decidedAt,
                               String decisionComment, BigDecimal reversedAllocationAmount,
                               LocalDateTime completedAt) {
    }

    public record EventView(PaymentEventType eventType, PaymentStatus fromStatus, PaymentStatus toStatus,
                            BigDecimal amount, UUID invoiceId, String note, String actorName,
                            LocalDateTime occurredAt) {
    }

    public record DocumentView(UUID documentId, String fileName, String contentType, Long sizeBytes,
                               String uploadedBy, LocalDateTime createdAt) {
    }

    public record PaymentDetail(PaymentSummary payment, LocalDate valueDate, String bankAccountReference,
                                String payerName, String payerDetails, String remarks, String createdBy,
                                String verifiedBy, LocalDateTime verifiedAt, String verificationRemarks,
                                String approvedBy, LocalDateTime approvedAt, String approvalComment,
                                String rejectedBy, LocalDateTime rejectedAt, String rejectionReason,
                                String postedBy, LocalDateTime postedAt, LocalDateTime reversedAt,
                                boolean approvalRequired, boolean reversalApprovalRequired,
                                UUID incomingEmailId, List<IncomingEmailDtos.Attachment> clientReceipts,
                                List<DocumentView> documents, List<AllocationView> allocations,
                                List<ReversalView> reversals, List<EventView> history,
                                List<com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos.TdsDeductionView> tdsDeductions) {

        /** Without TDS deductions (additive field; older callers). */
        public PaymentDetail(PaymentSummary payment, LocalDate valueDate, String bankAccountReference,
                             String payerName, String payerDetails, String remarks, String createdBy,
                             String verifiedBy, LocalDateTime verifiedAt, String verificationRemarks,
                             String approvedBy, LocalDateTime approvedAt, String approvalComment,
                             String rejectedBy, LocalDateTime rejectedAt, String rejectionReason,
                             String postedBy, LocalDateTime postedAt, LocalDateTime reversedAt,
                             boolean approvalRequired, boolean reversalApprovalRequired,
                             UUID incomingEmailId, List<IncomingEmailDtos.Attachment> clientReceipts,
                             List<DocumentView> documents, List<AllocationView> allocations,
                             List<ReversalView> reversals, List<EventView> history) {
            this(payment, valueDate, bankAccountReference, payerName, payerDetails, remarks, createdBy, verifiedBy,
                    verifiedAt, verificationRemarks, approvedBy, approvedAt, approvalComment, rejectedBy, rejectedAt,
                    rejectionReason, postedBy, postedAt, reversedAt, approvalRequired, reversalApprovalRequired,
                    incomingEmailId, clientReceipts, documents, allocations, reversals, history, List.of());
        }
    }

    /** Unapplied cash of one currency over the whole query scope (every page). */
    public record UnappliedCurrencyTotal(String currency, long paymentCount, BigDecimal unappliedAmount) {
    }

    /**
     * Posted payments with unapplied cash, one page, and the totals per currency of every matching payment (never
     * added across currencies).
     */
    public record UnappliedPayments(com.AccountReceivableManagement.dto.centralizeddto.PagedResponse<PaymentSummary> payments,
                                    List<UnappliedCurrencyTotal> totalsByCurrency) {
    }

    /**
     * {@code postedAllocatedAmount} is bank/cash only; {@code tdsSettledAmount} the ACTIVE customer TDS deductions;
     * outstanding = invoice amount - posted cash - TDS (additive fields).
     */
    public record InvoiceBalance(UUID invoiceId, String invoiceNumber, UUID clientId, String clientName,
                                 String currencyCode, BigDecimal invoiceAmount, BigDecimal postedAllocatedAmount,
                                 BigDecimal outstandingBalance, InvoicePaymentStatus paymentStatus,
                                 List<AllocationView> allocations, BigDecimal tdsSettledAmount,
                                 BigDecimal totalSettledAmount) {

        public InvoiceBalance(UUID invoiceId, String invoiceNumber, UUID clientId, String clientName,
                              String currencyCode, BigDecimal invoiceAmount, BigDecimal postedAllocatedAmount,
                              BigDecimal outstandingBalance, InvoicePaymentStatus paymentStatus,
                              List<AllocationView> allocations) {
            this(invoiceId, invoiceNumber, clientId, clientName, currencyCode, invoiceAmount, postedAllocatedAmount,
                    outstandingBalance, paymentStatus, allocations, BigDecimal.ZERO, postedAllocatedAmount);
        }
    }

    public record EligibleInvoice(UUID invoiceId, String invoiceNumber, LocalDate invoiceDate, LocalDate dueDate,
                                  String currencyCode, BigDecimal invoiceAmount, BigDecimal outstandingBalance,
                                  InvoicePaymentStatus paymentStatus) {
    }
}
