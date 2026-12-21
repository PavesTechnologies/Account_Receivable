package com.AccountReceivableManagement.dto.projectbilling_config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

/**
 * The Project Billing Setup overview's headline numbers and filter options,
 * over <em>every</em> configuration rather than the page currently on screen.
 *
 * The list endpoint only returns one page, so the KPI tiles, the status tabs and
 * the Client / Billing type dropdowns can no longer be derived from the rows the
 * table holds. They come from here instead - a handful of grouped aggregate
 * queries, fetched once per load rather than once per page turn.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class BillingConfigurationOverviewStatsDto {

    /** Every configuration, whatever its status. */
    private long total;

    // --- approval pipeline ------------------------------------------------
    private long draft;
    private long pendingApproval;
    private long approved;
    private long rejected;

    // --- configuration health --------------------------------------------
    private long active;
    private long inactive;
    private long expired;

    /** Configurations tied to a PMS project (the "Enterprise" source chip). */
    private long projectBased;

    /** Configurations with no project - product / service billing ("Standalone"). */
    private long standalone;

    private long expenseBillingEligible;

    /** Distinct clients across all configurations. */
    private long clients;

    /** Billing type mix, highest count first. */
    private List<BillingTypeCount> billingTypes;

    /** Every client that owns at least one configuration, for the Client filter. */
    private List<ClientOption> clientOptions;

    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class BillingTypeCount {
        private UUID billingTypeId;
        private String billingTypeName;
        private long count;
    }

    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class ClientOption {
        private UUID clientId;
        private String clientName;
    }
}
