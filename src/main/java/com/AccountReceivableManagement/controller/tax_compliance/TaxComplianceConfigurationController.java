package com.AccountReceivableManagement.controller.tax_compliance;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ManagerOnly;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailService;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TaxAuditService;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TaxComplianceConfigurationService;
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
 * Tax configuration (Level 1) and customer tax profiles (Level 2). Either finance role creates and corrects drafts
 * (saved PENDING_APPROVAL); approval, rejection, deactivation and LUT verification are Finance Manager only, and the
 * services enforce the configured permissions and maker-checker.
 */
@RestController
@RequestMapping("/api/v1/tax")
@RequiredArgsConstructor
public class TaxComplianceConfigurationController {

    private final TaxComplianceConfigurationService service;
    private final TaxAuditService audit;

    // ------------------------------------------------------------ TDS sections

    @AnyFinanceRole
    @PostMapping("/tds-sections")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsSectionView>> createTdsSection(
            @Valid @RequestBody TaxComplianceDtos.TdsSectionRequest request) {
        return created("TDS section submitted for approval.", service.createTdsSection(request));
    }

    @AnyFinanceRole
    @PutMapping("/tds-sections/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsSectionView>> updateTdsSection(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.TdsSectionRequest request) {
        return ok("TDS section resubmitted for approval.", service.updateTdsSection(id, request));
    }

    /** Validates a TDS section master file (rows read from Excel / CSV by the browser); nothing is saved. */
    @AnyFinanceRole
    @PostMapping("/tds-sections/import/preview")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsSectionImportResult>> previewTdsSectionImport(
            @Valid @RequestBody TaxComplianceDtos.TdsSectionImportRequest request) {
        return ok("TDS section file validated.", service.previewTdsSectionImport(request));
    }

    /** Imports the file: NEW rows are created PENDING_APPROVAL, duplicates skipped; any error row refuses the file. */
    @AnyFinanceRole
    @PostMapping("/tds-sections/import")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsSectionImportResult>> importTdsSections(
            @Valid @RequestBody TaxComplianceDtos.TdsSectionImportRequest request) {
        return created("TDS sections imported and submitted for approval.", service.importTdsSections(request));
    }

    @AnyFinanceRole
    @GetMapping("/tds-sections")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.TdsSectionView>>> listTdsSections() {
        return ok("TDS sections retrieved.", service.listTdsSections());
    }

    @AnyFinanceRole
    @GetMapping("/tds-sections/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsSectionView>> getTdsSection(@PathVariable UUID id) {
        return ok("TDS section retrieved.", service.getTdsSection(id));
    }

    @ManagerOnly
    @PostMapping("/tds-sections/{id}/approve")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsSectionView>> approveTdsSection(
            @PathVariable UUID id, @Valid @RequestBody(required = false) TaxComplianceDtos.CommentRequest request) {
        return ok("TDS section approved.", service.approveTdsSection(id, comment(request)));
    }

    @ManagerOnly
    @PostMapping("/tds-sections/{id}/reject")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsSectionView>> rejectTdsSection(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("TDS section rejected.", service.rejectTdsSection(id, request.reason()));
    }

    @ManagerOnly
    @PostMapping("/tds-sections/{id}/deactivate")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.TdsSectionView>> deactivateTdsSection(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("TDS section deactivated.", service.deactivateTdsSection(id, request.reason()));
    }

    // ------------------------------------------------------------ GST registrations

    @AnyFinanceRole
    @PostMapping("/gst-registrations")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRegistrationView>> createRegistration(
            @Valid @RequestBody TaxComplianceDtos.GstRegistrationRequest request) {
        return created("GST registration submitted for approval.", service.createRegistration(request));
    }

    @AnyFinanceRole
    @PutMapping("/gst-registrations/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRegistrationView>> updateRegistration(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.GstRegistrationRequest request) {
        return ok("GST registration resubmitted for approval.", service.updateRegistration(id, request));
    }

    @AnyFinanceRole
    @GetMapping("/gst-registrations")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.GstRegistrationView>>> listRegistrations() {
        return ok("GST registrations retrieved.", service.listRegistrations());
    }

