package com.AccountReceivableManagement.controller.receivable_reporting;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.receivable_reporting.ReceivableReportingDtos;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.receivable_reporting.ReceivableReportingService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

/** Customer ledger: chronological transactions with running balances, and the per-currency summary. Read-only. */
@RestController
@RequestMapping("/api/v1/customer-ledger")
@RequiredArgsConstructor
@AnyFinanceRole
public class CustomerLedgerController {

    private final ReceivableReportingService service;

    @GetMapping("/{customerId}")
    public ResponseEntity<ApiResponse<ReceivableReportingDtos.LedgerPage>> ledger(
            @PathVariable UUID customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String transactionType,
            @RequestParam(required = false) String currency,
            @RequestParam(required = false) String invoiceNumber,
            @RequestParam(required = false) String paymentReference,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDirection) {
        return ResponseEntity.ok(ApiResponse.success("Customer ledger retrieved.", service.ledger(customerId, fromDate,
                toDate, transactionType, currency, invoiceNumber, paymentReference, page, size, sortBy, sortDirection)));
    }

    @GetMapping("/{customerId}/summary")
    public ResponseEntity<ApiResponse<ReceivableReportingDtos.LedgerSummary>> summary(@PathVariable UUID customerId) {
        return ResponseEntity.ok(ApiResponse.success("Customer ledger summary retrieved.", service.ledgerSummary(customerId)));
    }
}
