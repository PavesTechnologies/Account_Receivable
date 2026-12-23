package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import com.AccountReceivableManagement.entity.tax_compliance.TdsSection;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstRegistrationType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsCalculationBasis;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsThresholdType;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Pure rules: identifier formats, the TDS calendar, expected-TDS thresholds, basis, PAN and certificate rules. */
class TaxRulesTest {

    private static final LocalDate DATE = LocalDate.of(2026, 11, 1);

    // ------------------------------------------------------------ identifiers and calendar

    @Test
    void gstinCheckDigitIsVerified() {
        assertThat(TaxIdentifiers.validGstin("29SYNZC0001Z1ZT")).isTrue();
        assertThat(TaxIdentifiers.validGstin("29SYNZC0001Z1ZA")).as("wrong check digit").isFalse();
        assertThat(TaxIdentifiers.validGstin("29SYNZC0001Z1Z")).as("too short").isFalse();
        String built = "29SYNZC0001Z1Z";
        assertThat(TaxIdentifiers.validGstin(built + TaxIdentifiers.gstinCheckDigit(built))).isTrue();
    }

    @Test
    void gstinMustAgreeWithStateAndPan() {
        String gstin = "29SYNZC0001Z1Z" + TaxIdentifiers.gstinCheckDigit("29SYNZC0001Z1Z");
        TaxIdentifiers.requireGstinConsistent(gstin, "29", "SYNZC0001Z");
        assertThatThrownBy(() -> TaxIdentifiers.requireGstinConsistent(gstin, "27", null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("state code");
        assertThatThrownBy(() -> TaxIdentifiers.requireGstinConsistent(gstin, null, "SYNZX0001Z"))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class).hasMessageContaining("PAN");
    }

    @Test
    void panAndTanFormats() {
        assertThat(TaxIdentifiers.validPan("SYNZC0001Z")).isTrue();
        assertThat(TaxIdentifiers.validPan("SYNZ0001Z")).isFalse();
        assertThat(TaxIdentifiers.requireTan("synz00001z", "TAN")).isEqualTo("SYNZ00001Z");
        assertThatThrownBy(() -> TaxIdentifiers.requireTan("SYN00001Z", "TAN"))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
    }

    @Test
    void financialYearAndQuarter() {
        assertThat(TaxIdentifiers.financialYear(LocalDate.of(2026, 4, 1))).isEqualTo("2026-27");
        assertThat(TaxIdentifiers.financialYear(LocalDate.of(2027, 3, 31))).isEqualTo("2026-27");
        assertThat(TaxIdentifiers.quarter(LocalDate.of(2026, 6, 30))).isEqualTo("Q1");
        assertThat(TaxIdentifiers.quarter(LocalDate.of(2026, 9, 1))).isEqualTo("Q2");
        assertThat(TaxIdentifiers.quarter(LocalDate.of(2026, 12, 31))).isEqualTo("Q3");
        assertThat(TaxIdentifiers.quarter(LocalDate.of(2027, 1, 1))).isEqualTo("Q4");
        assertThatThrownBy(() -> TaxIdentifiers.requireFinancialYear("2026-28"))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
    }

    // ------------------------------------------------------------ expected TDS

    @Test
    void sectionRateOnTaxableValueExcludingGst() {
        TdsCalculator.Expected e = TdsCalculator.expected(profile("SYNZC0001Z"), section(TdsThresholdType.NONE, null),
                new BigDecimal("100000"), new BigDecimal("118000"), DATE, null);
        assertThat(e.applicable()).isTrue();
        assertThat(e.base()).isEqualByComparingTo("100000");
        assertThat(e.amount()).isEqualByComparingTo("10000");
        assertThat(e.rateSource()).isEqualTo("SECTION_RATE");
    }

    @Test
    void basisIncludingGstIsAFinanceChoice() {
        TdsSection s = section(TdsThresholdType.NONE, null);
        s.setCalculationBasis(TdsCalculationBasis.INVOICE_VALUE_INCLUDING_GST);
        TdsCalculator.Expected e = TdsCalculator.expected(profile("SYNZC0001Z"), s, new BigDecimal("100000"),
                new BigDecimal("118000"), DATE, null);
        assertThat(e.amount()).isEqualByComparingTo("11800");
    }

    @Test
    void perTransactionThreshold() {
        TdsSection s = section(TdsThresholdType.PER_TRANSACTION, new BigDecimal("30000"));
        assertThat(TdsCalculator.expected(profile("SYNZC0001Z"), s, new BigDecimal("30000"), new BigDecimal("35400"),
                DATE, null).amount()).isEqualByComparingTo("0");
        assertThat(TdsCalculator.expected(profile("SYNZC0001Z"), s, new BigDecimal("30000.01"), null, DATE, null)
                .rateSource()).isEqualTo("SECTION_RATE");
    }

    @Test
    void financialYearAggregateThreshold() {
        TdsSection s = section(TdsThresholdType.FINANCIAL_YEAR_AGGREGATE, new BigDecimal("100000"));
        TdsCalculator.Expected below = TdsCalculator.expected(profile("SYNZC0001Z"), s, new BigDecimal("40000"), null,
                DATE, new BigDecimal("60000"));
        assertThat(below.rateSource()).isEqualTo("BELOW_THRESHOLD");
        TdsCalculator.Expected above = TdsCalculator.expected(profile("SYNZC0001Z"), s, new BigDecimal("40000"), null,
                DATE, new BigDecimal("60000.01"));
        assertThat(above.amount()).isEqualByComparingTo("4000");
    }

    @Test
    void missingPanAppliesTheHigherRate() {
        TdsCalculator.Expected e = TdsCalculator.expected(profile(null), section(TdsThresholdType.NONE, null),
                new BigDecimal("100000"), null, DATE, null);
        assertThat(e.rateSource()).isEqualTo("NO_PAN_HIGHER_RATE");
        assertThat(e.amount()).isEqualByComparingTo("20000");
    }

    @Test
    void lowerDeductionCertificateOnlyWhileValidAndWithinLimit() {
        CustomerTaxProfile p = profile("SYNZC0001Z");
        p.setLowerDeductionCertificateNumber("LDC-1");
        p.setLowerDeductionRate(new BigDecimal("2"));
        p.setCertificateValidFrom(LocalDate.of(2026, 4, 1));
        p.setCertificateValidTo(LocalDate.of(2027, 3, 31));
        p.setCertificateAmountLimit(new BigDecimal("500000"));
        TdsSection s = section(TdsThresholdType.NONE, null);
        assertThat(TdsCalculator.expected(p, s, new BigDecimal("100000"), null, DATE, null).amount())
                .isEqualByComparingTo("2000");
        assertThat(TdsCalculator.expected(p, s, new BigDecimal("100000"), null, LocalDate.of(2027, 4, 1), null)
                .rateSource()).as("expired certificate").isEqualTo("SECTION_RATE");
        assertThat(TdsCalculator.expected(p, s, new BigDecimal("600000"), null, DATE, null).rateSource())
                .as("above certificate limit").isEqualTo("SECTION_RATE");
        s.setLowerDeductionAllowed(false);
        assertThat(TdsCalculator.expected(p, s, new BigDecimal("100000"), null, DATE, null).rateSource())
                .as("section does not allow lower deduction").isEqualTo("SECTION_RATE");
    }

    @Test
    void authorizedOverride() {
        CustomerTaxProfile p = profile("SYNZC0001Z");
        p.setTdsRateOverride(new BigDecimal("5"));
        p.setTdsRateOverrideReason("Finance approval FA-12");
        TdsCalculator.Expected e = TdsCalculator.expected(p, section(TdsThresholdType.NONE, null),
                new BigDecimal("100000"), null, DATE, null);
        assertThat(e.rateSource()).isEqualTo("AUTHORIZED_OVERRIDE");
        assertThat(e.amount()).isEqualByComparingTo("5000");
    }

    @Test
    void notApplicableWithoutProfileOrWhenProfileSaysNo() {
        assertThat(TdsCalculator.expected(null, null, BigDecimal.TEN, BigDecimal.TEN, DATE, null).applicable()).isFalse();
        CustomerTaxProfile p = profile("SYNZC0001Z");
        p.setTdsApplicable(false);
        assertThat(TdsCalculator.expected(p, section(TdsThresholdType.NONE, null), BigDecimal.TEN, BigDecimal.TEN,
                DATE, null).amount()).isEqualByComparingTo("0");
    }

    // ------------------------------------------------------------ fixtures

    static TdsSection section(TdsThresholdType threshold, BigDecimal amount) {
        return TdsSection.builder().sectionCode("194J").sectionName("Professional / technical services")
                .tdsRate(new BigDecimal("10")).rateWithoutPan(new BigDecimal("20")).panRequired(true)
                .thresholdType(threshold).thresholdAmount(amount)
                .calculationBasis(TdsCalculationBasis.TAXABLE_VALUE_EXCLUDING_GST).lowerDeductionAllowed(true)
                .effectiveFrom(LocalDate.of(2020, 4, 1)).approvalStatus(ApprovalStatus.APPROVED).isActive(true).build();
    }

    static CustomerTaxProfile profile(String pan) {
        return CustomerTaxProfile.builder().registrationType(GstRegistrationType.REGULAR).pan(pan).tan("SYNZ00001Z")
                .tdsApplicable(true).tdsSectionCode("194J").effectiveFrom(LocalDate.of(2020, 4, 1))
                .approvalStatus(ApprovalStatus.APPROVED).isActive(true).build();
    }
}
