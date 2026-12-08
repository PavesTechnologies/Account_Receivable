package com.AccountReceivableManagement.controller.payment;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.payment.PaymentDtos;
import com.AccountReceivableManagement.entity_enums.payment.PaymentStatus;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ManagerOnly;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailService;
import com.AccountReceivableManagement.service_Imple.payment.PaymentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

/**
 * Payment Tracking: record, approve (where configured), post, allocate, unallocate and reverse payments; invoice
 * balances and allocation targets. Every operation needs a finance role; approvals need the Finance Manager role, and
 * the services check the configured financial-action permissions and maker-checker.
 */
@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService service;

    @AnyFinanceRole
    @PostMapping
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> create(@Valid @RequestBody PaymentDtos.PaymentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Payment recorded as a draft.", service.create(request)));
    }

    @AnyFinanceRole
    @GetMapping
    public ResponseEntity<ApiResponse<List<PaymentDtos.PaymentSummary>>> list(
            @RequestParam(required = false) PaymentStatus status,
            @RequestParam(required = false) UUID clientId,
            @RequestParam(required = false) PaymentDtos.ApplicationState applicationState,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(ApiResponse.success("Payments retrieved.",
                service.list(status, clientId, applicationState, limit)));
    }

    /**
     * Posted payments with unapplied (on-account) cash.
     * <ul>
     *   <li>{@code clientId} only (no {@code page}/{@code size}): that client's list, exactly as before.</li>
     *   <li>Otherwise ({@code clientId} omitted for every client, or paging requested): one page
     *       ({@code page} default 0, {@code size} default 20, max 200) plus totals per currency.</li>
     * </ul>
     */
    @AnyFinanceRole
    @GetMapping("/unapplied")
    public ResponseEntity<ApiResponse<Object>> unapplied(@RequestParam(required = false) UUID clientId,
                                                         @RequestParam(required = false) Integer page,
                                                         @RequestParam(required = false) Integer size) {
        if (clientId != null && page == null && size == null) {
            return ResponseEntity.ok(ApiResponse.success("Unapplied payments retrieved.", service.unapplied(clientId)));
        }
        return ResponseEntity.ok(ApiResponse.success("Unapplied payments retrieved.", service.unappliedPayments(
                clientId, page != null ? page : 0, size != null ? size : 20)));
    }

    /** Sent invoices of a client with an outstanding balance - the possible allocation targets. */
    @AnyFinanceRole
    @GetMapping("/eligible-invoices")
    public ResponseEntity<ApiResponse<List<PaymentDtos.EligibleInvoice>>> eligibleInvoices(
            @RequestParam UUID clientId, @RequestParam(required = false) String currencyCode) {
        return ResponseEntity.ok(ApiResponse.success("Outstanding invoices retrieved.",
                service.eligibleInvoices(clientId, currencyCode)));
    }

    /** Invoice total, posted allocations, outstanding balance, payment status and payment history. */
    @AnyFinanceRole
    @GetMapping("/invoices/{invoiceId}/balance")
    public ResponseEntity<ApiResponse<PaymentDtos.InvoiceBalance>> invoiceBalance(@PathVariable UUID invoiceId) {
        return ResponseEntity.ok(ApiResponse.success("Invoice balance retrieved.", service.invoiceBalance(invoiceId)));
    }

    /** Detail with allocations, reversals, receipts, documents and the full history. */
    @AnyFinanceRole
    @GetMapping("/{paymentId}")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> detail(@PathVariable UUID paymentId) {
        return ResponseEntity.ok(ApiResponse.success("Payment retrieved.", service.detail(paymentId)));
    }

    @AnyFinanceRole
    @PutMapping("/{paymentId}")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> updateDraft(
            @PathVariable UUID paymentId, @Valid @RequestBody PaymentDtos.PaymentRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Draft payment updated.", service.updateDraft(paymentId, request)));
    }

    @AnyFinanceRole
    @PostMapping("/{paymentId}/submit")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> submit(@PathVariable UUID paymentId) {
        return ResponseEntity.ok(ApiResponse.success("Payment submitted for approval.", service.submit(paymentId)));
    }

    @ManagerOnly
    @PostMapping("/{paymentId}/approve")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> approve(
            @PathVariable UUID paymentId, @Valid @RequestBody(required = false) PaymentDtos.CommentRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Payment approved.",
                service.approve(paymentId, request != null ? request.comment() : null)));
    }

    /** DRAFT: by its recorder; awaiting or after approval: Finance Manager (checked in the service). */
    @AnyFinanceRole
    @PostMapping("/{paymentId}/reject")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> reject(
            @PathVariable UUID paymentId, @Valid @RequestBody PaymentDtos.ReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Payment rejected.", service.reject(paymentId, request.reason())));
    }

    /** Posts the payment, optionally allocating it in the same transaction. Idempotent. */
    @AnyFinanceRole
    @PostMapping("/{paymentId}/post")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> post(
            @PathVariable UUID paymentId, @Valid @RequestBody(required = false) PaymentDtos.PostRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Payment posted.", service.post(paymentId, request)));
    }

    @AnyFinanceRole
    @PostMapping("/{paymentId}/allocations")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> allocate(
            @PathVariable UUID paymentId, @Valid @RequestBody PaymentDtos.AllocateRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Payment allocated.", service.allocate(paymentId, request)));
    }

    @AnyFinanceRole
    @PostMapping("/{paymentId}/allocations/{allocationId}/unallocate")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> unallocate(
            @PathVariable UUID paymentId, @PathVariable UUID allocationId,
            @Valid @RequestBody PaymentDtos.ReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Allocation undone.",
                service.unallocate(paymentId, allocationId, request.reason())));
    }

    @AnyFinanceRole
    @PostMapping("/{paymentId}/reversal")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> reverse(
            @PathVariable UUID paymentId, @Valid @RequestBody PaymentDtos.ReasonRequest request) {
        PaymentDtos.PaymentDetail detail = service.requestReversal(paymentId, request.reason());
        return ResponseEntity.ok(ApiResponse.success(detail.payment().status() == PaymentStatus.REVERSED
                ? "Payment reversed." : "Reversal submitted for approval.", detail));
    }

    @ManagerOnly
    @PostMapping("/{paymentId}/reversal/approve")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> approveReversal(
            @PathVariable UUID paymentId, @Valid @RequestBody(required = false) PaymentDtos.CommentRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Payment reversed.",
                service.approveReversal(paymentId, request != null ? request.comment() : null)));
    }

    @ManagerOnly
    @PostMapping("/{paymentId}/reversal/reject")
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> rejectReversal(
            @PathVariable UUID paymentId, @Valid @RequestBody PaymentDtos.ReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Reversal rejected.",
                service.rejectReversal(paymentId, request.reason())));
    }

    @AnyFinanceRole
    @PostMapping(value = "/{paymentId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<PaymentDtos.PaymentDetail>> addDocument(
            @PathVariable UUID paymentId, @RequestPart("file") MultipartFile file) {
        return ResponseEntity.ok(ApiResponse.success("Document added.", service.addDocument(paymentId, file)));
    }

    @AnyFinanceRole
    @GetMapping("/{paymentId}/documents/{documentId}")
    public ResponseEntity<byte[]> downloadDocument(@PathVariable UUID paymentId, @PathVariable UUID documentId) {
        IncomingEmailService.StoredFile file = service.downloadDocument(paymentId, documentId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(file.content());
    }
}
