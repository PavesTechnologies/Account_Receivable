package com.AccountReceivableManagement.dto.billing_data_acquisition;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * An approved timesheet of a billing period that acquisition left out because a live Billing Snapshot
 * already claims it, with the work facts needed to show it beside the period's newly billable days and
 * the {@link BilledSourceClaimDto claim} that explains why it is not available.
 *
 * <p>A billing period routinely holds some days already billed and some not: the unclaimed days are
 * acquired as a further batch of the same period. This is the other half of that picture, so a week can
 * be rendered day by day - billed, in flight, or available - instead of as a bare count.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BilledTimesheetDto {

    private String sourceReferenceId;
    private Long resourceId;
    private String employee;
    private LocalDate workDate;
    private BigDecimal hours;

    /** Which snapshot holds it, and whether that snapshot has been invoiced or sent. */
    private BilledSourceClaimDto claim;
}
