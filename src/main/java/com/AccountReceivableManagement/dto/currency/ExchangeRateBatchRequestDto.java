package com.AccountReceivableManagement.dto.currency;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExchangeRateBatchRequestDto {

    @NotBlank(message = "Source currency is required.")
    @Pattern(regexp = "^[A-Za-z]{3}$", message = "Source currency must be a 3-letter currency code.")
    /** The base currency (1 unit of it = {@code exchangeRate} units of the target). {@code baseCurrency} is accepted as an alias. */
    @com.fasterxml.jackson.annotation.JsonAlias("baseCurrency")
    private String sourceCurrency;

    /**
     * First day the rate is valid (inclusive), ISO {@code YYYY-MM-DD}. Required together with {@code effectiveTo}.
     */
    private LocalDate effectiveFrom;

    /** Last day the rate is valid (inclusive); on or after {@code effectiveFrom} (equal = a same-day rate). */
    private LocalDate effectiveTo;

    /**
     * Legacy single date, still accepted: given alone it means the one-day range {@code effectiveDate} to
     * {@code effectiveDate}. With {@code effectiveFrom} / {@code effectiveTo} it must be omitted or equal the start.
     */
    private LocalDate effectiveDate;

    @NotBlank(message = "Rate source is required.")
    private String rateSource;

    /** MANUAL (default) or AUTHORIZED_EXTERNAL_SOURCE (needs a source reference). {@code sourceType} is an alias. */
    @com.fasterxml.jackson.annotation.JsonAlias("sourceType")
    private String rateSourceType;

    private String sourceReference;

    private String remarks;

    @NotEmpty(message = "At least one exchange rate must be provided.")
    @Valid
    private List<ExchangeRateItemDto> rates;
}
