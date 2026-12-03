package com.AccountReceivableManagement.controller.collections;

import com.AccountReceivableManagement.dto.collections.CollectionsDtos;
import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_Imple.collections.FollowUpEmailService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Customer emails from a follow-up: composer context, explicit send through the existing SMTP service, and the sent
 * email history with linked customer replies. Replies themselves are processed on the Email Response page
 * ({@code /api/v1/incoming-emails}).
 */
@RestController
@RequestMapping("/api/v1/receivables/customer-follow-ups")
@RequiredArgsConstructor
@AnyFinanceRole
public class CustomerFollowUpEmailController {

    private final FollowUpEmailService service;

    @GetMapping("/{followUpId}/email-context")
    public ResponseEntity<ApiResponse<CollectionsDtos.EmailContext>> emailContext(@PathVariable UUID followUpId) {
        return ResponseEntity.ok(ApiResponse.success("Email context retrieved.", service.context(followUpId)));
    }

    /** Sends the composed email. 200 with sendingStatus SENT/SIMULATED, or FAILED with a reason (never a false success). */
    @PostMapping("/{followUpId}/send-email")
    public ResponseEntity<ApiResponse<CollectionsDtos.CommunicationView>> sendEmail(
            @PathVariable UUID followUpId, @Valid @RequestBody CollectionsDtos.SendEmailRequest request) {
        CollectionsDtos.CommunicationView result = service.send(followUpId, request);
        String message = switch (result.sendingStatus()) {
            case "SENT" -> "Email sent to the mail provider.";
            case "SIMULATED" -> "Email delivery simulated (local-demo); nothing was sent.";
            case "FAILED" -> "The email could not be sent; it can be sent again.";
            default -> "The email is being sent.";
        };
        return ResponseEntity.ok(ApiResponse.success(message, result));
    }

    @GetMapping("/{followUpId}/communications")
    public ResponseEntity<ApiResponse<List<CollectionsDtos.CommunicationView>>> communications(
            @PathVariable UUID followUpId) {
        return ResponseEntity.ok(ApiResponse.success("Follow-up communications retrieved.",
                service.communications(followUpId)));
    }
}
