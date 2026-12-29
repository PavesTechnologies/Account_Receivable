package com.AccountReceivableManagement.controller.projectbilling_config;

import com.AccountReceivableManagement.dto.centralizeddto.ApiResponse;
import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationAuditResponseDto;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationAuditService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * Read-only view of a billing configuration's audit trail: what changed on the configuration and on its child
 * records (T&amp;M rate cards, discount periods), who changed it and when.
 *
 * <p>Readable by either finance role - a Finance Manager reviewing an edit needs it as much as the Finance
 * Executive who made it - and there is no write endpoint: the trail is written only by the services that make
 * the changes, inside their own transaction.</p>
 */
@RestController
@RequestMapping("/api/billing-configurations")
@RequiredArgsConstructor
public class BillingConfigurationAuditController {

    private final BillingConfigurationAuditService billingConfigurationAuditService;

    /**
     * One page of the trail, newest entry first.
     *
     * @param entityType optional filter, e.g. {@code BILLING_TM_RATE_CARD} or {@code BILLING_CONFIGURATION}
     * @param entityId   optional filter on a single audited record, e.g. one rate card id
     */
    @AnyFinanceRole
    @GetMapping("/{billingConfigurationId}/audit")
    public ResponseEntity<ApiResponse<PagedResponse<BillingConfigurationAuditResponseDto>>> getAuditTrail(
            @PathVariable UUID billingConfigurationId,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) UUID entityId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {

        PagedResponse<BillingConfigurationAuditResponseDto> trail =
                billingConfigurationAuditService.getAuditTrail(
                        billingConfigurationId, entityType, entityId, page, size);

        return ResponseEntity.ok(
                ApiResponse.<PagedResponse<BillingConfigurationAuditResponseDto>>builder()
                        .success(true)
                        .message("Billing configuration audit trail retrieved successfully.")
                        .data(trail)
                        .build());
    }
}
