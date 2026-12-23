package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import java.util.Currency;
import java.util.Locale;
import com.AccountReceivableManagement.dto.projectbilling_config.CurrencyRequestDto;
import com.AccountReceivableManagement.dto.projectbilling_config.CurrencyResponseDto;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.projectbilling_config.CurrencyMasterRepository;
import com.AccountReceivableManagement.service_interface.projectbilling_config.CurrencyMasterService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@AllArgsConstructor
public class CurrencyMasterServiceImpl implements CurrencyMasterService {

    private final CurrencyMasterRepository currencyRepository;

    @Override
    public CurrencyResponseDto createCurrency(CurrencyRequestDto request) {

        String code = isoCurrencyCode(request.getCurrencyCode());

        if (currencyRepository.existsByCurrencyCodeIgnoreCase(code)) {
            throw new GlobalExceptionHandler.DuplicateBillingConfigurationException("Currency code already exists.");
        }

        if (currencyRepository.existsByCurrencyNameIgnoreCase(request.getCurrencyName())) {
            throw new GlobalExceptionHandler.DuplicateBillingConfigurationException("Currency name already exists.");
        }

        CurrencyMaster currency = CurrencyMaster.builder()
                .currencyCode(code)
                .currencyName(request.getCurrencyName().trim())
                .currencySymbol(request.getCurrencySymbol())
                .description(request.getDescription())
                .isActive(true)
                .build();

        CurrencyMaster savedCurrency = currencyRepository.save(currency);

        return mapToResponse(savedCurrency);
    }

    @Override
    public CurrencyResponseDto updateCurrency(UUID currencyId,
                                              CurrencyRequestDto request) {

        CurrencyMaster currency = currencyRepository.findById(currencyId)
                .orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException("Currency not found."));

        String code = isoCurrencyCode(request.getCurrencyCode());

        if (!currency.getCurrencyCode().equalsIgnoreCase(code)
                && currencyRepository.existsByCurrencyCodeIgnoreCase(code)) {

            throw new GlobalExceptionHandler.DuplicateBillingConfigurationException("Currency code already exists.");
        }

        if (!currency.getCurrencyName().equalsIgnoreCase(request.getCurrencyName())
                && currencyRepository.existsByCurrencyNameIgnoreCase(request.getCurrencyName())) {

            throw new GlobalExceptionHandler.DuplicateBillingConfigurationException("Currency name already exists.");
        }

        currency.setCurrencyCode(code);
        currency.setCurrencyName(request.getCurrencyName().trim());
        currency.setCurrencySymbol(request.getCurrencySymbol());
        currency.setDescription(request.getDescription());

        CurrencyMaster updatedCurrency = currencyRepository.save(currency);

        return mapToResponse(updatedCurrency);
    }

    @Override
    public CurrencyResponseDto getCurrencyById(UUID currencyId) {

        CurrencyMaster currency = currencyRepository.findById(currencyId)
                .orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException("Currency not found."));

        return mapToResponse(currency);
    }

    @Override
    public List<CurrencyResponseDto> getAllCurrencies() {

        return currencyRepository.findAll()
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Override
    public List<CurrencyResponseDto> getActiveCurrencies() {

        return currencyRepository.findByIsActiveTrueOrderByCurrencyCodeAsc()
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Override
    public void deleteCurrency(UUID currencyId) {

        CurrencyMaster currency = currencyRepository.findById(currencyId)
                .orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException("Currency not found."));

        currency.setIsActive(false);

        currencyRepository.save(currency);
    }

    @Override
    public CurrencyResponseDto reactivateCurrency(UUID currencyId) {

        CurrencyMaster currency = currencyRepository.findById(currencyId)
                .orElseThrow(() ->
                        new GlobalExceptionHandler.ResourceNotFoundException("Currency not found."));

        if (Boolean.TRUE.equals(currency.getIsActive())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Currency " + currency.getCurrencyCode() + " is already active.");
        }

        // the same record becomes active again: same id, code, name and history; nothing is created
        currency.setIsActive(true);

        return mapToResponse(currencyRepository.save(currency));
    }

    /**
     * The code trimmed and upper-cased, accepted only if it is a three-letter ISO 4217 currency code (e.g. USD, INR).
     * Rejects anything else (e.g. USDD, US, 123) with a 400 naming the value.
     */
    static String isoCurrencyCode(String value) {
        String code = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        boolean valid = code.matches("[A-Z]{3}");
        if (valid) {
            try {
                Currency.getInstance(code);
            } catch (IllegalArgumentException notIso) {
                valid = false;
            }
        }
        if (!valid) {
            throw new GlobalExceptionHandler.ValidationException("Currency code '" + (value == null ? "" : value.trim())
                    + "' is not a valid three-letter ISO 4217 currency code (for example USD, INR, EUR).");
        }
        return code;
    }

    private CurrencyResponseDto mapToResponse(CurrencyMaster currency) {

        return CurrencyResponseDto.builder()
                .currencyId(currency.getCurrencyId())
                .currencyCode(currency.getCurrencyCode())
                .currencyName(currency.getCurrencyName())
                .currencySymbol(currency.getCurrencySymbol())
                .description(currency.getDescription())
                .isActive(currency.getIsActive())
                .createdAt(currency.getCreatedAt())
                .updatedAt(currency.getUpdatedAt())
                .build();
    }
}
