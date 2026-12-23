package com.AccountReceivableManagement.entity.currency;

import com.AccountReceivableManagement.entity_enums.currency.ExchangeRateSourceType;
import com.AccountReceivableManagement.entity_enums.currency.ExchangeRateStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One Finance-maintained exchange rate: {@code rate} units of {@code targetCurrency} per 1 unit of
 * {@code sourceCurrency}, valid from {@code effectiveFrom} to {@code effectiveTo}, both days inclusive (a same-day rate
 * has {@code effectiveFrom == effectiveTo}). {@code effective_date} is kept as the start of the range (always equal to
 * {@code effectiveFrom}) so the historical unique key and every row created before V37 keep working: a row without
 * {@code effective_from / effective_to} reads as the one-day range of its {@code effective_date}.
 * <p>
 * There is at most one row per (source, target, start date), and the approval workflow refuses an APPROVED range that
 * overlaps another APPROVED range of the same pair, so at most one approved rate applies to any date. A correction is
 * the same row going
 * APPROVED -> INACTIVE (Finance Manager) -> DRAFT (reopened, {@code revision} + 1) -> approved again, with every step
 * in the audit history. An APPROVED row is never edited.
 * <p>
 * Only {@link ExchangeRateStatus#APPROVED} rates are used by any calculation. Rows that predate the approval workflow
 * (V32) are APPROVED with their original approver; the column defaults make that true even where Hibernate adds the
 * columns itself.
 */
@Entity
@Table(name = "currency_exchange_rate",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_currency_exchange_rate_pair_date",
                columnNames = {"source_currency", "target_currency", "effective_date"}),
        indexes = {
                @Index(name = "idx_currency_exchange_rate_lookup",
                        columnList = "source_currency, target_currency, status, effective_date"),
                @Index(name = "idx_currency_exchange_rate_range",
                        columnList = "source_currency, target_currency, status, effective_from, effective_to")})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExchangeRateRecord {

    @Id
    @Column(name = "exchange_rate_id", length = 36, nullable = false, updatable = false)
    private String id;

    @Column(name = "source_currency", length = 10, nullable = false)
    private String sourceCurrency;

    @Column(name = "target_currency", length = 10, nullable = false)
    private String targetCurrency;

    /** Units of target currency per 1 unit of source currency. */
    @Column(name = "rate", precision = 19, scale = 8, nullable = false)
    private BigDecimal rate;

    /** The start of the validity range (mirrors {@link #effectiveFrom}; kept for the unique key and older rows). */
    @Column(name = "effective_date", nullable = false)
    private LocalDate effectiveDate;

    /**
     * First day the rate is valid (inclusive). Nullable in the schema only because rows written before V37 have no
     * value until its backfill runs; {@link #getEffectiveFrom()} then falls back to {@code effective_date}.
     */
    @Column(name = "effective_from")
    private LocalDate effectiveFrom;

    /** Last day the rate is valid (inclusive); never before {@link #effectiveFrom}. Same fallback as above. */
    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    /** Where the rate came from (publication, treasury memo, provider name). */
    @Column(name = "rate_source", length = 255, nullable = false)
    private String rateSource;

    @Enumerated(EnumType.STRING)
    @Column(name = "rate_source_type", nullable = false, length = 30,
            columnDefinition = "VARCHAR(30) NOT NULL DEFAULT 'MANUAL'")
    private ExchangeRateSourceType rateSourceType;

    /** Reference / evidence supporting the rate (circular number, URL, file reference). */
    @Column(name = "source_reference", length = 500)
    private String sourceReference;

    @Column(name = "remarks", length = 1000)
    private String remarks;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20) NOT NULL DEFAULT 'APPROVED'")
    private ExchangeRateStatus status;

    /** Bumped each time an INACTIVE rate is reopened for correction; a GST snapshot records the revision it used. */
    @Column(name = "revision", nullable = false, columnDefinition = "INT NOT NULL DEFAULT 1")
    private Integer revision;

    /** The maker: whoever last created or edited it (the checker must be someone else). */
    @Column(name = "created_by", length = 100)
    private String createdBy;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "submitted_by", length = 100)
    private String submittedBy;

    @Column(name = "submitted_by_user_id")
    private Long submittedByUserId;

    @Column(name = "submitted_at")
    private LocalDateTime submittedAt;

    /** Set only while APPROVED (cleared when the rate is deactivated; the audit history keeps who approved it). */
    @Column(name = "approved_by", length = 100)
    private String approvedBy;

    @Column(name = "approved_by_user_id")
    private Long approvedByUserId;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "rejected_by", length = 100)
    private String rejectedBy;

    @Column(name = "rejected_at")
    private LocalDateTime rejectedAt;

    @Column(name = "rejection_reason", length = 1000)
    private String rejectionReason;

    @Column(name = "deactivated_by", length = 100)
    private String deactivatedBy;

    @Column(name = "deactivated_at")
    private LocalDateTime deactivatedAt;

    @Column(name = "deactivation_reason", length = 1000)
    private String deactivationReason;

    @Version
    @Column(name = "version", nullable = false, columnDefinition = "BIGINT NOT NULL DEFAULT 0")
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void onCreate() {
        if (id == null) {
            id = UUID.randomUUID().toString();
        }
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        if (updatedAt == null) {
            updatedAt = createdAt;
        }
        if (revision == null) {
            revision = 1;
        }
        if (rateSourceType == null) {
            rateSourceType = ExchangeRateSourceType.MANUAL;
        }
        syncEffectiveRange();
        validate();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
        syncEffectiveRange();
        validate();
    }

    /**
     * {@code effectiveFrom} is authoritative; a row given only {@code effectiveDate} (older callers, rows from before V37)
     * becomes the one-day range of that date. {@code effective_date} always ends up equal to the start of the range.
     */
    void syncEffectiveRange() {
        if (effectiveFrom == null) {
            effectiveFrom = effectiveDate;
        }
        if (effectiveTo == null) {
            effectiveTo = effectiveFrom;
        }
        effectiveDate = effectiveFrom;
    }

    /** First valid day; {@code effective_date} for a row written before V37 (no write is needed to read it). */
    public LocalDate getEffectiveFrom() {
        return effectiveFrom != null ? effectiveFrom : effectiveDate;
    }

    /** Last valid day (inclusive); the start date for a row written before V37 (a one-day rate). */
    public LocalDate getEffectiveTo() {
        return effectiveTo != null ? effectiveTo : getEffectiveFrom();
    }

    /** True when {@code date} lies within the validity range, both ends inclusive. */
    public boolean covers(LocalDate date) {
        LocalDate from = getEffectiveFrom();
        LocalDate to = getEffectiveTo();
        return date != null && from != null && to != null && !date.isBefore(from) && !date.isAfter(to);
    }

    /** True when the two validity ranges share at least one day (inclusive ranges). */
    public boolean overlaps(LocalDate otherFrom, LocalDate otherTo) {
        LocalDate from = getEffectiveFrom();
        LocalDate to = getEffectiveTo();
        return from != null && to != null && otherFrom != null && otherTo != null
                && !from.isAfter(otherTo) && !otherFrom.isAfter(to);
    }

    /** Rejects rows that could be ambiguous or unusable as a rate. */
    void validate() {
        if (!isCurrencyCode(sourceCurrency) || !isCurrencyCode(targetCurrency)) {
            throw new IllegalStateException("Exchange rate currencies must be upper-case ISO codes (e.g. INR, USD).");
        }
        if (sourceCurrency.equals(targetCurrency)) {
            throw new IllegalStateException("Exchange rate source and target currency must differ.");
        }
        if (rate == null || rate.signum() <= 0) {
            throw new IllegalStateException("Exchange rate must be positive.");
        }
        if (getEffectiveFrom() == null || getEffectiveTo() == null) {
            throw new IllegalStateException("Exchange rate effective from and effective to dates are required.");
        }
        if (getEffectiveTo().isBefore(getEffectiveFrom())) {
            throw new IllegalStateException("Exchange rate effective to date cannot be before its effective from date.");
        }
        if (rateSource == null || rateSource.isBlank()) {
            throw new IllegalStateException("Exchange rate source is required.");
        }
        if (status == null) {
            throw new IllegalStateException("Exchange rate status is required (rates are never approved implicitly).");
        }
        if (status == ExchangeRateStatus.APPROVED
                && (approvedBy == null || approvedBy.isBlank() || approvedAt == null)) {
            throw new IllegalStateException("An approved exchange rate needs its approver and approval time.");
        }
    }

    public boolean isApproved() {
        return status == ExchangeRateStatus.APPROVED;
    }

    private static boolean isCurrencyCode(String code) {
        return code != null && code.matches("[A-Z]{3}");
    }
}
