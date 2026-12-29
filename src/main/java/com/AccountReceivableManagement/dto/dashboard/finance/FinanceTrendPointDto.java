package com.AccountReceivableManagement.dto.dashboard.finance;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/** One calendar month of AR activity: what was invoiced and what came in. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FinanceTrendPointDto {

    /** yyyy-MM */
    private String month;
    private BigDecimal invoiced;
    private BigDecimal collected;
    private long invoiceCount;
    /** True when the month is still running, so its figures are not final. */
    private boolean partial;
    /** True when the month falls inside the selected period, rather than being run-up context. */
    private boolean selected;
}
