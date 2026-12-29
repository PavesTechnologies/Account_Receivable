package com.AccountReceivableManagement.dto.currency;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** Request/response contracts of the exchange-rate approval workflow (the currency pair of a rate never changes). */
public final class ExchangeRateWorkflowDtos {

    private ExchangeRateWorkflowDtos() {
    }

    /**
     * Corrects a DRAFT, PENDING_APPROVAL or REJECTED rate (it returns to DRAFT and must be submitted again). At most 8
     * decimals. {@code rateSourceType} defaults to MANUAL; AUTHORIZED_EXTERNAL_SOURCE needs a {@code sourceReference}.
     * {@code effectiveFrom} / {@code effectiveTo} are optional: both omitted keeps the current validity range; otherwise
     * both are required ({@code effectiveTo >= effectiveFrom}, inclusive).
     */
    public record UpdateRequest(
            @NotNull @DecimalMin(value = "0.00000001", message = "The exchange rate must be greater than zero.")
            BigDecimal exchangeRate,
            @NotBlank @Size(max = 255) String rateSource,
            @com.fasterxml.jackson.annotation.JsonAlias("sourceType") @Size(max = 30) String rateSourceType,
            @Size(max = 500) String sourceReference,
            @Size(max = 1000) String remarks,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {

        /** The contract before validity ranges: the range is kept. */
        public UpdateRequest(BigDecimal exchangeRate, String rateSource, String rateSourceType, String sourceReference,
                             String remarks) {
            this(exchangeRate, rateSource, rateSourceType, sourceReference, remarks, null, null);
        }
    }

    public record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    public record CommentRequest(@Size(max = 1000) String comment) {
    }

    public record AuditEventView(String action, String fromState, String toState, String note, String actorName,
                                 LocalDateTime occurredAt) {
    }
}
