package com.AccountReceivableManagement.service_interface.currency;

import com.AccountReceivableManagement.dto.currency.ExchangeRateBatchRequestDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateResponseDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateSingleRequestDto;
import com.AccountReceivableManagement.dto.currency.ExchangeRateWorkflowDtos;

import java.time.LocalDate;
import java.util.List;

public interface ExchangeRateService {

    /** Creates DRAFT rates (never approved): Finance Executive. */
    List<ExchangeRateResponseDto> createBatch(ExchangeRateBatchRequestDto request);

    /** Creates one DRAFT rate. */
    ExchangeRateResponseDto createSingle(ExchangeRateSingleRequestDto request);

    List<ExchangeRateResponseDto> getExchangeRates(
            String sourceCurrency, String targetCurrency, LocalDate effectiveDate, String status);

    /** Listing with an effective-date range as well; every filter optional. */
    List<ExchangeRateResponseDto> search(String baseCurrency, String targetCurrency, LocalDate effectiveDate,
                                         LocalDate fromDate, LocalDate toDate, String status);

    ExchangeRateResponseDto getById(String id);

    /** The applicable APPROVED rate for the date under the configured lookup policy (404 when there is none). */
    ExchangeRateResponseDto lookupRate(String sourceCurrency, String targetCurrency, LocalDate asOfDate);

    /** Corrects a DRAFT / PENDING_APPROVAL / REJECTED rate; it returns to DRAFT. An APPROVED rate is never edited. */
    ExchangeRateResponseDto update(String id, ExchangeRateWorkflowDtos.UpdateRequest request);

    /** DRAFT -> PENDING_APPROVAL. */
    ExchangeRateResponseDto submit(String id);

    /** PENDING_APPROVAL -> APPROVED by a Finance Manager other than the maker. */
    ExchangeRateResponseDto approve(String id, String comment);

    /** PENDING_APPROVAL -> REJECTED with a mandatory reason. */
    ExchangeRateResponseDto reject(String id, String reason);

    /** APPROVED -> INACTIVE (Finance Manager); documents already frozen with the rate keep it. */
    ExchangeRateResponseDto deactivate(String id, String reason);

    /** INACTIVE -> DRAFT for correction ({@code revision} + 1); needs approval again. */
    ExchangeRateResponseDto reopen(String id, String reason);

    List<ExchangeRateWorkflowDtos.AuditEventView> history(String id);
}
