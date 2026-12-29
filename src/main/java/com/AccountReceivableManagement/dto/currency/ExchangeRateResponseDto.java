package com.AccountReceivableManagement.dto.currency;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * An exchange rate. {@code sourceCurrency} / {@code baseCurrency} are the same value (1 unit of base = {@code exchangeRate}
 * units of target), as are {@code exchangeRate} / {@code rate} and {@code status} / {@code approvalStatus}. {@code status}
 * is the real workflow state (DRAFT, PENDING_APPROVAL, APPROVED, REJECTED, INACTIVE); it used to be a constant
 * {@code "ACTIVE"}, and {@code isActive} is now true only for an APPROVED rate.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExchangeRateResponseDto {
    private String id;
    private String exchangeRateId;
    private String sourceCurrency;
    private String baseCurrency;
    private String targetCurrency;
    private BigDecimal exchangeRate;
    private BigDecimal rate;
    /** Start of the validity range (same value as {@code effectiveFrom}; kept for existing clients). */
    private LocalDate effectiveDate;
    /** First valid day (inclusive). */
    private LocalDate effectiveFrom;
    /** Last valid day (inclusive). */
    private LocalDate effectiveTo;
    private String rateSource;
    private String rateSourceType;
    private String sourceReference;
    private String remarks;
    private String status;
    private String approvalStatus;
    private Boolean isActive;
    private Integer revision;
    private String createdBy;
    private String submittedBy;
    private LocalDateTime submittedAt;
    private String approvedBy;
    private LocalDateTime approvedAt;
    private String rejectedBy;
    private LocalDateTime rejectedAt;
    private String rejectionReason;
    private String deactivatedBy;
    private LocalDateTime deactivatedAt;
    private String deactivationReason;
    /** Approved GST documents frozen with this rate; set on single-record reads only. */
    private Long frozenDocumentCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
