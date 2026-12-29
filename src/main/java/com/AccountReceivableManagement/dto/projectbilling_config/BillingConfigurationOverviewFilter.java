package com.AccountReceivableManagement.dto.projectbilling_config;

import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus;
import lombok.Builder;
import lombok.Value;

import java.util.UUID;

/**
 * The Project Billing Setup overview's query: which configurations to return and
 * in what order. Every field is optional - a null means "do not filter on this".
 *
 * {@code sortKey} is the frontend's column key, not an entity path; the
 * repository maps it through a whitelist so a request can never order by an
 * arbitrary expression.
 */
@Value
@Builder
public class BillingConfigurationOverviewFilter {

    ApprovalStatus approvalStatus;

    BillingConfigurationStatus billingStatus;

    UUID clientId;

    UUID billingTypeId;

    /** Free text matched against project name, project code and client name. */
    String search;

    /** Column key: clientProject, billing, approvalStatus, configurationStatus, lastUpdated. */
    String sortKey;

    /** True for ascending; the default order is lastUpdated descending. */
    boolean ascending;

    public boolean hasSearch() {
        return search != null && !search.isBlank();
    }
}