    @ManagerOnly
    @PostMapping("/gst-registrations/{id}/approve")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRegistrationView>> approveRegistration(
            @PathVariable UUID id, @Valid @RequestBody(required = false) TaxComplianceDtos.CommentRequest request) {
        return ok("GST registration approved.", service.approveRegistration(id, comment(request)));
    }

    @ManagerOnly
    @PostMapping("/gst-registrations/{id}/reject")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRegistrationView>> rejectRegistration(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("GST registration rejected.", service.rejectRegistration(id, request.reason()));
    }

    @ManagerOnly
    @PostMapping("/gst-registrations/{id}/deactivate")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRegistrationView>> deactivateRegistration(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("GST registration deactivated.", service.deactivateRegistration(id, request.reason()));
    }

    // ------------------------------------------------------------ SAC codes and GST rates

    @AnyFinanceRole
    @PostMapping("/sac-codes")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.SacCodeView>> createSacCode(
            @Valid @RequestBody TaxComplianceDtos.SacCodeRequest request) {
        return created("SAC submitted for approval.", service.createSacCode(request));
    }

    @AnyFinanceRole
    @GetMapping("/sac-codes")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.SacCodeView>>> listSacCodes() {
        return ok("SAC codes retrieved.", service.listSacCodes());
    }

    @ManagerOnly
    @PostMapping("/sac-codes/{id}/approve")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.SacCodeView>> approveSacCode(
            @PathVariable UUID id, @Valid @RequestBody(required = false) TaxComplianceDtos.CommentRequest request) {
        return ok("SAC approved.", service.approveSacCode(id, comment(request)));
    }

    @ManagerOnly
    @PostMapping("/sac-codes/{id}/reject")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.SacCodeView>> rejectSacCode(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("SAC rejected.", service.rejectSacCode(id, request.reason()));
    }

    @AnyFinanceRole
    @PostMapping("/gst-rates")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRateView>> createGstRate(
            @Valid @RequestBody TaxComplianceDtos.GstRateRequest request) {
        return created("GST rate submitted for approval.", service.createGstRate(request));
    }

    @AnyFinanceRole
    @PutMapping("/gst-rates/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRateView>> updateGstRate(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.GstRateRequest request) {
        return ok("GST rate resubmitted for approval.", service.updateGstRate(id, request));
    }

    @AnyFinanceRole
    @GetMapping("/gst-rates")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.GstRateView>>> listGstRates() {
        return ok("GST rates retrieved.", service.listGstRates());
    }

    @ManagerOnly
    @PostMapping("/gst-rates/{id}/approve")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRateView>> approveGstRate(
            @PathVariable UUID id, @Valid @RequestBody(required = false) TaxComplianceDtos.CommentRequest request) {
        return ok("GST rate approved.", service.approveGstRate(id, comment(request)));
    }

    @ManagerOnly
    @PostMapping("/gst-rates/{id}/reject")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRateView>> rejectGstRate(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("GST rate rejected.", service.rejectGstRate(id, request.reason()));
    }

    @ManagerOnly
    @PostMapping("/gst-rates/{id}/deactivate")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.GstRateView>> deactivateGstRate(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("GST rate deactivated.", service.deactivateGstRate(id, request.reason()));
    }

    // ------------------------------------------------------------ LUT

    @AnyFinanceRole
    @PostMapping("/luts")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.LutView>> createLut(@Valid @RequestBody TaxComplianceDtos.LutRequest request) {
        return created("LUT submitted for approval.", service.createLut(request));
    }

    @AnyFinanceRole
    @PutMapping("/luts/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.LutView>> updateLut(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.LutRequest request) {
        return ok("LUT resubmitted for approval.", service.updateLut(id, request));
    }

    @AnyFinanceRole
    @PostMapping(value = "/luts/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<TaxComplianceDtos.LutView>> uploadLutDocument(
            @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return ok("LUT document added.", service.uploadLutDocument(id, file));
    }

    /** LUTs with validity / expiry state (VALID, EXPIRING_SOON, EXPIRED, NOT_YET_VALID, NOT_USABLE). */
    @AnyFinanceRole
    @GetMapping("/luts")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.LutView>>> listLuts() {
        return ok("LUTs retrieved.", service.listLuts());
    }

