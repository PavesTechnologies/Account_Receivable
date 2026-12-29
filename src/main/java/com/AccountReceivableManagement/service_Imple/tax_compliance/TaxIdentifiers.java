package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;

import java.time.LocalDate;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Format checks of Indian tax identifiers and the financial-year / quarter calendar used for TDS. Formats only: a
 * well-formed GSTIN / PAN / TAN is not proof that it is registered (there is no portal integration).
 */
public final class TaxIdentifiers {

    private static final Pattern GSTIN = Pattern.compile("^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$");
    private static final Pattern PAN = Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]$");
    private static final Pattern TAN = Pattern.compile("^[A-Z]{4}[0-9]{5}[A-Z]$");
    private static final Pattern STATE_CODE = Pattern.compile("^[0-9]{2}$");
    private static final Pattern FINANCIAL_YEAR = Pattern.compile("^[0-9]{4}-[0-9]{2}$");
    private static final String GSTIN_CHARSET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private TaxIdentifiers() {
    }

    public static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim().toUpperCase(Locale.ROOT);
        return v.isEmpty() ? null : v;
    }

    /** Pattern plus the GSTIN check digit (Luhn mod 36 over the first 14 characters). */
    public static boolean validGstin(String gstin) {
        if (gstin == null || !GSTIN.matcher(gstin).matches()) {
            return false;
        }
        return gstinCheckDigit(gstin.substring(0, 14)) == gstin.charAt(14);
    }

    /** The GSTIN check character of its first 14 characters (mod-36 Luhn). */
    static char gstinCheckDigit(String first14) {
        int factor = 1;
        int sum = 0;
        for (int i = 0; i < 14; i++) {
            int codePoint = GSTIN_CHARSET.indexOf(first14.charAt(i));
            int product = codePoint * factor;
            factor = factor == 2 ? 1 : 2;
            sum += product / 36 + product % 36;
        }
        return GSTIN_CHARSET.charAt((36 - (sum % 36)) % 36);
    }

    public static String requireGstin(String value, String what) {
        String v = normalize(value);
        if (!validGstin(v)) {
            throw new GlobalExceptionHandler.ValidationException(what + " " + value + " is not a valid GSTIN.");
        }
        return v;
    }

    public static String requirePan(String value, String what) {
        String v = normalize(value);
        if (v == null || !PAN.matcher(v).matches()) {
            throw new GlobalExceptionHandler.ValidationException(what + " " + value + " is not a valid PAN.");
        }
        return v;
    }

    public static boolean validPan(String value) {
        String v = normalize(value);
        return v != null && PAN.matcher(v).matches();
    }

    public static String requireTan(String value, String what) {
        String v = normalize(value);
        if (v == null || !TAN.matcher(v).matches()) {
            throw new GlobalExceptionHandler.ValidationException(what + " " + value + " is not a valid TAN.");
        }
        return v;
    }

    public static String requireStateCode(String value, String what) {
        String v = normalize(value);
        if (v == null || !STATE_CODE.matcher(v).matches() || Integer.parseInt(v) < 1 || Integer.parseInt(v) > 99) {
            throw new GlobalExceptionHandler.ValidationException(what + " must be a two-digit GST state code.");
        }
        return v;
    }

    /** The GSTIN's first two characters are the state code; characters 3-12 are the holder's PAN. */
    public static void requireGstinConsistent(String gstin, String stateCode, String pan) {
        if (stateCode != null && !gstin.startsWith(stateCode)) {
            throw new GlobalExceptionHandler.ValidationException("GSTIN " + gstin + " does not belong to state code "
                    + stateCode + " (its first two digits are the state code).");
        }
        if (pan != null && !gstin.substring(2, 12).equals(pan)) {
            throw new GlobalExceptionHandler.ValidationException("GSTIN " + gstin + " is not registered on PAN " + pan
                    + " (characters 3-12 of a GSTIN are the PAN).");
        }
    }

    /** Indian financial year (April-March) of a date, e.g. 2026-27. */
    public static String financialYear(LocalDate date) {
        int start = date.getMonthValue() >= 4 ? date.getYear() : date.getYear() - 1;
        return start + "-" + String.format("%02d", (start + 1) % 100);
    }

    /** TDS quarter of a date: Q1 Apr-Jun, Q2 Jul-Sep, Q3 Oct-Dec, Q4 Jan-Mar. */
    public static String quarter(LocalDate date) {
        int m = date.getMonthValue();
        return m >= 4 && m <= 6 ? "Q1" : m >= 7 && m <= 9 ? "Q2" : m >= 10 ? "Q3" : "Q4";
    }

    public static LocalDate financialYearStart(String financialYear) {
        return LocalDate.of(Integer.parseInt(financialYear.substring(0, 4)), 4, 1);
    }

    public static String requireFinancialYear(String value) {
        String v = normalize(value);
        if (v == null || !FINANCIAL_YEAR.matcher(v).matches()) {
            throw new GlobalExceptionHandler.ValidationException("Financial year must look like 2026-27.");
        }
        int start = Integer.parseInt(v.substring(0, 4));
        if ((start + 1) % 100 != Integer.parseInt(v.substring(5))) {
            throw new GlobalExceptionHandler.ValidationException("Financial year " + value + " is not a valid April-March year.");
        }
        return v;
    }

    public static String requireQuarter(String value) {
        String v = normalize(value);
        if (v == null || !v.matches("^Q[1-4]$")) {
            throw new GlobalExceptionHandler.ValidationException("Quarter must be Q1, Q2, Q3 or Q4.");
        }
        return v;
    }
}
