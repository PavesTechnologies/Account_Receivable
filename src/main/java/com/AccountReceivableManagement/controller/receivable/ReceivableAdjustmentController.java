package com.AccountReceivableManagement.controller.receivable;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.receivable.ReceivableAdjustmentDtos;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentStatus;
import com.AccountReceivableManagement.entity_enums.receivable.ReceivableAdjustmentType;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ManagerOnly;
import com.AccountReceivableManagement.service_Imple.receivable.ReceivableAdjustmentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Credit notes, debit notes and write-offs. Either finance role raises them; approval, rejection and cancellation
 * are Finance Manager only (maker-checker in the service).
 */
@RestController
@RequestMapping("/api/v1/receivable-adjustments")
@RequiredArgsConstructor
public class ReceivableAdjustmentController {

    private final ReceivableAdjustmentService service;

    @AnyFinanceRole
    @PostMapping
    public ResponseEntity<ApiResponse<ReceivableAdjustmentDtos.AdjustmentView>> create(
            @Valid @RequestBody ReceivableAdjustmentDtos.AdjustmentRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Adjustment submitted for approval.", service.create(request)));
    }

    @AnyFinanceRole
    @GetMapping
    public ResponseEntity<ApiResponse<List<ReceivableAdjustmentDtos.AdjustmentView>>> list(
            @RequestParam(required = false) UUID clientId, @RequestParam(required = false) UUID invoiceId,
            @RequestParam(required = false) ReceivableAdjustmentType type,
            @RequestParam(required = false) ReceivableAdjustmentStatus status) {
        return ResponseEntity.ok(ApiResponse.success("Adjustments retrieved.", service.list(clientId, invoiceId, type, status)));
    }

    @AnyFinanceRole
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<ReceivableAdjustmentDtos.AdjustmentView>> get(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Adjustment retrieved.", service.get(id)));
    }

    @ManagerOnly
    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<ReceivableAdjustmentDtos.AdjustmentView>> approve(
            @PathVariable UUID id, @Valid @RequestBody(required = false) ReceivableAdjustmentDtos.CommentRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Adjustment approved.",
                service.approve(id, request != null ? request.comment() : null)));
    }

    @ManagerOnly
    @PostMapping("/{id}/reject")
    public ResponseEntity<ApiResponse<ReceivableAdjustmentDtos.AdjustmentView>> reject(
            @PathVariable UUID id, @Valid @RequestBody ReceivableAdjustmentDtos.ReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Adjustment rejected.", service.reject(id, request.reason())));
    }

    @ManagerOnly
    @PostMapping("/{id}/cancel")
    public ResponseEntity<ApiResponse<ReceivableAdjustmentDtos.AdjustmentView>> cancel(
            @PathVariable UUID id, @Valid @RequestBody ReceivableAdjustmentDtos.ReasonRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Adjustment cancelled.", service.cancel(id, request.reason())));
    }
}
