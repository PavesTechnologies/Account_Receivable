package com.AccountReceivableManagement.dto.dashboard.finance;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * Open receivables grouped by how far past their due date they are, as at the
 * end of the selected period. {@code minDays} 0 is the not-yet-due bucket.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FinanceAgingBucketDto {

    /** Stable identifier the frontend keys on: current, d30, d60, d90, d90p. */
    private String key;
    private String label;
    private int minDays;
    /** Null for the open-ended 90+ bucket. */
    private Integer maxDays;
    private BigDecimal amount;
    private long count;
}
