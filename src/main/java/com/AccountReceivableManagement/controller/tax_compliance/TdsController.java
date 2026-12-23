package com.AccountReceivableManagement.controller.tax_compliance;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsReconciliationStatus;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TdsReconciliationService;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TdsSettlementService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

import static com.AccountReceivableManagement.controller.tax_compliance.TaxComplianceConfigurationController.created;
import static com.AccountReceivableManagement.controller.tax_compliance.TaxComplianceConfigurationController.ok;

/**
 * Customer TDS: settlement without (or after) a bank receipt, reversal, TDS receivable listing, Form 16A certificates,
 * Form 26AS / AIS import and reconciliation (Levels 5 and 7). TDS recorded together with a bank receipt goes through
 * the existing payment allocation endpoints ({@code AllocationLine.tds}).
 */
@RestController
@RequestMapping("/api/v1/tds")
@RequiredArgsConstructor
public class TdsController {

    private final TdsSettlementService settlement;
    private final TdsReconciliationService reconciliation;
    private final com.AccountReceivableManagement.service_Imple.collections.TdsFollowUpService followUps;

    @AnyFinanceRole
    @PostMapping("/deductions")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsDeductionView>> record(
            @Valid @RequestBody TaxComplianceDtos.TdsDeductionRequest request) {
        return created("Customer TDS recorded.", settlement.record(request));
    }

    @AnyFinanceRole
    @GetMapping("/deductions")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.TdsDeductionView>>> list(
            @RequestParam(required = false) UUID clientId, @RequestParam(required = false) String financialYear,
            @RequestParam(required = false) String quarter, @RequestParam(required = false) String sectionCode,
            @RequestParam(required = false) TdsDeductionStatus status,
            @RequestParam(required = false) TdsReconciliationStatus reconciliationStatus) {
        return ok("TDS receivable retrieved.", settlement.list(clientId, financialYear, quarter, sectionCode, status,
                reconciliationStatus));
    }

    @AnyFinanceRole
    @GetMapping("/deductions/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsDeductionView>> get(@PathVariable UUID id) {
        return ok("TDS deduction retrieved.", settlement.get(id));
    }

    @AnyFinanceRole
    @GetMapping("/deductions/{id}/history")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.AuditEventView>>> history(@PathVariable UUID id) {
        return ok("Reconciliation history retrieved.", settlement.history(id));
    }

    @AnyFinanceRole
    @PostMapping("/deductions/{id}/reversal")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsDeductionView>> reverse(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("Customer TDS reversed.", settlement.reverse(id, request.reason()));
    }

    /** Finance accepts a customer TDS claim (PENDING_ACCEPTANCE): it then settles the invoice. Maker-checker. */
    @AnyFinanceRole
    @PostMapping("/deductions/{id}/acceptance")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsDeductionView>> accept(
            @PathVariable UUID id, @Valid @RequestBody(required = false) TaxComplianceDtos.TdsAcceptanceRequest request) {
        return ok("Customer TDS claim accepted.", settlement.accept(id, request == null ? null : request.note()));
    }

    /** Finance rejects a customer TDS claim: it never settles the invoice. Maker-checker. */
    @AnyFinanceRole
    @PostMapping("/deductions/{id}/rejection")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsDeductionView>> reject(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("Customer TDS claim rejected.", settlement.reject(id, request.reason()));
    }

    @AnyFinanceRole
    @GetMapping("/deductions/{id}/follow-ups")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.TdsFollowUpView>>> deductionFollowUps(@PathVariable UUID id) {
        return ok("TDS follow-ups retrieved.", followUps.ofDeduction(id));
    }

    /** TDS verification follow-ups (certificate / tax credit / discrepancy) - separate from payment reminders. */
    @AnyFinanceRole
    @GetMapping("/follow-ups")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.TdsFollowUpView>>> followUps(
            @RequestParam(required = false) UUID clientId, @RequestParam(defaultValue = "false") boolean includeClosed) {
        return ok("TDS follow-ups retrieved.", followUps.list(clientId, includeClosed));
    }

