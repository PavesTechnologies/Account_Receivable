package com.AccountReceivableManagement.dto.dashboard.finance;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One customer's AR position: flows inside the selected period, and balances as
 * at the end of it.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FinanceCustomerRollupDto {

    private UUID id;
    private String name;

    /** Invoiced and collected inside the selected period. */
    private BigDecimal invoiced;
    private BigDecimal collected;

    /** Balances at the end of the selected period. */
    private BigDecimal outstanding;
    private BigDecimal overdue;
    /** Outstanding that is not yet past its due date. */
    private BigDecimal current;
    private long openCount;

    /** Days past due of this customer's oldest overdue invoice; 0 when none is overdue. */
    private int oldestOverdueDays;
    /** Mean days from invoice date to final payment, over invoices settled in the last year. Null when none. */
    private Integer avgDaysToPay;
    /** GOOD, WATCH or AT_RISK, from how much of the balance is overdue and how old it is. */
    private String risk;
}
