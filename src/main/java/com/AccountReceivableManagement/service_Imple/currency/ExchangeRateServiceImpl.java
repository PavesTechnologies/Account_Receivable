package com.AccountReceivableManagement.service_Imple.currency;

import com.AccountReceivableManagement.dto.currency.ExchangeRateBatchRequestDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateItemDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateResponseDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateSingleRequestDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateWorkflowDtos;
import com.AccountReceivableManagement.entity.currency.ExchangeRateRecord;
import com.AccountReceivableManagement.entity_enums.currency.ExchangeRateSourceType;
import com.AccountReceivableManagement.entity_enums.currency.ExchangeRateStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.currency.ExchangeRateRecordRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TaxAuditService;
import com.AccountReceivableManagement.service_interface.currency.ExchangeRateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Exchange-rate master with a maker-checker workflow (see {@link ExchangeRateStatus}).
 * <ul>
 *   <li>The Finance Executive creates / corrects / submits / reopens; a Finance Manager other than the maker (and other
 *       than whoever submitted it) approves, rejects (reason required) or deactivates. Nothing is created approved.</li>
 *   <li>An APPROVED rate is never edited or overwritten. A wrong approved rate is deactivated and reopened (same row,
 *       {@code revision} + 1) and approved again; every step is in the audit history, and GST documents already frozen
 *       keep the rate, revision and value they used.</li>
 *   <li>Only APPROVED rates are looked up ({@link CurrencyConversionService}); pending, rejected, inactive, draft and
 *       future-dated rates are never used.</li>
 *   <li>Every rate has a validity range {@code effectiveFrom} to {@code effectiveTo}, both days inclusive (equal = a
 *       same-day rate). Approved ranges of the same base / target pair never overlap: checked when a rate is submitted
 *       and again, under a lock on the pair's rows, when it is approved, so concurrent approvals cannot both succeed.
 *       Consecutive ranges (one ends the day before the next starts) are allowed.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExchangeRateServiceImpl implements ExchangeRateService {

    /** DECIMAL(19,8): 11 integer digits, 8 decimals. */
    private static final BigDecimal MAX_RATE = new BigDecimal("100000000000");
    private static final int MAX_RATE_DECIMALS = 8;

    private final ExchangeRateRecordRepository repository;
    private final CurrencyConversionService conversion;
    private final FinancialActionAuthorizer authorizer;
    private final TaxAuditService audit;

    // ================================================================ create

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<ExchangeRateResponseDto> createBatch(ExchangeRateBatchRequestDto request) {
        Actor actor = authorizer.requirePermission(FinancialAction.EXCHANGE_RATE_MAINTENANCE);
        if (request == null) {
            throw new IllegalArgumentException("Batch request cannot be null.");
        }
        String sourceCurrency = CurrencyConversionService.requireCurrency(request.getSourceCurrency(), "Source");
        EffectiveRange range = EffectiveRange.of(request.getEffectiveFrom(), request.getEffectiveTo(), request.getEffectiveDate());
        LocalDate effectiveDate = range.from();
        String rateSource = request.getRateSource();
        if (rateSource == null || rateSource.isBlank()) {
            throw new IllegalArgumentException("Rate source is required.");
        }
        List<ExchangeRateItemDto> items = request.getRates();
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("At least one exchange rate must be provided.");
        }
        ExchangeRateSourceType type = sourceType(request.getRateSourceType());
        String reference = blankToNull(request.getSourceReference());
        requireReferenceForExternal(type, reference);

        Set<String> seenTargets = new HashSet<>();
        for (ExchangeRateItemDto item : items) {
            if (item == null) {
                throw new IllegalArgumentException("Rate entry cannot be null.");
            }
            String target = CurrencyConversionService.requireCurrency(item.getTargetCurrency(), "Target");
            if (sourceCurrency.equals(target)) {
                throw new GlobalExceptionHandler.ValidationException("Target currency (" + target
                        + ") must differ from source currency (" + sourceCurrency + "); a same-currency rate is always 1.000000 "
                        + "and is never stored.");
            }
            if (!seenTargets.add(target)) {
                throw new IllegalArgumentException("Duplicate target currency in batch: " + target + ".");
            }
            requireValidRate(item.getEffectiveRate(), target);
            var existing = repository.findBySourceCurrencyAndTargetCurrencyAndEffectiveDate(sourceCurrency, target, effectiveDate);
            if (existing.isPresent()) {
                throw duplicate(sourceCurrency, target, effectiveDate, existing.get());
            }
        }

        LocalDateTime now = LocalDateTime.now();
        List<ExchangeRateRecord> records = new ArrayList<>();
        for (ExchangeRateItemDto item : items) {
            records.add(ExchangeRateRecord.builder()
                    .id(UUID.randomUUID().toString())
                    .sourceCurrency(sourceCurrency)
                    .targetCurrency(CurrencyConversionService.requireCurrency(item.getTargetCurrency(), "Target"))
                    .rate(item.getEffectiveRate())
                    .effectiveDate(range.from())
                    .effectiveFrom(range.from())
                    .effectiveTo(range.to())
                    .rateSource(rateSource.trim())
                    .rateSourceType(type)
                    .sourceReference(reference)
                    .remarks(trim(request.getRemarks(), 1000))
                    .status(ExchangeRateStatus.DRAFT)
                    .revision(1)
                    .createdBy(actor.label())
                    .createdByUserId(actor.userId())
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
        }
        List<ExchangeRateRecord> saved;
        try {
            saved = repository.saveAll(records);
            repository.flush();
        } catch (DataIntegrityViolationException ex) {
            throw translateIntegrityFailure(ex, "save", sourceCurrency, effectiveDate);
        }
        for (ExchangeRateRecord r : saved) {
            record(r, "CREATED", null, r.getStatus(), "Draft " + r.getSourceCurrency() + " -> " + r.getTargetCurrency()
                    + " " + r.getRate().stripTrailingZeros().toPlainString() + " effective " + describe(r)
                    + " (" + r.getRateSource() + ")", actor);
        }
        log.info("[ExchangeRateDraftsSaved] sourceCurrency={} effectiveFrom={} effectiveTo={} count={}", sourceCurrency,
                range.from(), range.to(), saved.size());
        return saved.stream().map(r -> toDto(r, false)).collect(Collectors.toList());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExchangeRateResponseDto createSingle(ExchangeRateSingleRequestDto request) {
        if (request == null) {
            throw new IllegalArgumentException("Request cannot be null.");
        }
        ExchangeRateItemDto item = ExchangeRateItemDto.builder()
                .targetCurrency(request.getTargetCurrency())
                .exchangeRate(request.getEffectiveRate())
                .build();
        ExchangeRateBatchRequestDto batch = ExchangeRateBatchRequestDto.builder()
                .sourceCurrency(request.getSourceCurrency())
                .effectiveDate(request.getEffectiveDate())
                .effectiveFrom(request.getEffectiveFrom())
                .effectiveTo(request.getEffectiveTo())
                .rateSource(request.getRateSource())
                .rateSourceType(request.getRateSourceType())
                .sourceReference(request.getSourceReference())
                .remarks(request.getEffectiveRemarks())
                .rates(Collections.singletonList(item))
                .build();
        return createBatch(batch).get(0);
    }

    // ================================================================ workflow

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExchangeRateResponseDto update(String id, ExchangeRateWorkflowDtos.UpdateRequest request) {
        Actor actor = authorizer.requirePermission(FinancialAction.EXCHANGE_RATE_MAINTENANCE);
        ExchangeRateRecord r = load(id);
        if (r.getStatus() == ExchangeRateStatus.APPROVED || r.getStatus() == ExchangeRateStatus.INACTIVE) {
            throw new GlobalExceptionHandler.ValidationException("A " + r.getStatus() + " exchange rate cannot be edited. "
                    + (r.getStatus() == ExchangeRateStatus.APPROVED
                    ? "An approved rate is never changed: a Finance Manager can deactivate it, then it can be reopened for correction."
                    : "Reopen it first (it then needs approval again)."));
        }
        requireValidRate(request.exchangeRate(), r.getTargetCurrency());
        ExchangeRateSourceType type = request.rateSourceType() == null ? r.getRateSourceType() : sourceType(request.rateSourceType());
        String reference = request.sourceReference() == null ? r.getSourceReference() : blankToNull(request.sourceReference());
        requireReferenceForExternal(type, reference);
        String change = "rate " + plain(r.getRate()) + " -> " + plain(request.exchangeRate());
        if (request.effectiveFrom() != null || request.effectiveTo() != null) {
            EffectiveRange range = EffectiveRange.of(request.effectiveFrom(), request.effectiveTo(), null);
            if (!range.from().equals(r.getEffectiveFrom())) {
                var existing = repository.findBySourceCurrencyAndTargetCurrencyAndEffectiveDate(
                        r.getSourceCurrency(), r.getTargetCurrency(), range.from());
                if (existing.isPresent() && !existing.get().getId().equals(r.getId())) {
                    throw duplicate(r.getSourceCurrency(), r.getTargetCurrency(), range.from(), existing.get());
                }
            }
            if (!range.from().equals(r.getEffectiveFrom()) || !range.to().equals(r.getEffectiveTo())) {
                change += "; validity " + describe(r) + " -> " + range;
            }
            r.setEffectiveFrom(range.from());
            r.setEffectiveTo(range.to());
            r.setEffectiveDate(range.from());
        }

        ExchangeRateStatus from = r.getStatus();
        r.setRate(request.exchangeRate());
        r.setRateSource(request.rateSource().trim());
        r.setRateSourceType(type);
        r.setSourceReference(reference);
        r.setRemarks(request.remarks() == null ? r.getRemarks() : trim(request.remarks(), 1000));
        r.setStatus(ExchangeRateStatus.DRAFT);
        r.setCreatedBy(actor.label());
        r.setCreatedByUserId(actor.userId());
        r.setSubmittedBy(null);
        r.setSubmittedByUserId(null);
        r.setSubmittedAt(null);
        r.setRejectedBy(null);
        r.setRejectedAt(null);
        r.setRejectionReason(null);
        try {
            repository.saveAndFlush(r);
        } catch (DataIntegrityViolationException ex) {
            throw translateIntegrityFailure(ex, "update", r.getSourceCurrency(), r.getEffectiveFrom());
        }
        record(r, "UPDATED", from, ExchangeRateStatus.DRAFT, change + "; source " + r.getRateSource(), actor);
        return toDto(r, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExchangeRateResponseDto submit(String id) {
        Actor actor = authorizer.requirePermission(FinancialAction.EXCHANGE_RATE_MAINTENANCE);
        ExchangeRateRecord r = load(id);
        requireStatus(r, ExchangeRateStatus.DRAFT, "submitted for approval");
        requireReferenceForExternal(r.getRateSourceType(), r.getSourceReference());
        // fail fast for the maker; approval checks again under a lock (the approved set can change in between)
        requireNoApprovedOverlap(r, repository.findOverlapping(r.getSourceCurrency(), r.getTargetCurrency(),
                ExchangeRateStatus.APPROVED, r.getId(), r.getEffectiveFrom(), r.getEffectiveTo()));
        r.setStatus(ExchangeRateStatus.PENDING_APPROVAL);
        r.setSubmittedBy(actor.label());
        r.setSubmittedByUserId(actor.userId());
        r.setSubmittedAt(LocalDateTime.now());
        repository.saveAndFlush(r);
        record(r, "SUBMITTED", ExchangeRateStatus.DRAFT, ExchangeRateStatus.PENDING_APPROVAL, null, actor);
        return toDto(r, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExchangeRateResponseDto approve(String id, String comment) {
        Actor approver = authorizer.requirePermission(FinancialAction.EXCHANGE_RATE_APPROVAL);
        ExchangeRateRecord r = load(id);
        requireStatus(r, ExchangeRateStatus.PENDING_APPROVAL, "approved");
        authorizer.requireDifferentFromMaker(r.getCreatedByUserId(), approver, "exchange rate");
        authorizer.requireDifferentFromMaker(r.getSubmittedByUserId(), approver, "exchange rate");
        // SELECT ... FOR UPDATE on every row of the pair: a concurrent approval of the same pair waits here until this
        // transaction ends, then reads the committed state (a locking read) and sees this range as APPROVED. The check
        // uses the locked rows themselves, not a later plain query, which could read an older snapshot.
        List<ExchangeRateRecord> pair = repository.lockPair(r.getSourceCurrency(), r.getTargetCurrency());
        requireNoApprovedOverlap(r, pair.stream()
                .filter(o -> !o.getId().equals(r.getId()) && o.isApproved()
                        && o.overlaps(r.getEffectiveFrom(), r.getEffectiveTo()))
                .toList());
        r.setStatus(ExchangeRateStatus.APPROVED);
        r.setApprovedBy(approver.label());
        r.setApprovedByUserId(approver.userId());
        r.setApprovedAt(LocalDateTime.now());
        r.setRejectedBy(null);
        r.setRejectedAt(null);
        r.setRejectionReason(null);
        repository.saveAndFlush(r);
        record(r, "APPROVED", ExchangeRateStatus.PENDING_APPROVAL, ExchangeRateStatus.APPROVED,
                "revision " + r.getRevision() + " at " + plain(r.getRate()) + " effective " + describe(r) + (comment == null || comment.isBlank() ? "" : ". " + comment.trim()),
                approver);
        return toDto(r, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExchangeRateResponseDto reject(String id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.EXCHANGE_RATE_APPROVAL);
        ExchangeRateRecord r = load(id);
        requireStatus(r, ExchangeRateStatus.PENDING_APPROVAL, "rejected");
        authorizer.requireDifferentFromMaker(r.getCreatedByUserId(), approver, "exchange rate");
        authorizer.requireDifferentFromMaker(r.getSubmittedByUserId(), approver, "exchange rate");
        String why = requireText(reason, "A rejection reason is required.");
        r.setStatus(ExchangeRateStatus.REJECTED);
        r.setRejectedBy(approver.label());
        r.setRejectedAt(LocalDateTime.now());
        r.setRejectionReason(why);
        repository.saveAndFlush(r);
        record(r, "REJECTED", ExchangeRateStatus.PENDING_APPROVAL, ExchangeRateStatus.REJECTED, why, approver);
        return toDto(r, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExchangeRateResponseDto deactivate(String id, String reason) {
        Actor approver = authorizer.requirePermission(FinancialAction.EXCHANGE_RATE_APPROVAL);
        ExchangeRateRecord r = load(id);
        requireStatus(r, ExchangeRateStatus.APPROVED, "deactivated");
        String why = requireText(reason, "A reason is required to deactivate an approved rate.");
        long frozen = repository.countFrozenDocumentsUsing(r.getId());
        r.setStatus(ExchangeRateStatus.INACTIVE);
        r.setDeactivatedBy(approver.label());
        r.setDeactivatedAt(LocalDateTime.now());
        r.setDeactivationReason(why);
        r.setApprovedBy(null);
        r.setApprovedByUserId(null);
        r.setApprovedAt(null);
        try {
            repository.saveAndFlush(r);
        } catch (DataIntegrityViolationException ex) {
            throw translateIntegrityFailure(ex, "deactivate", r.getSourceCurrency(), r.getEffectiveFrom());
        }
        record(r, "DEACTIVATED", ExchangeRateStatus.APPROVED, ExchangeRateStatus.INACTIVE,
                why + " (" + frozen + " approved GST document(s) keep revision " + r.getRevision() + " of this rate)", approver);
        return toDto(r, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ExchangeRateResponseDto reopen(String id, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.EXCHANGE_RATE_MAINTENANCE);
        ExchangeRateRecord r = load(id);
        requireStatus(r, ExchangeRateStatus.INACTIVE, "reopened");
        String why = requireText(reason, "A reason is required to reopen a rate for correction.");
        int previous = r.getRevision();
        r.setRevision(previous + 1);
        r.setStatus(ExchangeRateStatus.DRAFT);
        r.setCreatedBy(actor.label());
        r.setCreatedByUserId(actor.userId());
        r.setSubmittedBy(null);
        r.setSubmittedByUserId(null);
        r.setSubmittedAt(null);
        r.setDeactivatedBy(null);
        r.setDeactivatedAt(null);
        r.setDeactivationReason(null);
        repository.saveAndFlush(r);
        record(r, "REOPENED", ExchangeRateStatus.INACTIVE, ExchangeRateStatus.DRAFT,
                "revision " + previous + " -> " + r.getRevision() + ": " + why, actor);
        return toDto(r, false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExchangeRateWorkflowDtos.AuditEventView> history(String id) {
        ExchangeRateRecord r = load(id);
        return audit.history(TaxRecordType.EXCHANGE_RATE, UUID.fromString(r.getId())).stream()
                .map(e -> new ExchangeRateWorkflowDtos.AuditEventView(e.action(), e.fromState(), e.toState(), e.note(),
                        e.actorName(), e.occurredAt()))
                .toList();
    }

    // ================================================================ read

    @Override
    @Transactional(readOnly = true)
    public List<ExchangeRateResponseDto> getExchangeRates(
            String sourceCurrency, String targetCurrency, LocalDate effectiveDate, String status) {
        return search(sourceCurrency, targetCurrency, effectiveDate, null, null, status);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExchangeRateResponseDto> search(String baseCurrency, String targetCurrency, LocalDate effectiveDate,
                                                LocalDate fromDate, LocalDate toDate, String status) {
        if (fromDate != null && toDate != null && toDate.isBefore(fromDate)) {
            throw new GlobalExceptionHandler.ValidationException("The end of the effective-date range is before its start.");
        }
        return repository.search(clean(baseCurrency), clean(targetCurrency), effectiveDate, fromDate, toDate, parseStatus(status))
                .stream().map(r -> toDto(r, false)).collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public ExchangeRateResponseDto getById(String id) {
        return toDto(load(id), true);
    }

    @Override
    @Transactional(readOnly = true)
    public ExchangeRateResponseDto lookupRate(String sourceCurrency, String targetCurrency, LocalDate asOfDate) {
        String src = clean(sourceCurrency);
        String tgt = clean(targetCurrency);
        if (src == null || tgt == null || asOfDate == null) {
            throw new IllegalArgumentException("sourceCurrency, targetCurrency and asOfDate are required.");
        }
        if (src.equals(tgt)) {
            CurrencyConversionService.RateSelection identity = conversion.identity(src, asOfDate);
            return ExchangeRateResponseDto.builder().sourceCurrency(src).baseCurrency(src).targetCurrency(tgt)
                    .exchangeRate(identity.rate()).rate(identity.rate()).effectiveDate(asOfDate)
                    .effectiveFrom(asOfDate).effectiveTo(asOfDate)
                    .rateSource(identity.rateSource()).rateSourceType(identity.rateSourceType())
                    .status(ExchangeRateStatus.APPROVED.name()).approvalStatus(ExchangeRateStatus.APPROVED.name()).isActive(true)
                    .build();
        }
        ExchangeRateRecord record = conversion.findApplicable(src, tgt, asOfDate)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "No approved exchange rate found for " + src + " -> " + tgt + " valid on " + asOfDate + "."));
        return toDto(record, false);
    }

    // ================================================================ helpers

    private ExchangeRateRecord load(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("ID cannot be empty.");
        }
        return repository.findById(id).orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                "Exchange rate not found with id: " + id));
    }

    /**
     * A validity range: both days inclusive, {@code to} on or after {@code from} (equal = a same-day rate). Built from
     * {@code effectiveFrom} + {@code effectiveTo} (both required), or, for clients that predate ranges, from the single
     * {@code effectiveDate} alone (the one-day range of that date).
     */
    record EffectiveRange(LocalDate from, LocalDate to) {

        static EffectiveRange of(LocalDate from, LocalDate to, LocalDate legacyDate) {
            if (from == null && to == null) {
                if (legacyDate == null) {
                    throw new GlobalExceptionHandler.ValidationException("Effective From and Effective To dates are required.");
                }
                return new EffectiveRange(legacyDate, legacyDate);
            }
            if (from == null) {
                throw new GlobalExceptionHandler.ValidationException("Effective From date is required.");
            }
            if (to == null) {
                throw new GlobalExceptionHandler.ValidationException("Effective To date is required.");
            }
            if (to.isBefore(from)) {
                throw new GlobalExceptionHandler.ValidationException("Effective To date (" + to
                        + ") must be on or after the Effective From date (" + from + ").");
            }
            if (legacyDate != null && !legacyDate.equals(from)) {
                throw new GlobalExceptionHandler.ValidationException("effectiveDate (" + legacyDate + ") must equal "
                        + "effectiveFrom (" + from + ") when both are given; send effectiveFrom and effectiveTo only.");
            }
            return new EffectiveRange(from, to);
        }

        @Override
        public String toString() {
            return from.equals(to) ? String.valueOf(from) : from + " to " + to;
        }
    }

    private static String describe(ExchangeRateRecord r) {
        return new EffectiveRange(r.getEffectiveFrom(), r.getEffectiveTo()).toString();
    }

    /** Refuses a range that shares a day with an APPROVED range of the same pair. */
    private static void requireNoApprovedOverlap(ExchangeRateRecord r, List<ExchangeRateRecord> overlapping) {
        if (overlapping.isEmpty()) {
            return;
        }
        ExchangeRateRecord other = overlapping.get(0);
        throw new GlobalExceptionHandler.ValidationException("The validity period " + describe(r) + " of this "
                + r.getSourceCurrency() + " -> " + r.getTargetCurrency() + " rate overlaps the approved rate "
                + plain(other.getRate()) + " valid " + describe(other) + " (id " + other.getId() + "). Approved periods of "
                + "the same currency pair cannot overlap: change the period, or have a Finance Manager deactivate the "
                + "approved rate first.");
    }

    private static void requireStatus(ExchangeRateRecord r, ExchangeRateStatus expected, String action) {
        if (r.getStatus() != expected) {
            throw new GlobalExceptionHandler.ValidationException("Only a " + expected + " exchange rate can be " + action
                    + " (current: " + r.getStatus() + ").");
        }
    }

    private static void requireValidRate(BigDecimal rate, String label) {
        if (rate == null || rate.signum() <= 0) {
            throw new GlobalExceptionHandler.ValidationException("Exchange rate for " + label + " must be a positive number.");
        }
        if (rate.stripTrailingZeros().scale() > MAX_RATE_DECIMALS) {
            throw new GlobalExceptionHandler.ValidationException("Exchange rate for " + label + " can have at most "
                    + MAX_RATE_DECIMALS + " decimal places.");
        }
        if (rate.compareTo(MAX_RATE) >= 0) {
            throw new GlobalExceptionHandler.ValidationException("Exchange rate for " + label + " is out of range.");
        }
    }

    private static void requireReferenceForExternal(ExchangeRateSourceType type, String reference) {
        if (type == ExchangeRateSourceType.AUTHORIZED_EXTERNAL_SOURCE && reference == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "A rate from an external source needs its source reference (retrieval reference / evidence).");
        }
    }

    private static ExchangeRateSourceType sourceType(String value) {
        if (value == null || value.isBlank()) {
            return ExchangeRateSourceType.MANUAL;
        }
        try {
            return ExchangeRateSourceType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new GlobalExceptionHandler.ValidationException("rateSourceType must be MANUAL or AUTHORIZED_EXTERNAL_SOURCE.");
        }
    }

    /** {@code ACTIVE} is accepted as an alias of APPROVED (the value the status field used to report). */
    private static ExchangeRateStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String s = status.trim().toUpperCase(Locale.ROOT);
        if (s.equals("ACTIVE")) {
            return ExchangeRateStatus.APPROVED;
        }
        try {
            return ExchangeRateStatus.valueOf(s);
        } catch (IllegalArgumentException ex) {
            throw new GlobalExceptionHandler.ValidationException("status must be one of DRAFT, PENDING_APPROVAL, APPROVED, REJECTED, INACTIVE.");
        }
    }

    /** The pair/date unique key: the only integrity rule whose violation means "this rate already exists". */
    public static final String PAIR_DATE_UNIQUE_KEY = "uk_currency_exchange_rate_pair_date";

    /**
     * Turns a database integrity failure into the right business error. Only a violation of
     * {@link #PAIR_DATE_UNIQUE_KEY} (a concurrent create of the same base, target and date) is reported as a duplicate.
     * Every other violation (for example a NOT NULL column on a database that has not had V32 applied, where a draft
     * rate without an approver cannot be stored) is a different problem and must not be reported as a duplicate.
     */
    public static RuntimeException translateIntegrityFailure(DataIntegrityViolationException ex, String operation,
                                                      String sourceCurrency, LocalDate effectiveDate) {
        if (isPairDateDuplicate(ex)) {
            log.warn("[ExchangeRateDuplicateConflict] base={} date={} cause={}", sourceCurrency, effectiveDate, rootMessage(ex));
            return new GlobalExceptionHandler.DuplicateResourceException("An exchange rate for this currency pair and effective "
                    + "date already exists. Historical rate records cannot be overwritten.");
        }
        if (isApproverColumnNotNull(ex)) {
            log.error("[ExchangeRateSchemaOutdated] operation={} base={} date={}: currency_exchange_rate.approved_by / "
                    + "approved_at are still NOT NULL; apply the NULL relaxation of V32__exchange_rate_approval_workflow.sql. "
                    + "cause={}", operation, sourceCurrency, effectiveDate, rootMessage(ex));
            return new IllegalStateException("The exchange rate could not be saved because the database is not yet upgraded "
                    + "for the exchange-rate approval workflow (migration V32 is pending). This is not a duplicate rate. "
                    + "Please contact the system administrator.");
        }
        log.error("[ExchangeRateIntegrityFailure] operation={} base={} date={} cause={}", operation, sourceCurrency,
                effectiveDate, rootMessage(ex), ex);
        return new IllegalStateException("The exchange rate could not be saved because the database rejected it. This is "
                + "not a duplicate rate; the details are in the server log.");
    }

    public static boolean isPairDateDuplicate(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof org.hibernate.exception.ConstraintViolationException cve && cve.getConstraintName() != null
                    && cve.getConstraintName().toLowerCase(Locale.ROOT).contains(PAIR_DATE_UNIQUE_KEY)) {
                return true;
            }
            if (t instanceof java.sql.SQLException sql
                    && (sql.getErrorCode() == 1062 || "23505".equals(sql.getSQLState()))     // MySQL / ANSI unique violation
                    && String.valueOf(sql.getMessage()).toLowerCase(Locale.ROOT).contains(PAIR_DATE_UNIQUE_KEY)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isApproverColumnNotNull(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof java.sql.SQLException sql
                    && (sql.getErrorCode() == 1048 || "23502".equals(sql.getSQLState()))     // MySQL / ANSI NOT NULL violation
                    && String.valueOf(sql.getMessage()).toLowerCase(Locale.ROOT).matches("(?s).*approved_(by|at).*")) {
                return true;
            }
        }
        return false;
    }

    private static String rootMessage(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private static GlobalExceptionHandler.DuplicateResourceException duplicate(String source, String target, LocalDate date,
                                                                              ExchangeRateRecord existing) {
        return new GlobalExceptionHandler.DuplicateResourceException("An exchange rate for " + source + " -> " + target
                + " on " + date + " already exists (" + existing.getStatus() + "). Historical rate records cannot be overwritten: "
                + (existing.getStatus() == ExchangeRateStatus.INACTIVE ? "reopen it for correction."
                : existing.getStatus() == ExchangeRateStatus.APPROVED ? "a Finance Manager can deactivate it, then it can be reopened."
                : "edit that record instead."));
    }

    private void record(ExchangeRateRecord r, String action, ExchangeRateStatus from, ExchangeRateStatus to, String note, Actor actor) {
        audit.record(TaxRecordType.EXCHANGE_RATE, UUID.fromString(r.getId()), action, from == null ? null : from.name(),
                to == null ? null : to.name(), note, actor);
    }

    private ExchangeRateResponseDto toDto(ExchangeRateRecord r, boolean withUsage) {
        String status = r.getStatus() == null ? null : r.getStatus().name();
        return ExchangeRateResponseDto.builder()
                .id(r.getId())
                .exchangeRateId(r.getId())
                .sourceCurrency(r.getSourceCurrency())
                .baseCurrency(r.getSourceCurrency())
                .targetCurrency(r.getTargetCurrency())
                .exchangeRate(r.getRate())
                .rate(r.getRate())
                .effectiveDate(r.getEffectiveFrom())
                .effectiveFrom(r.getEffectiveFrom())
                .effectiveTo(r.getEffectiveTo())
                .rateSource(r.getRateSource())
                .rateSourceType(r.getRateSourceType() == null ? null : r.getRateSourceType().name())
                .sourceReference(r.getSourceReference())
                .remarks(r.getRemarks())
                .status(status)
                .approvalStatus(status)
                .isActive(r.isApproved())
                .revision(r.getRevision())
                .createdBy(r.getCreatedBy())
                .submittedBy(r.getSubmittedBy())
                .submittedAt(r.getSubmittedAt())
                .approvedBy(r.getApprovedBy())
                .approvedAt(r.getApprovedAt())
                .rejectedBy(r.getRejectedBy())
                .rejectedAt(r.getRejectedAt())
                .rejectionReason(r.getRejectionReason())
                .deactivatedBy(r.getDeactivatedBy())
                .deactivatedAt(r.getDeactivatedAt())
                .deactivationReason(r.getDeactivationReason())
                .frozenDocumentCount(withUsage ? repository.countFrozenDocumentsUsing(r.getId()) : null)
                .createdAt(r.getCreatedAt())
                .updatedAt(r.getUpdatedAt() != null ? r.getUpdatedAt() : r.getCreatedAt())
                .build();
    }

    private static String plain(BigDecimal value) {
        return value == null ? "-" : value.stripTrailingZeros().toPlainString();
    }

    private static String clean(String code) {
        return code == null || code.isBlank() ? null : code.trim().toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String trim(String value, int max) {
        String v = blankToNull(value);
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new GlobalExceptionHandler.ValidationException(message);
        }
        String v = value.trim();
        return v.length() > 1000 ? v.substring(0, 1000) : v;
    }
}
