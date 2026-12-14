package com.AccountReceivableManagement.util;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.service_Imple.billing_data_acquisition.BillingConfigurationSnapshotResyncService;
import com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * "Is this Time &amp; Material?" was asked at five call sites by spelling "Timesheet Based" out, while the
 * billing-period, scheduler and invoice paths read a four-name set. A configuration on any other spelling
 * would therefore have been billed period by period yet refused rate cards - a split that reports no error,
 * only an empty rate card list. One predicate now answers for all of them.
 */
class TimeAndMaterialBillingTypeNameTest {

    private static BillingTypeMaster type(String name) {
        return BillingTypeMaster.builder().billingTypeName(name).build();
    }

    @Test
    void everySpellingInUseCountsAsTimeAndMaterial() {
        assertThat(TmRateCardRules.isTimeAndMaterial("Timesheet Based")).isTrue();
        assertThat(TmRateCardRules.isTimeAndMaterial("Time & Material")).isTrue();
        assertThat(TmRateCardRules.isTimeAndMaterial("Time and Material")).isTrue();
        assertThat(TmRateCardRules.isTimeAndMaterial("Time_Material")).isTrue();
    }

    @Test
    void matchingIgnoresCaseAndSurroundingSpace() {
        assertThat(TmRateCardRules.isTimeAndMaterial("  timesheet BASED ")).isTrue();
        assertThat(TmRateCardRules.isTimeAndMaterial(type("  TIME & material  "))).isTrue();
    }

    @Test
    void otherBillingTypesAndMissingNamesAreNotTimeAndMaterial() {
        assertThat(TmRateCardRules.isTimeAndMaterial("Fixed Price")).isFalse();
        assertThat(TmRateCardRules.isTimeAndMaterial("Milestone Plan")).isFalse();
        assertThat(TmRateCardRules.isTimeAndMaterial((String) null)).isFalse();
        assertThat(TmRateCardRules.isTimeAndMaterial((BillingTypeMaster) null)).isFalse();
        assertThat(TmRateCardRules.isTimeAndMaterial(type(null))).isFalse();
    }

    @Test
    void theOtherEntryPointsReadTheSameList() {
        assertThat(BillingOccurrenceServiceImpl.TIME_AND_MATERIAL_BILLING_TYPE_NAMES)
                .isSameAs(TmRateCardRules.TIME_AND_MATERIAL_BILLING_TYPE_NAMES);

        for (String name : TmRateCardRules.TIME_AND_MATERIAL_BILLING_TYPE_NAMES) {
            assertThat(BillingConfigurationSnapshotResyncService.isTimeAndMaterial(type(name)))
                    .as("resync treats '%s' as T&M", name)
                    .isTrue();
        }
        assertThat(BillingConfigurationSnapshotResyncService.isTimeAndMaterial(type("Fixed Price"))).isFalse();
    }
}
