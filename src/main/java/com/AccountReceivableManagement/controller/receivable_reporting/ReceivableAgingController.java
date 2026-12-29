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

/**
 * Receivables aging by due date, as of a reporting date (default today; historical dates are reconstructed from
 * allocation timestamps). Read-only; both finance roles. Totals in every response cover all matching invoices, per
 * currency, independent of the page.
 */
@RestController
@RequestMapping("/api/v1/receivables")
@RequiredArgsConstructor
@AnyFinanceRole
public class ReceivableAgingController {

    private final ReceivableReportingService service;

    @GetMapping("/aging/summary")
    public ResponseEntity<ApiResponse<ReceivableReportingDtos.AgingSummary>> summary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfDate,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String currency,
            @RequestParam(required = false) String invoiceStatus,
            @RequestParam(required = false) String paymentStatus,
            @RequestParam(required = false) String agingBucket,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String search) {
        return ResponseEntity.ok(ApiResponse.success("Aging summary retrieved.", service.agingSummary(service.filters(
                asOfDate, customerId, currency, null, invoiceStatus, paymentStatus, agingBucket, fromDate, toDate, search))));
    }

    @GetMapping("/aging/customers")
    public ResponseEntity<ApiResponse<ReceivableReportingDtos.AgingPage<ReceivableReportingDtos.CustomerAging>>> customers(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfDate,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String currency,
            @RequestParam(required = false) String invoiceStatus,
            @RequestParam(required = false) String paymentStatus,
            @RequestParam(required = false) String agingBucket,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDirection) {
        return ResponseEntity.ok(ApiResponse.success("Customer aging retrieved.", service.customerAging(service.filters(
                        asOfDate, customerId, currency, null, invoiceStatus, paymentStatus, agingBucket, fromDate, toDate,
                        search), page, size, sortBy, sortDirection)));
    }

    /** Invoice-wise aging of one customer. */
    @GetMapping("/aging/customers/{customerId}")
    public ResponseEntity<ApiResponse<ReceivableReportingDtos.AgingPage<ReceivableReportingDtos.AgingInvoice>>> customer(
            @PathVariable UUID customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfDate,
            @RequestParam(required = false) String currency,
            @RequestParam(required = false) String agingBucket,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDirection) {
        return ResponseEntity.ok(ApiResponse.success("Customer invoice aging retrieved.", service.invoiceAging(service.filters(
                        asOfDate, customerId, currency, null, null, null, agingBucket, null, null, null),
                page, size, sortBy, sortDirection)));
    }

    @GetMapping("/aging/invoices")
    public ResponseEntity<ApiResponse<ReceivableReportingDtos.AgingPage<ReceivableReportingDtos.AgingInvoice>>> invoices(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfDate,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String invoiceNumber,
            @RequestParam(required = false) String currency,
            @RequestParam(required = false) String invoiceStatus,
            @RequestParam(required = false) String paymentStatus,
            @RequestParam(required = false) String agingBucket,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDirection) {
        return ResponseEntity.ok(ApiResponse.success("Invoice aging retrieved.", service.invoiceAging(service.filters(
                        asOfDate, customerId, currency, invoiceNumber, invoiceStatus, paymentStatus, agingBucket, fromDate,
                        toDate, search), page, size, sortBy, sortDirection)));
    }

    /**
     * Collection performance per currency over [from, to] (defaults: month to date). Cash collected and
     * applied, opening/closing receivables, collection rate, period-end DSO, days to pay and paid-by-due-date share;
     * definitions in ReceivableReportingService#collectionPerformance.
     */
    @GetMapping("/collections/performance")
    public ResponseEntity<ApiResponse<ReceivableReportingDtos.CollectionPerformance>> collectionPerformance(
            @RequestParam(name = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(name = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String currency) {
        return ResponseEntity.ok(ApiResponse.success("Collection performance retrieved.",
                service.collectionPerformance(from, to, customerId, currency)));
    }

    /** Invoices past their due date with a balance; most overdue first by default. */
    @GetMapping("/overdue")
    public ResponseEntity<ApiResponse<ReceivableReportingDtos.AgingPage<ReceivableReportingDtos.AgingInvoice>>> overdue(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOfDate,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String invoiceNumber,
            @RequestParam(required = false) String currency,
            @RequestParam(required = false) String agingBucket,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDirection) {
        return ResponseEntity.ok(ApiResponse.success("Overdue invoices retrieved.", service.overdue(service.filters(
                        asOfDate, customerId, currency, invoiceNumber, null, null, agingBucket, null, null, search),
                page, size, sortBy, sortDirection)));
    }
}
