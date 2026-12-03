package com.AccountReceivableManagement.controller.billing_data_acquisition;

import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingSnapshotCreateRequestDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingSnapshotResponseDto;
import com.AccountReceivableManagement.dto.common.ApiResponse;
import com.AccountReceivableManagement.service_interface.billing_data_acquisition.BillingSnapshotService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import com.AccountReceivableManagement.security.ExecutiveOnly;

/**
 * REST Controller for Billing Snapshot operations.
 *
 * Story 2.1:
 * Creates a Billing Snapshot by acquiring billing data
 * for a Time & Material project.
 *
 * Controller Responsibility:
 * - Accept request
 * - Delegate to Service
 * - Return response
 *
 * No business logic should exist here.
 */
@RestController
@RequestMapping("/api/v1/billing-snapshots")
@RequiredArgsConstructor
public class BillingSnapshotController {

        private final BillingSnapshotService billingSnapshotService;

        /**
         * Creates a Billing Snapshot.
         *
         * Flow:
         * Request
         * ↓
         * Service
         * ↓
         * Integration
         * ↓
         * Strategy
         * ↓
         * Validator
         * ↓
         * Builder
         * ↓
         * Repository
         *
         * @param request Billing Snapshot request
         * @return Billing Snapshot response
         */
        @ExecutiveOnly
        @PostMapping
        public ResponseEntity<ApiResponse<BillingSnapshotResponseDto>> createBillingSnapshot(
                        @Valid @RequestBody BillingSnapshotCreateRequestDto request) {

                ApiResponse<BillingSnapshotResponseDto> response = billingSnapshotService
                                .createBillingSnapshot(request);

                return ResponseEntity.ok(response);
        }

        @ExecutiveOnly
        @GetMapping("/by-period")
        public ResponseEntity<ApiResponse<BillingSnapshotResponseDto>> getByProjectAndPeriod(
                        @RequestParam Long projectId,
                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate billingPeriodStart,
                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate billingPeriodEnd,
                        @RequestParam(required = false) java.util.UUID billingConfigurationId) {

                ApiResponse<BillingSnapshotResponseDto> response = billingSnapshotService
                                .getByProjectAndPeriod(projectId, billingPeriodStart, billingPeriodEnd,
                                                billingConfigurationId);

                return ResponseEntity.ok(response);
        }

        /**
         * Read-only history of one Billing Configuration's snapshots, including
         * those of a deactivated or expired configuration, which the Acquisition
         * Queue (ACTIVE configurations only) no longer lists.
         */
        @ExecutiveOnly
        @GetMapping
        public ResponseEntity<ApiResponse<java.util.List<BillingSnapshotResponseDto>>> getByBillingConfiguration(
                        @RequestParam java.util.UUID billingConfigurationId) {

                return ResponseEntity.ok(billingSnapshotService.getByBillingConfiguration(billingConfigurationId));
        }

        /**
         * Cancels an un-invoiced Billing Snapshot and releases the source records it
         * claimed, so a later snapshot - typically one under a replacement Billing
         * Configuration - can acquire them again.
         *
         * <p>Cancellation is refused outright if an invoice was already generated from
         * the snapshot, and is idempotent for one already cancelled.</p>
         */
        @ExecutiveOnly
        @PatchMapping("/{billingSnapshotId}/cancel")
        public ResponseEntity<ApiResponse<Void>> cancelBillingSnapshot(
                        @PathVariable java.util.UUID billingSnapshotId) {

                return ResponseEntity.ok(billingSnapshotService.cancelBillingSnapshot(billingSnapshotId));
        }

        /**
         * Read-only: what re-reading the source systems would change on a Billing Snapshot that has not been
         * taxed yet - lines added, removed and re-priced, with the resulting subtotal and total. Writes
         * nothing and claims nothing; the returned {@code confirmationToken} is what the confirm call below
         * requires.
         *
         * <p>A snapshot that is past {@code READY_FOR_TAX} or already invoiced is reported as
         * {@code refreshAllowed=false} with a reason (HTTP 200), not as an error.</p>
         */
        @ExecutiveOnly
        @GetMapping("/{billingSnapshotId}/refresh-preview")
        public ResponseEntity<ApiResponse<com.AccountReceivableManagement.dto.billing_data_acquisition.SnapshotRefreshPreviewDto>> previewSnapshotRefresh(
                        @PathVariable java.util.UUID billingSnapshotId) {

                return ResponseEntity.ok(billingSnapshotService.previewSnapshotRefresh(billingSnapshotId));
        }

        /**
         * Applies a previewed refresh to a not-yet-taxed Billing Snapshot: its lines and totals are replaced
         * in place, while its id, number, batch sequence, period and {@code READY_FOR_TAX} status stay as
         * they are, so tax calculation and invoicing then run unchanged.
         *
         * <p>Requires the {@code confirmationToken} from the preview, and refuses the refresh
         * ({@code success=false}, HTTP 200) if the source data moved since - nothing is changed then.</p>
         */
        @ExecutiveOnly
        @PostMapping("/{billingSnapshotId}/refresh")
        public ResponseEntity<ApiResponse<BillingSnapshotResponseDto>> confirmSnapshotRefresh(
                        @PathVariable java.util.UUID billingSnapshotId,
                        @Valid @RequestBody com.AccountReceivableManagement.dto.billing_data_acquisition.SnapshotRefreshConfirmRequestDto request) {

                return ResponseEntity.ok(billingSnapshotService.confirmSnapshotRefresh(billingSnapshotId,
                                request.getConfirmationToken()));
        }

}
