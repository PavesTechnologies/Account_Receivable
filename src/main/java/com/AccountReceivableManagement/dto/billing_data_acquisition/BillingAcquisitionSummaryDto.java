package com.AccountReceivableManagement.dto.billing_data_acquisition;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * One row of the paginated Billing Data Acquisition listing
 * ({@code GET /api/billing-data-acquisition}).
 *
 * Deliberately narrower than {@link BillingDataAcquisitionResponseDto}: only the
 * columns the listing table renders, so the page query does not have to resolve
 * currency, frequency or billing-period data it would not show.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingAcquisitionSummaryDto {

    /** Billing configuration primary key. */
    private UUID billingConfigurationId;

    /** Client display name. */
    private String clientName;

    /** Project display name. */
    private String projectName;

    /**
     * Project code as stored on {@code project_master_reference.project_code}.
     *
     * Unlike {@link BillingDataAcquisitionResponseDto#getProjectCode()}, which
     * synthesises a legacy {@code PRJ-{id}} string, this is the real column and is
     * null when the column is null. Serialized explicitly as null (not omitted) so
     * the frontend can rely on the key being present.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    private String projectCode;

    /** Billing type name from billing_type_master (e.g. "Timesheet Based"). */
    private String billingType;

    /**
     * Where this configuration stands in the billing period that is open now
     * ({@link com.AccountReceivableManagement.entity_enums.billing_data_acquisition.AcquisitionViewStatus}
     * name): NOT_ACQUIRED, READY, PARTIALLY_READY, INVOICED, SENT, or
     * PERIOD_UNAVAILABLE.
     *
     * <p>Derived at read time from the current period, the acquisition record
     * for that period (if any) and that batch's invoice. It is deliberately not
     * the stored {@code billing_acquisition.status}, which describes one batch
     * and would otherwise keep reporting READY for a period that was billed and
     * sent weeks ago. A configuration with no record for the current period
     * reads NOT_ACQUIRED again, without any row being reset.
     */
    private String status;

    /**
     * The billing period this {@code status} is about: the latest period that
     * has started as of today. Null when it cannot be derived (see
     * PERIOD_UNAVAILABLE).
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    private AcquisitionPeriodDto currentPeriod;

    /**
     * The single action the console should offer for {@code currentPeriod}
     * ({@link com.AccountReceivableManagement.entity_enums.billing_data_acquisition.AcquisitionNextAction}
     * name), so the mapping from status to button lives in one place.
     */
    private String nextAction;

    /**
     * The most recent period of this configuration that produced an invoice,
     * with that invoice's live status. Null until the first invoice exists.
     * Serialized explicitly as null so the frontend can rely on the key.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    private LastBilledDto lastBilled;
}
