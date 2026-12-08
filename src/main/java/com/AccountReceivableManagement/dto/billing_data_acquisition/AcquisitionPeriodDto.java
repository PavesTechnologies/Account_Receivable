package com.AccountReceivableManagement.dto.billing_data_acquisition;

import java.time.LocalDate;

/**
 * A billing period, start and end inclusive.
 *
 * <p>Used by the Billing Data Acquisition console for the period that is open
 * now ({@code currentPeriod}) and for the one that was last billed
 * ({@link LastBilledDto#period()}). These are the configuration's derived
 * billing periods, never its {@code effectiveFrom}/{@code effectiveTo}
 * validity window.
 */
public record AcquisitionPeriodDto(LocalDate start, LocalDate end) {

    public static AcquisitionPeriodDto of(LocalDate start, LocalDate end) {
        return start == null && end == null ? null : new AcquisitionPeriodDto(start, end);
    }
}
