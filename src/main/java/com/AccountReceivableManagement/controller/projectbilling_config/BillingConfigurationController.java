package com.AccountReceivableManagement.controller.projectbilling_config;

import com.AccountReceivableManagement.dto.centralizeddto.ApiResponse;
import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.projectbilling_config.*;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.security.ExecutiveOnly;
import com.AccountReceivableManagement.security.ManagerOnly;

@RestController
@RequestMapping("/api/billing-configurations")
@RequiredArgsConstructor

public class BillingConfigurationController {
    private final BillingConfigurationService billingConfigurationService;

    @ExecutiveOnly
    @PostMapping
    public ResponseEntity<ApiResponse<BillingConfigurationResponseDto>> create(
            @Valid @RequestBody BillingConfigurationRequestDto request) {

        BillingConfigurationResponseDto response =
                billingConfigurationService.create(request);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.<BillingConfigurationResponseDto>builder()
                        .success(true)
                        .message("Billing configuration created successfully.")
                        .data(response)
                        .build());
    }

    @ExecutiveOnly
    @PutMapping("/{billingConfigurationId}")
    public ResponseEntity<ApiResponse<BillingConfigurationResponseDto>> update(
            @PathVariable UUID billingConfigurationId,
            @Valid @RequestBody BillingConfigurationRequestDto request) {

        BillingConfigurationResponseDto response =
                billingConfigurationService.updateBillingConfiguration(billingConfigurationId, request);

        return ResponseEntity.ok(ApiResponse.<BillingConfigurationResponseDto>builder()
                .success(true)
                .message("Billing configuration updated successfully.")
                .data(response)
                .build());
    }

    @ExecutiveOnly
    @PostMapping("/preview-schedule")
    public ResponseEntity<ApiResponse<List<BillingPeriodDto>>> previewSchedule(
            @Valid @RequestBody BillingSchedulePreviewRequest request) {

        List<BillingPeriodDto> response =
                billingConfigurationService.previewSchedule(request);

        return ResponseEntity.ok(
                ApiResponse.<List<BillingPeriodDto>>builder()
                        .success(true)
                        .message("Billing schedule preview generated successfully.")
                        .data(response)
                        .build());
    }

    @ExecutiveOnly
    @GetMapping("/project/{projectId}")
    public ResponseEntity<ApiResponse<BillingConfigurationResponseDto>> getApprovedByProjectId(
            @PathVariable Long projectId) {

        BillingConfigurationResponseDto response =
                billingConfigurationService.getApprovedByProjectId(projectId);

        return ResponseEntity.ok(ApiResponse.<BillingConfigurationResponseDto>builder()
                .success(true)
                .message("Billing configuration retrieved successfully.")
                .data(response)
                .build());
    }

    @ManagerOnly
    @PutMapping("/{billingConfigurationId}/approve")
    public ResponseEntity<ApiResponse<BillingConfigurationResponseDto>> approve(
            @PathVariable UUID billingConfigurationId) {

        return ResponseEntity.ok(
                ApiResponse.<BillingConfigurationResponseDto>builder()
                        .success(true)
                        .message("Billing Configuration approved successfully.")
                        .data(billingConfigurationService.approve(billingConfigurationId))
                        .build());
    }

    @ExecutiveOnly
    @GetMapping("/clients")
    public ResponseEntity<ApiResponse<List<ClientResponseDto>>> getClients() {

        return ResponseEntity.ok(
                ApiResponse.<List<ClientResponseDto>>builder()
                        .success(true)
                        .message("Clients fetched successfully.")
                        .data(billingConfigurationService.getClients())
                        .build());
    }

    @AnyFinanceRole
    @GetMapping("/projects/{clientId}")
    public ResponseEntity<ApiResponse<List<ProjectResponseDto>>> getProjects(
            @PathVariable UUID clientId) {

        return ResponseEntity.ok(
                ApiResponse.<List<ProjectResponseDto>>builder()
                        .success(true)
                        .message("Projects fetched successfully.")
                        .data(billingConfigurationService.getProjects(clientId))
                        .build());
    }

    @AnyFinanceRole
    @GetMapping("/{billingConfigurationId}")
    public ResponseEntity<BillingConfigurationResponseDto> getBillingConfiguration(
            @PathVariable UUID billingConfigurationId) {

        return ResponseEntity.ok(
                billingConfigurationService.getBillingConfiguration(billingConfigurationId));
    }

    @AnyFinanceRole
    @GetMapping
    public ResponseEntity<List<BillingConfigurationResponseDto>> getAllBillingConfigurations() {

        return ResponseEntity.ok(
                billingConfigurationService.getAllBillingConfigurations());
    }

    /** Rows per page when the caller does not ask for a size. */
    static final int DEFAULT_OVERVIEW_PAGE_SIZE = 10;

    /** Upper bound on {@code size}, so one request cannot ask for the whole table. */
    static final int MAX_OVERVIEW_PAGE_SIZE = 100;

    /**
     * One page of the Project Billing Setup overview list.
     *
     * Every filter is optional and they combine with AND:
     * {@code approvalStatus} (DRAFT, PENDING_APPROVAL, APPROVED, REJECTED),
     * {@code billingStatus} (ACTIVE, INACTIVE, EXPIRED), {@code clientId},
     * {@code billingTypeId} and {@code search} (project name, project code,
     * client name or product name, case-insensitive). A blank value or the
     * literal {@code ALL} means "do not filter on this", so the frontend can pass
     * its dropdown value straight through. An {@code approvalStatus} or
     * {@code billingStatus} that is not a known value is rejected with 400 rather
     * than silently ignored.
     *
     * {@code sort} is a column key - clientProject, billing, approvalStatus,
     * configurationStatus or lastUpdated - and {@code direction} is asc or desc;
     * anything else falls back to most-recently-updated first. {@code page} is
     * zero-based and {@code size} is clamped to {@value #MAX_OVERVIEW_PAGE_SIZE}.
     *
     * The rows are a lightweight projection, not the full configuration: use
     * {@code GET /api/billing-configurations/{id}} for one record's detail.
     */
    @AnyFinanceRole
    @GetMapping("/overview")
    public ResponseEntity<ApiResponse<PagedResponse<BillingConfigurationSummaryDto>>> getBillingConfigurationOverview(
            @RequestParam(name = "approvalStatus", required = false) String approvalStatus,
            @RequestParam(name = "billingStatus", required = false) String billingStatus,
            @RequestParam(name = "clientId", required = false) String clientId,
            @RequestParam(name = "billingTypeId", required = false) String billingTypeId,
            @RequestParam(name = "search", required = false) String search,
            @RequestParam(name = "sort", required = false) String sort,
            @RequestParam(name = "direction", defaultValue = "desc") String direction,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "" + DEFAULT_OVERVIEW_PAGE_SIZE) int size) {

        BillingConfigurationOverviewFilter filter = BillingConfigurationOverviewFilter.builder()
                .approvalStatus(parseEnum(ApprovalStatus.class, approvalStatus, "approvalStatus"))
                .billingStatus(parseEnum(BillingConfigurationStatus.class, billingStatus, "billingStatus"))
                .clientId(parseUuid(clientId, "clientId"))
                .billingTypeId(parseUuid(billingTypeId, "billingTypeId"))
                .search(isFilterAbsent(search) ? null : search.trim())
                .sortKey(isFilterAbsent(sort) ? null : sort.trim())
                .ascending("asc".equalsIgnoreCase(direction))
                .build();

        PagedResponse<BillingConfigurationSummaryDto> data =
                billingConfigurationService.getBillingConfigurationOverview(
                        filter,
                        Math.max(page, 0),
                        Math.min(Math.max(size, 1), MAX_OVERVIEW_PAGE_SIZE));

        return ResponseEntity.ok(
                ApiResponse.<PagedResponse<BillingConfigurationSummaryDto>>builder()
                        .success(true)
                        .message("Billing configurations retrieved successfully.")
                        .data(data)
                        .build());
    }

    /**
     * The overview's KPI counts and filter options, across every configuration -
     * the numbers the paged list above can no longer supply, since it only ever
     * returns one page. Fetched once per load, not once per page turn.
     */
    @AnyFinanceRole
    @GetMapping("/overview/stats")
    public ResponseEntity<ApiResponse<BillingConfigurationOverviewStatsDto>> getBillingConfigurationOverviewStats() {

        return ResponseEntity.ok(
                ApiResponse.<BillingConfigurationOverviewStatsDto>builder()
                        .success(true)
                        .message("Billing configuration overview statistics retrieved successfully.")
                        .data(billingConfigurationService.getBillingConfigurationOverviewStats())
                        .build());
    }

    /** True when the caller left a filter out, blank, or set it to the UI's "ALL". */
    private static boolean isFilterAbsent(String value) {
        return value == null || value.isBlank() || "ALL".equalsIgnoreCase(value.trim());
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, String parameterName) {
        if (isFilterAbsent(value)) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Unsupported " + parameterName + ": " + value);
        }
    }

    private static UUID parseUuid(String value, String parameterName) {
        if (isFilterAbsent(value)) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Unsupported " + parameterName + ": " + value);
        }
    }

    @AnyFinanceRole
    @PatchMapping("/{billingConfigurationId}/deactivate")
    public ResponseEntity<ApiResponse<String>> deactivateBillingConfiguration(
            @PathVariable UUID billingConfigurationId) {

        billingConfigurationService
                .deactivateBillingConfiguration(billingConfigurationId);

        return ResponseEntity.ok(
                ApiResponse.<String>builder()
                        .success(true)
                        .message("Billing Configuration deactivated successfully.")
                        .data("SUCCESS")
                        .build());
    }

    @ManagerOnly
    @PutMapping("/{billingConfigurationId}/reject")
    public ResponseEntity<ApiResponse<BillingConfigurationResponseDto>> reject(
            @PathVariable UUID billingConfigurationId,
            @Valid @RequestBody BillingConfigurationRejectRequestDto request) {

        return ResponseEntity.ok(
                ApiResponse.<BillingConfigurationResponseDto>builder()
                        .success(true)
                        .message("Billing Configuration rejected successfully.")
                        .data(
                                billingConfigurationService.reject(
                                        billingConfigurationId,
                                        request))
                        .build());
    }


    @ExecutiveOnly
    @DeleteMapping("/{billingConfigurationId}")
    public ResponseEntity<ApiResponse<Void>> deleteBillingConfiguration(
            @PathVariable UUID billingConfigurationId) {

        billingConfigurationService.deleteBillingConfiguration(
                billingConfigurationId);

        return ResponseEntity.ok(
                ApiResponse.<Void>builder()
                        .success(true)
                        .message("Billing Configuration deleted successfully.")
                        .build()
        );
    }
    
    @ExecutiveOnly
    @PostMapping("/draft")
    public ResponseEntity<ApiResponse<BillingConfigurationDraftResponseDto>> createDraft(
            @Valid @RequestBody BillingConfigurationDraftRequestDto request) {

        BillingConfigurationDraftResponseDto response =
                billingConfigurationService.createDraft(request);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(
                        ApiResponse.<BillingConfigurationDraftResponseDto>builder()
                                .success(true)
                                .message(
                                        "Billing configuration draft initialized successfully.")
                                .data(response)
                                .build()
                );
    }

    @ExecutiveOnly
    @PutMapping("/{billingConfigurationId}/draft")
    public ResponseEntity<ApiResponse<BillingConfigurationDraftResponseDto>> saveDraft(
            @PathVariable UUID billingConfigurationId,
            @Valid @RequestBody BillingConfigurationDraftRequestDto request) {

        BillingConfigurationDraftResponseDto response =
                billingConfigurationService.saveDraft(
                        billingConfigurationId,
                        request);

        return ResponseEntity.ok(
                ApiResponse.<BillingConfigurationDraftResponseDto>builder()
                        .success(true)
                        .message("Billing configuration draft saved successfully.")
                        .data(response)
                        .build()
        );
    }

    @ExecutiveOnly
    @PutMapping("/{billingConfigurationId}/submit")
    public ResponseEntity<ApiResponse<BillingConfigurationResponseDto>>
    submitForApproval(
            @PathVariable UUID billingConfigurationId) {

        return ResponseEntity.ok(
                ApiResponse.<BillingConfigurationResponseDto>builder()
                        .success(true)
                        .message(
                                "Billing Configuration submitted for approval successfully.")
                        .data(
                                billingConfigurationService
                                        .submitForApproval(
                                                billingConfigurationId))
                        .build()
        );
    }

    @ManagerOnly
    @GetMapping("/pending-approvals")
    public ResponseEntity<ApiResponse<List<BillingConfigurationResponseDto>>>
    getPendingApprovals() {

        return ResponseEntity.ok(
                ApiResponse.<List<BillingConfigurationResponseDto>>builder()
                        .success(true)
                        .message("Pending billing configuration approvals fetched successfully.")
                        .data(billingConfigurationService.getPendingApprovals())
                        .build()
        );
    }

    @AnyFinanceRole
    @GetMapping("/available-projects")
    public ResponseEntity<ApiResponse<List<ProjectResponseDto>>> getAvailableProjectsForNewConfiguration(
            @RequestParam UUID clientId) {

        return ResponseEntity.ok(
                ApiResponse.<List<ProjectResponseDto>>builder()
                        .success(true)
                        .message("Available projects for new billing configuration fetched successfully.")
                        .data(billingConfigurationService.getAvailableProjectsForNewConfiguration(clientId))
                        .build()
        );
    }

}
