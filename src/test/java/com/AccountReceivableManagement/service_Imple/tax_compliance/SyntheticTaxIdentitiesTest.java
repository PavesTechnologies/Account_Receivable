package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.AccountReceivableManagement.service_Imple.tax_compliance.SyntheticTaxIdentities.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The synthetic fixture passes the application's real GSTIN / PAN / TAN / state-code validation unchanged, and stays
 * recognisably non-real (no allotted PAN holder status). Production validation is used as-is: nothing is bypassed.
 */
class SyntheticTaxIdentitiesTest {

    /** Holder-status codes the Income Tax Department allots as the 4th PAN character. */
    private static final Set<Character> ALLOTTED_PAN_STATUS = Set.of('P', 'C', 'H', 'F', 'A', 'T', 'B', 'L', 'J', 'G');

    @Test
    void gstinsPassFormatChecksumStateAndPanValidation() {
        assertThat(TaxIdentifiers.requireGstin(CUSTOMER_GSTIN_KA, "GSTIN")).isEqualTo(CUSTOMER_GSTIN_KA);
        TaxIdentifiers.requireGstinConsistent(CUSTOMER_GSTIN_KA, CUSTOMER_STATE_CODE_KA, CUSTOMER_PAN);
        assertThat(TaxIdentifiers.requireGstin(CUSTOMER_GSTIN_MH, "GSTIN")).isEqualTo(CUSTOMER_GSTIN_MH);
        TaxIdentifiers.requireGstinConsistent(CUSTOMER_GSTIN_MH, CUSTOMER_STATE_CODE_MH, OTHER_STATE_CUSTOMER_PAN);
        for (String supplier : List.of(SUPPLIER_GSTIN_KA, SUPPLIER_GSTIN_MH, SUPPLIER_GSTIN_DL)) {
            assertThat(TaxIdentifiers.validGstin(supplier)).as(supplier).isTrue();
            TaxIdentifiers.requireGstinConsistent(supplier, supplier.substring(0, 2), SUPPLIER_PAN);
        }
    }

    @Test
    void hardCodedCheckCharactersAgreeWithTheApplication() {
        // independent values (fixture) == application's computation: a cross-check of the check-digit implementation
        for (String gstin : List.of(CUSTOMER_GSTIN_KA, CUSTOMER_GSTIN_MH, SUPPLIER_GSTIN_KA, SUPPLIER_GSTIN_MH, SUPPLIER_GSTIN_DL)) {
            assertThat(TaxIdentifiers.gstinCheckDigit(gstin.substring(0, 14))).as(gstin).isEqualTo(gstin.charAt(14));
        }
    }

    @Test
    void panAndTanPassValidation() {
        assertThat(TaxIdentifiers.requirePan(CUSTOMER_PAN, "PAN")).isEqualTo(CUSTOMER_PAN);
        assertThat(TaxIdentifiers.requirePan(OTHER_STATE_CUSTOMER_PAN, "PAN")).isEqualTo(OTHER_STATE_CUSTOMER_PAN);
        assertThat(TaxIdentifiers.requirePan(SUPPLIER_PAN, "PAN")).isEqualTo(SUPPLIER_PAN);
        assertThat(TaxIdentifiers.requireTan(CUSTOMER_TAN, "TAN")).isEqualTo(CUSTOMER_TAN);
        assertThat(TaxIdentifiers.requireStateCode(CUSTOMER_STATE_CODE_KA, "state")).isEqualTo("29");
    }

    @Test
    void identitiesAreRecognisablySynthetic() {
        for (String pan : List.of(CUSTOMER_PAN, OTHER_STATE_CUSTOMER_PAN, SUPPLIER_PAN)) {
            assertThat(pan).startsWith("SYN");
            assertThat(ALLOTTED_PAN_STATUS).as(pan + " must not carry an allotted holder status").doesNotContain(pan.charAt(3));
        }
        assertThat(CUSTOMER_TAN).startsWith("SYN");
    }

    @Test
    void validationStillRejectsTamperedValues() {
        String wrongCheck = CUSTOMER_GSTIN_KA.substring(0, 14) + (CUSTOMER_GSTIN_KA.charAt(14) == 'A' ? 'B' : 'A');
        assertThat(TaxIdentifiers.validGstin(wrongCheck)).isFalse();
        assertThatThrownBy(() -> TaxIdentifiers.requireGstinConsistent(CUSTOMER_GSTIN_KA, CUSTOMER_STATE_CODE_MH, null))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        assertThatThrownBy(() -> TaxIdentifiers.requireGstinConsistent(CUSTOMER_GSTIN_KA, null, OTHER_STATE_CUSTOMER_PAN))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
    }

    // ------------------------------------------------------------ Telangana customer

    @Test
    void telanganaIdentityPassesTheApplicationsValidationUnchanged() {
        assertThat(CUSTOMER_GSTIN_TS).isEqualTo("36SYNZT0001Z1ZH");
        assertThat(TaxIdentifiers.requireGstin(CUSTOMER_GSTIN_TS, "GSTIN")).isEqualTo(CUSTOMER_GSTIN_TS);
        assertThat(TaxIdentifiers.requirePan(TELANGANA_CUSTOMER_PAN, "PAN")).isEqualTo(TELANGANA_CUSTOMER_PAN);
        assertThat(TaxIdentifiers.requireStateCode(CUSTOMER_STATE_CODE_TS, "state")).isEqualTo("36");
        TaxIdentifiers.requireGstinConsistent(CUSTOMER_GSTIN_TS, CUSTOMER_STATE_CODE_TS, TELANGANA_CUSTOMER_PAN);
        // the independently computed check character equals the application's
        assertThat(TaxIdentifiers.gstinCheckDigit(CUSTOMER_GSTIN_TS.substring(0, 14))).isEqualTo('H');
        assertThat(CUSTOMER_STATE_NAME_TS).isEqualTo("Telangana");
    }

    @Test
    void telanganaIdentityIsSyntheticAndCannotBeARealPan() {
        assertThat(TELANGANA_CUSTOMER_PAN).startsWith("SYN");
        assertThat(ALLOTTED_PAN_STATUS).as("4th PAN character must not be an allotted holder status")
                .doesNotContain(TELANGANA_CUSTOMER_PAN.charAt(3));
        assertThat(CUSTOMER_GSTIN_TS.substring(2, 12)).as("the GSTIN embeds the synthetic PAN")
                .isEqualTo(TELANGANA_CUSTOMER_PAN);
        // a real-looking variant (allotted status C) would be a different PAN - and the GSTIN refuses it
        String realLooking = TELANGANA_CUSTOMER_PAN.substring(0, 3) + "C" + TELANGANA_CUSTOMER_PAN.substring(4);
        assertThatThrownBy(() -> TaxIdentifiers.requireGstinConsistent(CUSTOMER_GSTIN_TS, CUSTOMER_STATE_CODE_TS, realLooking))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        assertThatThrownBy(() -> TaxIdentifiers.requireGstinConsistent(CUSTOMER_GSTIN_TS, CUSTOMER_STATE_CODE_KA, null))
                .as("not a Karnataka GSTIN").isInstanceOf(GlobalExceptionHandler.ValidationException.class);
        String tampered = CUSTOMER_GSTIN_TS.substring(0, 14) + 'A';
        assertThat(TaxIdentifiers.validGstin(tampered)).as("wrong check character").isFalse();
    }
}
