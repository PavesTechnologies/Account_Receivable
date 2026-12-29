package com.AccountReceivableManagement.controller.dashboard;

import com.AccountReceivableManagement.dto.centralizeddto.ApiResponse;
import com.AccountReceivableManagement.dto.dashboard.finance.ArFinanceOverviewDto;
import com.AccountReceivableManagement.dto.dashboard.finance.FinanceCustomerOptionDto;
import com.AccountReceivableManagement.security.AnyFinanceRole;
import com.AccountReceivableManagement.service_interface.dashboard.FinanceOverviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

/**
 * Accounts Receivable's feed for the cross-module Financial Overview dashboard.
 *
 * <p>The caller passes a resolved date range rather than a named period: the
 * dashboard offers monthly, quarterly, yearly and custom ranges and already
 * works out the calendar itself, so there is no reason to repeat that here.
 *
 * <p>Query parameters are taken as strings and validated here, so a bad value
 * returns a 400 with a clear message rather than a type-conversion 500.
 */
@RestController
@RequestMapping("/api/v1/finance-overview")
@RequiredArgsConstructor
public class FinanceOverviewController {

    private final FinanceOverviewService financeOverviewService;

    /**
     * AR flows, balances, ageing, trend and customer breakdown for one period.
     *
     * @param from        first day of the period, yyyy-MM-dd (required)
     * @param to          last day of the period, yyyy-MM-dd (required)
     * @param compareFrom first day of the comparison period; derived when absent
     * @param compareTo   last day of the comparison period; derived when absent
     * @param customerId  limit to one customer; all customers when absent
     * @param trendMinMonths least months the trend should cover, for the chart's run-up
     */
    @AnyFinanceRole
    @GetMapping("/ar")
    public ResponseEntity<ApiResponse<ArFinanceOverviewDto>> getArOverview(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String compareFrom,
            @RequestParam(required = false) String compareTo,
            @RequestParam(required = false) String customerId,
            @RequestParam(required = false) String trendMinMonths) {
        ArFinanceOverviewDto overview = financeOverviewService.getArOverview(
                parseDate(from, "from"),
                parseDate(to, "to"),
                parseDate(compareFrom, "compareFrom"),
                parseDate(compareTo, "compareTo"),
                parseUuid(customerId),
                parseCount(trendMinMonths));
        return ResponseEntity.ok(ApiResponse.<ArFinanceOverviewDto>builder()
                .success(true)
                .message("Financial overview AR section retrieved successfully.")
                .data(overview)
                .timestamp(LocalDateTime.now())
                .build());
    }

    /**
     * Customers for the dashboard's customer filter: active clients with issued
     * AR activity in the base currency, by current name, sorted by name.
     *
     * <p>The id is what {@code /ar} takes as {@code customerId}; the name is for
     * display and for the filter's own type-to-search. Names are neither unique
     * nor stable, so they are never used to identify a customer.
     */
    @AnyFinanceRole
    @GetMapping("/ar/customers")
    public ResponseEntity<ApiResponse<List<FinanceCustomerOptionDto>>> getCustomers() {
        List<FinanceCustomerOptionDto> customers = financeOverviewService.getCustomerOptions();
        return ResponseEntity.ok(ApiResponse.<List<FinanceCustomerOptionDto>>builder()
                .success(true)
                .message("Financial overview customers retrieved successfully.")
                .data(customers)
                .timestamp(LocalDateTime.now())
                .build());
    }

    static LocalDate parseDate(String value, String name) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(
                    "Invalid " + name + " '" + value + "'. Use the yyyy-MM-dd format.");
        }
    }

    static Integer parseCount(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(
                    "Invalid trendMinMonths '" + value + "'. Use a whole number.");
        }
    }

    static UUID parseUuid(String value) {
        if (value == null || value.isBlank() || "all".equalsIgnoreCase(value.trim())) return null;
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid customerId '" + value + "'. Expected a UUID.");
        }
    }
}
