package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingFrequencyMaster;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.RenewalDurationUnit;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code preservesPeriodBoundaries} decides whether moving a configuration's Effective From leaves the billing
 * periods already acquired where they are. Effective From anchors the whole T&amp;M calendar, so getting this
 * wrong means a second invoice for days already billed - the exact failure that produced overlapping
 * 3-9 Dec and 1-7 Dec periods on one weekly configuration.
 *
 * <p>Only this method is exercised, and it reads no collaborator, so the service is built with none.</p>
 */
class BillingOccurrencePeriodBoundaryTest {

    private final BillingOccurrenceServiceImpl service = new BillingOccurrenceServiceImpl(
            null, null, null, null, null, null, null, null, null, null, null, null);

    private static BillingFrequencyMaster frequency(String name, RenewalDurationUnit unit, Integer value) {
        BillingFrequencyMaster frequency = new BillingFrequencyMaster();
        frequency.setBillingFrequencyName(name);
        frequency.setDurationUnit(unit);
        frequency.setDurationValue(value);
        return frequency;
    }

    private static BillingFrequencyMaster weekly() {
        return frequency("Weekly", RenewalDurationUnit.DAYS, 7);
    }

    private static BillingFrequencyMaster monthly() {
        return frequency("Monthly", RenewalDurationUnit.MONTHS, 1);
    }

    @Test
    void unchangedAnchor_isAlwaysSafe() {
        LocalDate anchor = LocalDate.of(2026, 12, 3);

        assertThat(service.preservesPeriodBoundaries(anchor, anchor, weekly())).isTrue();
    }

    @Test
    void weekly_movedBackByWholePeriods_keepsEveryBoundary() {
        // 26 Nov starts a schedule of 26 Nov-2 Dec, 3-9 Dec, ... so the existing 3 Dec period survives.
        assertThat(service.preservesPeriodBoundaries(
                LocalDate.of(2026, 12, 3), LocalDate.of(2026, 11, 26), weekly())).isTrue();

        assertThat(service.preservesPeriodBoundaries(
                LocalDate.of(2026, 12, 3), LocalDate.of(2026, 11, 19), weekly())).isTrue();
    }

    @Test
    void weekly_movedBackByPartOfAPeriod_shiftsEveryBoundary() {
        // The reported failure: 3 Dec -> 1 Dec re-cuts the week into 1-7 Dec beside the billed 3-9 Dec.
        assertThat(service.preservesPeriodBoundaries(
                LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 1), weekly())).isFalse();
    }

    @Test
    void anchorMovedLater_isNeverSafe() {
        assertThat(service.preservesPeriodBoundaries(
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3), weekly())).isFalse();

        // Even by a whole period: the schedule would start after a period that already exists.
        assertThat(service.preservesPeriodBoundaries(
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 8), weekly())).isFalse();
    }

    @Test
    void monthly_movedBackByWholeMonths_keepsEveryBoundary() {
        assertThat(service.preservesPeriodBoundaries(
                LocalDate.of(2026, 12, 15), LocalDate.of(2026, 10, 15), monthly())).isTrue();
    }

    @Test
    void monthly_movedBackToADifferentDayOfMonth_shiftsEveryBoundary() {
        assertThat(service.preservesPeriodBoundaries(
                LocalDate.of(2026, 12, 15), LocalDate.of(2026, 10, 10), monthly())).isFalse();
    }

    @Test
    void nullsAndUnsteppableFrequencies_areNotProvablySafe() {
        LocalDate from = LocalDate.of(2026, 12, 3);
        LocalDate to = LocalDate.of(2026, 11, 26);

        assertThat(service.preservesPeriodBoundaries(null, to, weekly())).isFalse();
        assertThat(service.preservesPeriodBoundaries(from, null, weekly())).isFalse();
        assertThat(service.preservesPeriodBoundaries(from, to, null)).isFalse();
        assertThat(service.preservesPeriodBoundaries(from, to,
                frequency("One-Time", RenewalDurationUnit.DAYS, 7))).isFalse();
        assertThat(service.preservesPeriodBoundaries(from, to,
                frequency("Broken", RenewalDurationUnit.DAYS, 0))).isFalse();
        assertThat(service.preservesPeriodBoundaries(from, to,
                frequency("Broken", null, 7))).isFalse();
    }
}
