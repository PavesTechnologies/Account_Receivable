package com.AccountReceivableManagement.controller.currency;

import com.AccountReceivableManagement.dto.centralizeddto.ApiResponse;
import com.AccountReceivableManagement.dto.currency.ExchangeRateBatchRequestDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateResponseDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateSingleRequestDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateWorkflowDtos;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ExecutiveOnly;
import com.AccountReceivableManagement.security.ManagerOnly;
import com.AccountReceivableManagement.service_interface.currency.ExchangeRateService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Exchange-rate master. The Finance Executive maintains rates (they are created as DRAFT, corrected, submitted and
 * reopened); a Finance Manager approves, rejects or deactivates them (maker-checker is enforced in the service).
 * Both roles can read - the manager needs to see what is being approved. Only APPROVED rates are ever used.
 */
@RestController
@RequestMapping("/api/v1/exchange-rates")
@RequiredArgsConstructor
public class ExchangeRateController {

    private final ExchangeRateService exchangeRateService;

    /** Filters are all optional; {@code baseCurrency} is the same as {@code sourceCurrency}; the date range is inclusive. */
    @AnyFinanceRole
    @GetMapping
    public ResponseEntity<ApiResponse<List<ExchangeRateResponseDto>>> getExchangeRates(
            @RequestParam(required = false) String sourceCurrency,
            @RequestParam(required = false) String baseCurrency,
            @RequestParam(required = false) String targetCurrency,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate effectiveDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String status) {
        List<ExchangeRateResponseDto> rates = exchangeRateService.search(
                sourceCurrency != null ? sourceCurrency : baseCurrency, targetCurrency, effectiveDate, fromDate, toDate, status);
        return ok("Exchange rates retrieved successfully.", rates);
    }

    /** Creates DRAFT rates (several targets for one base and date). A new rate is never approved. */
    @ExecutiveOnly
    @PostMapping("/batch")
    public ResponseEntity<ApiResponse<List<ExchangeRateResponseDto>>> createBatch(
            @Valid @RequestBody ExchangeRateBatchRequestDto request) {
        return created("Exchange rates saved as drafts; submit them for approval.", exchangeRateService.createBatch(request));
    }

    @ExecutiveOnly
    @PostMapping
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> createSingle(
            @Valid @RequestBody ExchangeRateSingleRequestDto request) {
        return created("Exchange rate saved as a draft; submit it for approval.", exchangeRateService.createSingle(request));
    }

    @AnyFinanceRole
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> getById(@PathVariable String id) {
        return ok("Exchange rate retrieved successfully.", exchangeRateService.getById(id));
    }

    /** Corrects a draft, pending or rejected rate; it returns to DRAFT. */
    @ExecutiveOnly
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> update(
            @PathVariable String id, @Valid @RequestBody ExchangeRateWorkflowDtos.UpdateRequest request) {
        return ok("Exchange rate updated; submit it for approval.", exchangeRateService.update(id, request));
    }

    @ExecutiveOnly
    @PostMapping("/{id}/submit")
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> submit(@PathVariable String id) {
        return ok("Exchange rate submitted for approval.", exchangeRateService.submit(id));
    }

    @ManagerOnly
    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> approve(
            @PathVariable String id, @Valid @RequestBody(required = false) ExchangeRateWorkflowDtos.CommentRequest request) {
        return ok("Exchange rate approved.", exchangeRateService.approve(id, request != null ? request.comment() : null));
    }

    @ManagerOnly
    @PostMapping("/{id}/reject")
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> reject(
            @PathVariable String id, @Valid @RequestBody ExchangeRateWorkflowDtos.ReasonRequest request) {
        return ok("Exchange rate rejected.", exchangeRateService.reject(id, request.reason()));
    }

    /** Takes an approved rate out of use (kept as history). Documents already frozen with it are not affected. */
    @ManagerOnly
    @PostMapping("/{id}/deactivate")
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> deactivate(
            @PathVariable String id, @Valid @RequestBody ExchangeRateWorkflowDtos.ReasonRequest request) {
        return ok("Exchange rate deactivated.", exchangeRateService.deactivate(id, request.reason()));
    }

    /** Reopens an inactive rate as a DRAFT for correction (revision + 1); it must be approved again. */
    @ExecutiveOnly
    @PostMapping("/{id}/reopen")
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> reopen(
            @PathVariable String id, @Valid @RequestBody ExchangeRateWorkflowDtos.ReasonRequest request) {
        return ok("Exchange rate reopened as a draft.", exchangeRateService.reopen(id, request.reason()));
    }

    @AnyFinanceRole
    @GetMapping("/{id}/history")
    public ResponseEntity<ApiResponse<List<ExchangeRateWorkflowDtos.AuditEventView>>> history(@PathVariable String id) {
        return ok("Exchange rate history retrieved successfully.", exchangeRateService.history(id));
    }

    /**
     * The APPROVED rate that applies to the date under the configured lookup policy ({@code ar.exchange-rate.lookup-policy}).
     * Parameters: {@code baseCurrency} (or {@code sourceCurrency}), {@code targetCurrency}, and the date as
     * {@code effectiveDate} (also accepted: {@code asOfDate}, {@code date}; today when none is given).
     */
    @AnyFinanceRole
    @GetMapping("/lookup")
    public ResponseEntity<ApiResponse<ExchangeRateResponseDto>> lookup(
            @RequestParam(required = false) String sourceCurrency,
            @RequestParam(required = false) String baseCurrency,
            @RequestParam String targetCurrency,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate effectiveDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        LocalDate lookupDate = asOfDate != null ? asOfDate : (effectiveDate != null ? effectiveDate : date);
        if (lookupDate == null) {
            lookupDate = LocalDate.now();
        }
        String base = sourceCurrency != null ? sourceCurrency : baseCurrency;
        return ok("Exchange rate lookup successful.", exchangeRateService.lookupRate(base, targetCurrency, lookupDate));
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok(ApiResponse.<T>builder()
                .success(true)
                .message(message)
                .data(data)
                .timestamp(LocalDateTime.now())
                .build());
    }

    private static <T> ResponseEntity<ApiResponse<T>> created(String message, T data) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.<T>builder()
                        .success(true)
                        .message(message)
                        .data(data)
                        .timestamp(LocalDateTime.now())
                        .build());
    }
}
