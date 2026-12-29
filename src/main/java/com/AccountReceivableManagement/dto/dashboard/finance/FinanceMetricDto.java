package com.AccountReceivableManagement.dto.dashboard.finance;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * One figure for the selected period, with the same figure for the comparison
 * period and the change between them.
 *
 * <p>Amounts are in the dashboard's base currency only (see
 * {@link ArFinanceOverviewDto#getCurrency()}); nothing here is converted.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FinanceMetricDto {

    private BigDecimal current;
    private BigDecimal prior;
    /** Percentage change from prior to current. Null when prior is zero, where a change has no meaning. */
    private BigDecimal changePct;
    private long count;
    private long priorCount;

    /** Builds a metric, working out the percentage change. */
    public static FinanceMetricDto of(BigDecimal current, BigDecimal prior, long count, long priorCount) {
        BigDecimal now = scale(current);
        BigDecimal before = scale(prior);
        return FinanceMetricDto.builder()
                .current(now)
                .prior(before)
                .changePct(changePct(now, before))
                .count(count)
                .priorCount(priorCount)
                .build();
    }

    /** A metric with no comparison, for figures that are a snapshot of today only. */
    public static FinanceMetricDto ofCurrent(BigDecimal current, long count) {
        return FinanceMetricDto.builder().current(scale(current)).count(count).build();
    }

    private static BigDecimal changePct(BigDecimal current, BigDecimal prior) {
        if (prior == null || prior.signum() == 0) return null;
        return current.subtract(prior)
                .multiply(BigDecimal.valueOf(100))
                .divide(prior.abs(), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal scale(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }
}