    /** Raises missing and closes resolved TDS follow-ups for every deduction (idempotent). */
    @AnyFinanceRole
    @PostMapping("/follow-ups/sync")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsFollowUpSyncResult>> syncFollowUps() {
        return ok("TDS follow-ups synchronised.", followUps.syncAll());
    }

    @AnyFinanceRole
    @PostMapping(value = "/deductions/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsDeductionView>> addDocument(
            @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return ok("Supporting document added.", settlement.addDocument(id, file));
    }

    @AnyFinanceRole
    @PostMapping("/deductions/{id}/reconciliation")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsDeductionView>> reconcile(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ManualReconciliationRequest request) {
        return ok("Reconciliation status updated.", reconciliation.reconcileManually(id, request));
    }

    @AnyFinanceRole
    @GetMapping("/receivable-summary")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.TdsReceivableSummary>>> summary(
            @RequestParam(required = false) UUID clientId, @RequestParam(required = false) String financialYear) {
        return ok("TDS receivable summary retrieved.", settlement.summary(clientId, financialYear));
    }

    @AnyFinanceRole
    @GetMapping("/invoices/{invoiceId}/settlement")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.InvoiceSettlement>> invoiceSettlement(@PathVariable UUID invoiceId) {
        return ok("Invoice settlement retrieved.", settlement.invoiceSettlement(invoiceId));
    }

    // ------------------------------------------------------------ Form 16A

    @AnyFinanceRole
    @PostMapping("/certificates")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsCertificateView>> createCertificate(
            @Valid @RequestBody TaxComplianceDtos.TdsCertificateRequest request) {
        return created("TDS certificate recorded.", reconciliation.createCertificate(request));
    }

    @AnyFinanceRole
    @PostMapping("/certificates/{id}/deductions")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsCertificateView>> link(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.LinkDeductionsRequest request) {
        return ok("Deductions linked.", reconciliation.linkDeductions(id, request.tdsDeductionIds()));
    }

    @AnyFinanceRole
    @PostMapping(value = "/certificates/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsCertificateView>> uploadCertificate(
            @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return ok("TDS certificate (Form 131 / 16A) document added.", reconciliation.uploadCertificateDocument(id, file));
    }

    @AnyFinanceRole
    @GetMapping("/certificates")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.TdsCertificateView>>> certificates(
            @RequestParam(required = false) UUID clientId) {
        return ok("TDS certificates retrieved.", reconciliation.certificates(clientId));
    }

    // ------------------------------------------------------------ Form 26AS / AIS

    /** CSV with header {@value TdsReconciliationService#CSV_HEADER}; previewed, nothing reconciled yet. */
    @AnyFinanceRole
    @PostMapping(value = "/form26as/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<TaxComplianceDtos.Form26asImportView>> importFile(
            @RequestPart("file") MultipartFile file, @RequestParam String financialYear,
            @RequestParam(required = false) String sourceType) {
        return created("File imported for preview.", reconciliation.importFile(file, sourceType, financialYear));
    }

    @AnyFinanceRole
    @GetMapping("/form26as/imports")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.Form26asImportView>>> imports() {
        return ok("Imports retrieved.", reconciliation.imports());
    }

    @AnyFinanceRole
    @GetMapping("/form26as/imports/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.Form26asImportView>> getImport(@PathVariable UUID id) {
        return ok("Import retrieved.", reconciliation.getImport(id));
    }

    @AnyFinanceRole
    @PostMapping("/form26as/imports/{id}/confirm")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.Form26asImportView>> confirm(@PathVariable UUID id) {
        return ok("Import confirmed and reconciled.", reconciliation.confirmImport(id));
    }

    @AnyFinanceRole
    @PostMapping("/form26as/imports/{id}/discard")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.Form26asImportView>> discard(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("Import discarded.", reconciliation.discardImport(id, request.reason()));
    }

    @AnyFinanceRole
    @GetMapping("/form26as/unmatched")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.Form26asEntryView>>> unmatched() {
        return ok("Unmatched entries retrieved.", reconciliation.unmatchedEntries());
    }
}
