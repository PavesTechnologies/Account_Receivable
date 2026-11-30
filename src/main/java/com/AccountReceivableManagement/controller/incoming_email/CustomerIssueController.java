package com.AccountReceivableManagement.controller.incoming_email;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity_enums.incoming_email.CustomerIssueStatus;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ManagerOnly;
import com.AccountReceivableManagement.service_Imple.incoming_email.CustomerIssueService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

/**
 * Invoice-linked customer issues raised by client replies: investigation (assign, status, notes, documents), the
 * resolution (record, Finance Manager approval, send through the existing SMTP service) and closing.
 */
@RestController
@RequestMapping("/api/v1/customer-issues")
@RequiredArgsConstructor
public class CustomerIssueController {

    private final CustomerIssueService service;

    @AnyFinanceRole
    @GetMapping
    public ResponseEntity<ApiResponse<List<IncomingEmailDtos.CustomerIssueSummary>>> list(
            @RequestParam(required = false) CustomerIssueStatus status,
            @RequestParam(required = false) UUID invoiceId,
            @RequestParam(required = false) Long assignedTo,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(ApiResponse.success("Customer issues retrieved.",
                service.list(status, invoiceId, assignedTo, limit)));
    }

    @AnyFinanceRole
    @GetMapping("/{issueId}")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> detail(@PathVariable UUID issueId) {
        return ResponseEntity.ok(ApiResponse.success("Customer issue retrieved.", service.detail(issueId)));
    }

    @AnyFinanceRole
    @PutMapping("/{issueId}/assign")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> assign(
            @PathVariable UUID issueId, @Valid @RequestBody IncomingEmailDtos.AssignRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Issue assigned.", service.assign(issueId, request)));
    }

    @AnyFinanceRole
    @PatchMapping("/{issueId}")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> update(
            @PathVariable UUID issueId, @Valid @RequestBody IncomingEmailDtos.UpdateRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Issue updated.", service.update(issueId, request)));
    }

    @AnyFinanceRole
    @PostMapping("/{issueId}/notes")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> addNote(
            @PathVariable UUID issueId, @Valid @RequestBody IncomingEmailDtos.NoteRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Note added.", service.addNote(issueId, request)));
    }

    @AnyFinanceRole
    @PostMapping(value = "/{issueId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> addDocument(
            @PathVariable UUID issueId,
            @RequestPart("file") MultipartFile file,
            @RequestParam(defaultValue = "false") boolean includeInResponse) {
        return ResponseEntity.ok(ApiResponse.success("Document added.",
                service.addDocument(issueId, file, includeInResponse)));
    }

    @AnyFinanceRole
    @GetMapping("/{issueId}/documents/{documentId}")
    public ResponseEntity<byte[]> downloadDocument(@PathVariable UUID issueId, @PathVariable UUID documentId) {
        return IncomingEmailController.file(service.downloadDocument(issueId, documentId));
    }

    @AnyFinanceRole
    @PutMapping("/{issueId}/resolution")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> recordResolution(
            @PathVariable UUID issueId, @Valid @RequestBody IncomingEmailDtos.ResolutionRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Resolution recorded.", service.recordResolution(issueId, request)));
    }

    @ManagerOnly
    @PostMapping("/{issueId}/resolution/approve")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> approveResolution(@PathVariable UUID issueId) {
        return ResponseEntity.ok(ApiResponse.success("Resolution approved.", service.approveResolution(issueId)));
    }

    @AnyFinanceRole
    @PostMapping("/{issueId}/send-response")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> sendResponse(@PathVariable UUID issueId) {
        IncomingEmailDtos.CustomerIssueDetail detail = service.sendResponse(issueId);
        boolean sent = detail.issue().resolutionStatus()
                == com.AccountReceivableManagement.entity_enums.incoming_email.IssueResolutionStatus.RESPONSE_SENT;
        return ResponseEntity.ok(sent
                ? ApiResponse.success("Resolution sent to the client.", detail)
                : ApiResponse.<IncomingEmailDtos.CustomerIssueDetail>builder().success(false)
                .message("The resolution could not be sent; it can be sent again.").data(detail).build());
    }

    @AnyFinanceRole
    @PostMapping("/{issueId}/close")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.CustomerIssueDetail>> close(
            @PathVariable UUID issueId, @Valid @RequestBody(required = false) IncomingEmailDtos.CloseRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Issue closed.", service.close(issueId, request)));
    }
}
