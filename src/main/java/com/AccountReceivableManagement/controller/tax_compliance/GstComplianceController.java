package com.AccountReceivableManagement.controller.tax_compliance;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ManagerOnly;
import com.AccountReceivableManagement.service_Imple.tax_compliance.GstReportingService;
import com.AccountReceivableManagement.service_Imple.tax_compliance.InvoiceTaxReviewService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.AccountReceivableManagement.controller.tax_compliance.TaxComplianceConfigurationController.created;
import static com.AccountReceivableManagement.controller.tax_compliance.TaxComplianceConfigurationController.ok;

/**
 * GST determination preview, invoice tax review (snapshot + expected TDS), Output GST register, summaries, export /
 * LUT validation and GSTR-1 return periods (Levels 3, 4 and 8). Recording a return as FILED is Finance Manager only.
 */
@RestController
@RequestMapping("/api/v1/gst")
@RequiredArgsConstructor
public class GstComplianceController {

    private final InvoiceTaxReviewService review;
    private final GstReportingService reporting;

    @AnyFinanceRole
    @PostMapping("/preview")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TaxPreview>> preview(
            @Valid @RequestBody TaxComplianceDtos.TaxPreviewRequest request) {
        return ok("Tax preview calculated.", review.preview(request));
    }

    @AnyFinanceRole
    @PostMapping("/invoices/{invoiceId}/review")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.InvoiceTaxReview>> reviewInvoice(@PathVariable UUID invoiceId) {
        return ok("Invoice tax review refreshed.", review.review(invoiceId));
    }

    @AnyFinanceRole
    @GetMapping("/invoices/{invoiceId}/review")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.InvoiceTaxReview>> getReview(@PathVariable UUID invoiceId) {
        return ok("Invoice tax review retrieved.", review.get(invoiceId));
    }

    @AnyFinanceRole
    @GetMapping("/output-register")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.OutputGstRegister>> outputRegister(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String gstin, @RequestParam(required = false) UUID clientId) {
        return ok("Output GST register retrieved.", reporting.outputRegister(fromDate, toDate, gstin, clientId));
    }

    @AnyFinanceRole
    @GetMapping("/summary/customers")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.GstTotals>>> customerSummary(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String gstin) {
        return ok("Customer-wise GST summary retrieved.", reporting.customerSummary(fromDate, toDate, gstin));
    }

    @AnyFinanceRole
    @GetMapping("/summary/sac")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.GstTotals>>> sacSummary(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) String gstin) {
        return ok("SAC-wise GST summary retrieved.", reporting.sacSummary(fromDate, toDate, gstin));
    }

    @AnyFinanceRole
    @GetMapping("/export-checks")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.ExportInvoiceCheck>>> exportChecks(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate) {
        return ok("Export / SEZ invoices validated.", reporting.exportChecks(fromDate, toDate));
    }

    @AnyFinanceRole
    @PostMapping("/returns")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstReturnPeriodView>> openPeriod(
            @Valid @RequestBody TaxComplianceDtos.GstReturnPeriodRequest request) {
        return created("GSTR-1 period opened.", reporting.openPeriod(request));
    }

    @AnyFinanceRole
    @GetMapping("/returns")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.GstReturnPeriodView>>> periods() {
        return ok("GST return periods retrieved.", reporting.periods());
    }

    @AnyFinanceRole
    @GetMapping("/returns/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstReturnPeriodView>> getPeriod(@PathVariable UUID id) {
        return ok("GST return period retrieved.", reporting.getPeriod(id));
    }

    @AnyFinanceRole
    @PostMapping("/returns/{id}/prepare")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstReturnPeriodView>> prepare(@PathVariable UUID id) {
        return ok("GSTR-1 prepared.", reporting.prepare(id));
    }

    @AnyFinanceRole
    @PostMapping("/returns/{id}/validate")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstReturnPeriodView>> validate(@PathVariable UUID id) {
        return ok("GSTR-1 validated.", reporting.validate(id));
    }

    @ManagerOnly
    @PostMapping("/returns/{id}/filing")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstReturnPeriodView>> markFiled(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.GstReturnFilingRequest request) {
        return ok("GSTR-1 filing recorded.", reporting.markFiled(id, request));
    }
}
