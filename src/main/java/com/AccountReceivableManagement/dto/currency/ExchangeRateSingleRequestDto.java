package com.AccountReceivableManagement.dto.currency;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExchangeRateSingleRequestDto {

    @NotBlank(message = "Source currency is required.")
    @Pattern(regexp = "^[A-Za-z]{3}$", message = "Source currency must be a 3-letter currency code.")
    /** The base currency (1 unit of it = {@code exchangeRate} units of the target). {@code baseCurrency} is accepted as an alias. */
    @com.fasterxml.jackson.annotation.JsonAlias("baseCurrency")
    private String sourceCurrency;

    @NotBlank(message = "Target currency is required.")
    @Pattern(regexp = "^[A-Za-z]{3}$", message = "Target currency must be a 3-letter currency code.")
    private String targetCurrency;

    private BigDecimal exchangeRate;
    private BigDecimal rate;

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

    /** Ignored: a new rate is always created as a DRAFT and becomes usable only after approval. */
    private String status;
    private String notes;
    /** MANUAL (default) or AUTHORIZED_EXTERNAL_SOURCE (needs a source reference). {@code sourceType} is an alias. */
    @com.fasterxml.jackson.annotation.JsonAlias("sourceType")
    private String rateSourceType;
    /** Reference / evidence supporting the rate. */
    private String sourceReference;
    private String remarks;

    public String getEffectiveRemarks() {
        return remarks != null ? remarks : notes;
    }

    public BigDecimal getEffectiveRate() {
        return exchangeRate != null ? exchangeRate : rate;
    }
}
