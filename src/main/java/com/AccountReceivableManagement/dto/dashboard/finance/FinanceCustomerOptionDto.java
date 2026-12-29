package com.AccountReceivableManagement.dto.dashboard.finance;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * One entry in the dashboard's customer filter.
 *
 * <p>{@code name} is the client master's current name, shown in the dropdown
 * and matched against what the user types. {@code id} is what the dashboard
 * sends back when a customer is picked - names are neither unique nor stable,
 * so they never identify a customer.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FinanceCustomerOptionDto {

    private UUID id;
    private String name;
}
