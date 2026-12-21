package com.AccountReceivableManagement.dto.projectbilling_config;

import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingContext;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One row of the Project Billing Setup overview list.
 *
 * Deliberately NOT {@link BillingConfigurationResponseDto}: that DTO carries the
 * whole configuration (fixed price / recurring / T&amp;M rate cards / milestone
 * schedules / change tracking), each of which costs extra queries per row. The
 * overview table only renders client, project, billing type, the two statuses and
 * the last-updated stamp, so this projection is built straight from a single
 * JPQL constructor expression - no lazy association is ever touched.
 *
 * The field names mirror {@code BillingConfigurationResponseDto} so the frontend's
 * existing {@code normalizeBillingConfiguration} maps a row without a second shape
 * to maintain.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingConfigurationSummaryDto {

    private UUID billingConfigurationId;

    private UUID clientId;

    private String clientName;

    /** PMS project id; null for a PRODUCT_SERVICE (standalone) configuration. */
    private Long projectId;

    private String projectName;

    private String projectCode;

    private UUID billingTypeId;

    private String billingTypeName;

    private String billingFrequencyName;

    private ApprovalStatus approvalStatus;

    private BillingConfigurationStatus billingStatus;

    private Boolean expenseBillingEligible;

    private BillingContext billingContext;

    private String productName;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
