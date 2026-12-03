package com.AccountReceivableManagement.controller.collections;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.collections.PaymentPromiseService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Promise-to-Pay: customer payment commitment schedules. A commitment never changes a balance; fulfilment is read
 * from posted payment allocations. Both finance roles.
 */
@RestController
@RequestMapping("/api/v1/receivables/payment-promises")
@RequiredArgsConstructor
@AnyFinanceRole
public class PaymentPromiseController {

    private final PaymentPromiseService service;

    @PostMapping
    public ResponseEntity<ApiResponse<CollectionsDtos.PromiseDetail>> create(
            @Valid @RequestBody CollectionsDtos.PromiseRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Payment commitment recorded.", service.create(request)));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<PagedResponse<CollectionsDtos.PromiseRow>>> list(
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) UUID invoiceId,
            @RequestParam(required = false) Long assignedTo,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate promisedFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate promisedTo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDirection) {
        return ResponseEntity.ok(ApiResponse.success("Payment commitments retrieved.", service.list(customerId, invoiceId,
                assignedTo, status, promisedFrom, promisedTo, page, size, sortBy, sortDirection)));
    }

    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<CollectionsDtos.PromiseSummary>> summary(
            @RequestParam(required = false) UUID customerId, @RequestParam(required = false) Long assignedTo) {
        return ResponseEntity.ok(ApiResponse.success("Payment commitment summary retrieved.",
                service.summary(customerId, assignedTo)));
    }

    @GetMapping("/invoices/{invoiceId}")
    public ResponseEntity<ApiResponse<PagedResponse<CollectionsDtos.PromiseRow>>> invoiceHistory(
            @PathVariable UUID invoiceId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success("Invoice commitment history retrieved.",
                service.list(null, invoiceId, null, null, null, null, page, size, "createdAt", "DESC")));
    }

    @GetMapping("/customers/{customerId}")
    public ResponseEntity<ApiResponse<PagedResponse<CollectionsDtos.PromiseRow>>> customerHistory(
            @PathVariable UUID customerId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success("Customer commitment history retrieved.",
                service.list(customerId, null, null, null, null, null, page, size, "createdAt", "DESC")));
    }

    @GetMapping("/{promiseId}")
    public ResponseEntity<ApiResponse<CollectionsDtos.PromiseDetail>> detail(@PathVariable UUID promiseId) {
        return ResponseEntity.ok(ApiResponse.success("Payment commitment retrieved.", service.detail(promiseId)));
    }

    @PutMapping("/{promiseId}")
    public ResponseEntity<ApiResponse<CollectionsDtos.PromiseDetail>> update(
            @PathVariable UUID promiseId, @Valid @RequestBody CollectionsDtos.PromiseUpdateRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Payment commitment updated.", service.update(promiseId, request)));
    }

    @PostMapping("/{promiseId}/cancel")
    public ResponseEntity<ApiResponse<CollectionsDtos.PromiseDetail>> cancel(
            @PathVariable UUID promiseId, @Valid @RequestBody CollectionsDtos.ReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Payment commitment cancelled.",
                service.cancel(promiseId, request.reason())));
    }
}
