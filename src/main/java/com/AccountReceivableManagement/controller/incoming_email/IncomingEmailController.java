package com.AccountReceivableManagement.controller.incoming_email;

import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.dto.incoming_email.IncomingEmailDtos;
import com.AccountReceivableManagement.entity_enums.incoming_email.EmailClassification;
import com.AccountReceivableManagement.entity_enums.incoming_email.IncomingEmailStatus;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.incoming_email.IncomingEmailService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Incoming client emails (Gmail IMAP): mailbox monitoring, the reply list and detail, authenticated attachment
 * download, retry of failed processing and Finance's manual review. Both finance roles.
 */
@RestController
@RequestMapping("/api/v1/incoming-emails")
@RequiredArgsConstructor
@AnyFinanceRole
public class IncomingEmailController {

    private final IncomingEmailService service;

    @GetMapping("/mailbox/status")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.MailboxStatus>> mailboxStatus() {
        return ResponseEntity.ok(ApiResponse.success("Mailbox status retrieved.", service.status()));
    }

    @PostMapping("/mailbox/test-connection")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.ConnectionTest>> testConnection() {
        IncomingEmailDtos.ConnectionTest result = service.testConnection();
        return ResponseEntity.ok(ApiResponse.success(
                result.connected() ? "Connected to the mailbox." : "Could not connect to the mailbox.", result));
    }

    /** Polls the mailbox now instead of waiting for the next scheduled poll. */
    @PostMapping("/mailbox/sync")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.SyncResult>> syncNow() {
        IncomingEmailDtos.SyncResult result = service.syncNow();
        return ResponseEntity.ok(ApiResponse.success(result.message(), result));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<IncomingEmailDtos.IncomingEmailSummary>>> list(
            @RequestParam(required = false) IncomingEmailStatus status,
            @RequestParam(required = false) EmailClassification classification,
            @RequestParam(required = false) UUID invoiceId,
            @RequestParam(defaultValue = "false") boolean includeIgnored,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(ApiResponse.success("Incoming emails retrieved.",
                service.list(status, classification, invoiceId, includeIgnored, limit)));
    }

    @GetMapping("/{incomingEmailId}")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.IncomingEmailDetail>> detail(@PathVariable UUID incomingEmailId) {
        return ResponseEntity.ok(ApiResponse.success("Incoming email retrieved.", service.detail(incomingEmailId)));
    }

    @GetMapping("/{incomingEmailId}/attachments/{attachmentId}")
    public ResponseEntity<byte[]> downloadAttachment(@PathVariable UUID incomingEmailId,
                                                     @PathVariable UUID attachmentId) {
        return file(service.downloadAttachment(incomingEmailId, attachmentId));
    }

    @PostMapping("/{incomingEmailId}/retry")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.IncomingEmailDetail>> retry(@PathVariable UUID incomingEmailId) {
        return ResponseEntity.ok(ApiResponse.success("Incoming email processed again.", service.retry(incomingEmailId)));
    }

    @PutMapping("/{incomingEmailId}/review")
    public ResponseEntity<ApiResponse<IncomingEmailDtos.IncomingEmailDetail>> review(
            @PathVariable UUID incomingEmailId, @Valid @RequestBody IncomingEmailDtos.ReviewRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Review recorded.", service.review(incomingEmailId, request)));
    }

    /** Download response shared by attachment endpoints: forced download, content type fixed by the server. */
    static ResponseEntity<byte[]> file(IncomingEmailService.StoredFile file) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(file.content());
    }
}
