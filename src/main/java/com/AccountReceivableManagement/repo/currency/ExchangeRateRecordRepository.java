package com.AccountReceivableManagement.repo.currency;

import com.AccountReceivableManagement.entity.currency.ExchangeRateRecord;
import com.AccountReceivableManagement.entity_enums.currency.ExchangeRateStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Validity ranges: {@code effective_date} is always the start of the range (it mirrors {@code effective_from}), and the
 * end is {@code COALESCE(effective_to, effective_date)} so rows written before V37 (no {@code effective_to} yet) read as
 * the one-day range of their date. Both ends are inclusive.
 */
public interface ExchangeRateRecordRepository extends JpaRepository<ExchangeRateRecord, String>, JpaSpecificationExecutor<ExchangeRateRecord> {

    /** The END of a row's validity range, for rows written before and after V37 alike. */
    String RANGE_END = "COALESCE(r.effectiveTo, r.effectiveDate)";

    /** The single row of the pair STARTING on that date, whatever its status (the unique key guarantees at most one). */
    Optional<ExchangeRateRecord> findBySourceCurrencyAndTargetCurrencyAndEffectiveDate(
            String sourceCurrency, String targetCurrency, LocalDate effectiveDate);

    /** The exact-date rate in a given status - with {@code APPROVED}, the only kind any calculation may use. */
    Optional<ExchangeRateRecord> findBySourceCurrencyAndTargetCurrencyAndEffectiveDateAndStatus(
            String sourceCurrency, String targetCurrency, LocalDate effectiveDate, ExchangeRateStatus status);

    /**
     * The most recent rate of that status effective ON OR BEFORE the date (never a later one). The unique key makes the
     * newest effective date unambiguous.
     */
    Optional<ExchangeRateRecord> findFirstBySourceCurrencyAndTargetCurrencyAndStatusAndEffectiveDateLessThanEqualOrderByEffectiveDateDesc(
            String sourceCurrency, String targetCurrency, ExchangeRateStatus status, LocalDate onOrBefore);

    List<ExchangeRateRecord> findAllByOrderByEffectiveDateDescCreatedAtDesc();

    @Query("SELECT r FROM ExchangeRateRecord r WHERE " +
           "(:sourceCurrency IS NULL OR r.sourceCurrency = :sourceCurrency) AND " +
           "(:targetCurrency IS NULL OR r.targetCurrency = :targetCurrency) AND " +
           "(:effectiveDate IS NULL OR r.effectiveDate = :effectiveDate) " +
           "ORDER BY r.effectiveDate DESC, r.createdAt DESC")
    List<ExchangeRateRecord> findFiltered(
            @Param("sourceCurrency") String sourceCurrency,
            @Param("targetCurrency") String targetCurrency,
            @Param("effectiveDate") LocalDate effectiveDate);

    /**
     * Management listing: every filter optional, newest start date first. {@code effectiveDate}: the range contains that
     * date. {@code fromDate} / {@code toDate}: the range overlaps [fromDate, toDate] (either end may be open). For a
     * one-day rate both mean exactly what they meant before ranges existed.
     */
    @Query("SELECT r FROM ExchangeRateRecord r WHERE " +
           "(:sourceCurrency IS NULL OR r.sourceCurrency = :sourceCurrency) AND " +
           "(:targetCurrency IS NULL OR r.targetCurrency = :targetCurrency) AND " +
           "(:effectiveDate IS NULL OR (r.effectiveDate <= :effectiveDate AND " + RANGE_END + " >= :effectiveDate)) AND " +
           "(:fromDate IS NULL OR " + RANGE_END + " >= :fromDate) AND " +
           "(:toDate IS NULL OR r.effectiveDate <= :toDate) AND " +
           "(:status IS NULL OR r.status = :status) " +
           "ORDER BY r.effectiveDate DESC, r.createdAt DESC")
    List<ExchangeRateRecord> search(
            @Param("sourceCurrency") String sourceCurrency,
            @Param("targetCurrency") String targetCurrency,
            @Param("effectiveDate") LocalDate effectiveDate,
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate,
            @Param("status") ExchangeRateStatus status);

    /**
     * The APPROVED rates of the pair whose validity range contains {@code date} (start <= date <= end). The approval
     * workflow keeps approved ranges of a pair from overlapping, so this is at most one row; it is a list, newest start
     * first, so that a conflict in legacy data is detected rather than resolved arbitrarily.
     */
    @Query("SELECT r FROM ExchangeRateRecord r WHERE r.sourceCurrency = :sourceCurrency AND r.targetCurrency = :targetCurrency "
           + "AND r.status = :status AND r.effectiveDate <= :date AND " + RANGE_END + " >= :date "
           + "ORDER BY r.effectiveDate DESC")
    List<ExchangeRateRecord> findCovering(@Param("sourceCurrency") String sourceCurrency,
                                          @Param("targetCurrency") String targetCurrency,
                                          @Param("status") ExchangeRateStatus status,
                                          @Param("date") LocalDate date);

    /**
     * The other rows of the pair in that status whose validity range shares at least one day with [from, to].
     */
    @Query("SELECT r FROM ExchangeRateRecord r WHERE r.sourceCurrency = :sourceCurrency AND r.targetCurrency = :targetCurrency "
           + "AND r.status = :status AND r.id <> :excludeId AND r.effectiveDate <= :to AND " + RANGE_END + " >= :from "
           + "ORDER BY r.effectiveDate")
    List<ExchangeRateRecord> findOverlapping(@Param("sourceCurrency") String sourceCurrency,
                                             @Param("targetCurrency") String targetCurrency,
                                             @Param("status") ExchangeRateStatus status,
                                             @Param("excludeId") String excludeId,
                                             @Param("from") LocalDate from,
                                             @Param("to") LocalDate to);

    /**
     * Locks every row of the pair ({@code SELECT ... FOR UPDATE}) for the rest of the transaction. Approval takes this
     * lock before its overlap check, so two Finance Managers approving overlapping ranges of the same pair at the same
     * time are serialised: the second waits for the first to commit, then sees its APPROVED range and is refused.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM ExchangeRateRecord r WHERE r.sourceCurrency = :sourceCurrency AND r.targetCurrency = :targetCurrency")
    List<ExchangeRateRecord> lockPair(@Param("sourceCurrency") String sourceCurrency,
                                      @Param("targetCurrency") String targetCurrency);

    /** How many frozen (approved) GST documents were converted with this rate record. */
    @Query("SELECT COUNT(s) FROM InvoiceTaxSnapshot s WHERE s.exchangeRateId = :id AND s.frozen = true")
    long countFrozenDocumentsUsing(@Param("id") String id);
}
