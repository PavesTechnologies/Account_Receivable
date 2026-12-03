package com.AccountReceivableManagement.controller.incoming_email;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity_enums.incoming_email.PaymentConfirmationStatus;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.incoming_email.PaymentConfirmationQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Client payment confirmations awaiting Finance verification: list, detail (with missing information), verify
 * against the bank (records a DRAFT payment) or reject with a reason. Receipts are downloaded through the incoming
 * email attachment endpoint; the original email through {@code GET /api/v1/incoming-emails/{id}}.
 */
@RestController
@RequestMapping("/api/v1/payment-confirmations")
@RequiredArgsConstructor
@AnyFinanceRole
public class PaymentConfirmationController {

    private final PaymentConfirmationQueryService service;
    private final com.AccountReceivableManagement.service_Imple.payment.PaymentService paymentService;

    @GetMapping
    public ResponseEntity<ApiResponse<List<IncomingEmailDtos.PaymentConfirmationSummary>>> list(
            @RequestParam(required = false) PaymentConfirmationStatus status,
            @RequestParam(required = false) UUID invoiceId,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(ApiResponse.success("Payment confirmations retrieved.",
                service.list(status, invoiceId, limit)));
    }

    @GetMapping("/{paymentConfirmationId}")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.PaymentConfirmationDetail>> detail(
            @PathVariable UUID paymentConfirmationId) {
        return ResponseEntity.ok(ApiResponse.success("Payment confirmation retrieved.",
                service.detail(paymentConfirmationId)));
    }

    /**
     * Finance verified the claim against the actual bank credit: records the payment (DRAFT) with the values Finance
     * checked - never the client's own figures - and marks the confirmation VERIFIED. No balance changes until the
     * payment is posted and allocated.
     */
    @PostMapping("/{paymentConfirmationId}/verify")
    public ResponseEntity<ApiResponse<com.AccountReceivableManagement.dto.payment.PaymentDtos.PaymentDetail>> verify(
            @PathVariable UUID paymentConfirmationId,
            @jakarta.validation.Valid @RequestBody
            com.AccountReceivableManagement.dto.payment.PaymentDtos.VerifyConfirmationRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Payment verified and recorded as a draft.",
                paymentService.verifyConfirmation(paymentConfirmationId, request)));
    }

    /** The claim could not be matched to a bank credit. A reason is mandatory; no payment is recorded. */
    @PostMapping("/{paymentConfirmationId}/reject")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.PaymentConfirmationDetail>> reject(
            @PathVariable UUID paymentConfirmationId,
            @jakarta.validation.Valid @RequestBody
            com.AccountReceivableManagement.dto.payment.PaymentDtos.ReasonRequest request) {
        paymentService.rejectConfirmation(paymentConfirmationId, request.reason());
        return ResponseEntity.ok(ApiResponse.success("Payment confirmation rejected.",
                service.detail(paymentConfirmationId)));
    }
}
