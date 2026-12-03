package com.AccountReceivableManagement.controller.collections;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.collections.CustomerFollowUpService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;

/** Customer follow-ups: create, assign, reschedule, start, complete with outcome, cancel; lists and counts. */
@RestController
@RequestMapping("/api/v1/receivables/customer-follow-ups")
@RequiredArgsConstructor
@AnyFinanceRole
public class CustomerFollowUpController {

    private final CustomerFollowUpService service;

    @PostMapping
    public ResponseEntity<ApiResponse<CollectionsDtos.FollowUpDetail>> create(
            @Valid @RequestBody CollectionsDtos.FollowUpRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Follow-up created.", service.create(request)));
    }

    /** {@code due}: OVERDUE, DUE_TODAY or UPCOMING (open follow-ups only). */
    @GetMapping
    public ResponseEntity<ApiResponse<PagedResponse<CollectionsDtos.FollowUpView>>> list(
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) UUID invoiceId,
            @RequestParam(required = false) UUID paymentPromiseId,
            @RequestParam(required = false) Long assignedTo,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String due,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate scheduledFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate scheduledTo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDirection) {
        return ResponseEntity.ok(ApiResponse.success("Follow-ups retrieved.", service.list(customerId, invoiceId,
                paymentPromiseId, assignedTo, status, due, scheduledFrom, scheduledTo, page, size, sortBy, sortDirection)));
    }

    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<CollectionsDtos.FollowUpSummary>> summary(
            @RequestParam(required = false) UUID customerId, @RequestParam(required = false) Long assignedTo) {
        return ResponseEntity.ok(ApiResponse.success("Follow-up summary retrieved.", service.summary(customerId, assignedTo)));
    }

    @GetMapping("/customers/{customerId}")
    public ResponseEntity<ApiResponse<PagedResponse<CollectionsDtos.FollowUpView>>> customerHistory(
            @PathVariable UUID customerId, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success("Customer follow-up history retrieved.", service.list(customerId,
                null, null, null, null, null, null, null, page, size, "scheduledDate", "DESC")));
    }

    @GetMapping("/{followUpId}")
    public ResponseEntity<ApiResponse<CollectionsDtos.FollowUpDetail>> detail(@PathVariable UUID followUpId) {
        return ResponseEntity.ok(ApiResponse.success("Follow-up retrieved.", service.detail(followUpId)));
    }

    @PutMapping("/{followUpId}")
    public ResponseEntity<ApiResponse<CollectionsDtos.FollowUpDetail>> update(
            @PathVariable UUID followUpId, @Valid @RequestBody CollectionsDtos.FollowUpUpdateRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Follow-up updated.", service.update(followUpId, request)));
    }

    @PostMapping("/{followUpId}/complete")
    public ResponseEntity<ApiResponse<CollectionsDtos.FollowUpDetail>> complete(
            @PathVariable UUID followUpId, @Valid @RequestBody CollectionsDtos.CompleteRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Follow-up completed.", service.complete(followUpId, request.outcome())));
    }

    @PostMapping("/{followUpId}/cancel")
    public ResponseEntity<ApiResponse<CollectionsDtos.FollowUpDetail>> cancel(
            @PathVariable UUID followUpId, @Valid @RequestBody CollectionsDtos.ReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Follow-up cancelled.", service.cancel(followUpId, request.reason())));
    }
}