    @AnyFinanceRole
    @GetMapping("/luts/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.LutView>> getLut(@PathVariable UUID id) {
        return ok("LUT retrieved.", service.getLut(id));
    }

    @ManagerOnly
    @PostMapping("/luts/{id}/verification")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.LutView>> verifyLut(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.LutVerificationRequest request) {
        return ok("LUT verification recorded.", service.verifyLut(id, request));
    }

    @ManagerOnly
    @PostMapping("/luts/{id}/approve")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.LutView>> approveLut(
            @PathVariable UUID id, @Valid @RequestBody(required = false) TaxComplianceDtos.CommentRequest request) {
        return ok("LUT approved.", service.approveLut(id, comment(request)));
    }

    @ManagerOnly
    @PostMapping("/luts/{id}/reject")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.LutView>> rejectLut(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("LUT rejected.", service.rejectLut(id, request.reason()));
    }

    @ManagerOnly
    @PostMapping("/luts/{id}/deactivate")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.LutView>> deactivateLut(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("LUT deactivated.", service.deactivateLut(id, request.reason()));
    }

    // ------------------------------------------------------------ customer tax profiles

    @AnyFinanceRole
    @PostMapping("/customer-profiles")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.CustomerTaxProfileView>> createProfile(
            @Valid @RequestBody TaxComplianceDtos.CustomerTaxProfileRequest request) {
        return created("Customer tax profile submitted for approval.", service.createProfile(request));
    }

    @AnyFinanceRole
    @PutMapping("/customer-profiles/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.CustomerTaxProfileView>> updateProfile(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.CustomerTaxProfileRequest request) {
        return ok("Customer tax profile resubmitted for approval.", service.updateProfile(id, request));
    }

    @AnyFinanceRole
    @PostMapping(value = "/customer-profiles/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<TaxComplianceDtos.CustomerTaxProfileView>> uploadProfileDocument(
            @PathVariable UUID id, @RequestPart("file") MultipartFile file) {
        return ok("Supporting document added.", service.uploadProfileDocument(id, file));
    }

    @AnyFinanceRole
    @GetMapping("/customer-profiles")
    public ResponseEntity<ApiResponse<List<TaxComplianceDtos.CustomerTaxProfileView>>> listProfiles(
            @RequestParam(required = false) UUID clientId) {
        return ok("Customer tax profiles retrieved.", service.listProfiles(clientId));
    }

    @AnyFinanceRole
    @GetMapping("/customer-profiles/{id}")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.CustomerTaxProfileView>> getProfile(@PathVariable UUID id) {
        return ok("Customer tax profile retrieved.", service.getProfile(id));
    }

    @ManagerOnly
    @PostMapping("/customer-profiles/{id}/approve")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.CustomerTaxProfileView>> approveProfile(
            @PathVariable UUID id, @Valid @RequestBody(required = false) TaxComplianceDtos.CommentRequest request) {
        return ok("Customer tax profile approved.", service.approveProfile(id, comment(request)));
    }

    @ManagerOnly
    @PostMapping("/customer-profiles/{id}/reject")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.CustomerTaxProfileView>> rejectProfile(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("Customer tax profile rejected.", service.rejectProfile(id, request.reason()));
    }

    @ManagerOnly
    @PostMapping("/customer-profiles/{id}/deactivate")
    public ResponseEntity<ApiResponse<TaxComplianceDtos.CustomerTaxProfileView>> deactivateProfile(
            @PathVariable UUID id, @Valid @RequestBody TaxComplianceDtos.ReasonRequest request) {
        return ok("Customer tax profile deactivated.", service.deactivateProfile(id, request.reason()));
    }

    // ------------------------------------------------------------ documents

    @AnyFinanceRole
    @GetMapping("/documents/{documentId}")
    public ResponseEntity<byte[]> download(@PathVariable UUID documentId) {
        IncomingEmailService.StoredFile file = audit.download(documentId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(file.content());
    }

    static String comment(TaxComplianceDtos.CommentRequest request) {
        return request != null ? request.comment() : null;
    }

    static <T> ResponseEntity<ApiResponse<T>> ok(String message, T data) {
        return ResponseEntity.ok(ApiResponse.success(message, data));
    }

    static <T> ResponseEntity<ApiResponse<T>> created(String message, T data) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(message, data));
    }
}
