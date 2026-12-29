package com.AccountReceivableManagement.dto.billing_data_acquisition;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingAcquisitionResultDto {

    private UUID billingConfigurationId;

    @Builder.Default
    private List<TimesheetDto> timesheets = new ArrayList<>();

    /** True when expenses were looked up in XMS for this acquisition (expense billing on). */
    private boolean expensesChecked;

    /** Validated client-billable expenses (XMS); empty when none or expense billing is off. */
    @Builder.Default
    private List<ExpenseLineDto> expenses = new ArrayList<>();

    /**
     * Approved timesheets TMS returned that were left out because another live
     * Billing Snapshot already claims them (incremental acquisition only).
     */
    private int alreadyClaimedTimesheetCount;

    /**
     * Those same timesheets, each with the snapshot that claims it and that snapshot's invoice if any -
     * so a caller can say which day is held by what, and whether the claim can still be released, rather
     * than only how many were left out.
     */
    @Builder.Default
    private List<BilledTimesheetDto> alreadyBilledTimesheets = new ArrayList<>();
}
