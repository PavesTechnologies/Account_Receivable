package com.AccountReceivableManagement.service_interface.dashboard;

import com.AccountReceivableManagement.dto.dashboard.finance.ArFinanceOverviewDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceCustomerOptionDto;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Accounts Receivable's slice of the cross-module Financial Overview dashboard.
 *
 * <p>Distinct from {@link ArDashboardService}, which serves the AR module's own
 * operational dashboard: that one is a work queue carrying money per currency,
 * this one is a finance-wide position in a single base currency.
 */
public interface FinanceOverviewService {

    /**
     * @param from      first day of the selected period
     * @param to        last day of the selected period
     * @param compareFrom first day of the comparison period; derived from the
     *                    selected period's length when null
     * @param compareTo last day of the comparison period; derived when null
     * @param clientId  limit to one customer, or null for all
     * @param trendMinMonths least months the trend should cover, so the chart
     *                       keeps its run-up of context; null uses the default
     */
    ArFinanceOverviewDto getArOverview(LocalDate from, LocalDate to,
                                       LocalDate compareFrom, LocalDate compareTo,
                                       UUID clientId, Integer trendMinMonths);

    /**
     * Customers that can be chosen in the dashboard's filter: active clients
     * that have issued AR activity in the base currency, under their current
     * name, one entry each. Every option leads to a populated dashboard, so a
     * client stays out of the list until their first invoice is approved.
     */
    List<FinanceCustomerOptionDto> getCustomerOptions();
}
