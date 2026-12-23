package com.AccountReceivableManagement.service_Imple.tax_compliance;

import java.time.LocalDate;

/**
 * Names of the statutory TDS forms in user-facing text, by the tax year of the deduction. The Income-tax Act, 2025 and
 * the Income-tax Rules, 2026 renumbered the forms from tax year 2026-27 (TDS deducted on or after 1 April 2026); a
 * deduction of an earlier year keeps the form it was certified and reported on. Official references (Income Tax
 * Department):
 * <ul>
 *   <li>Form No. 131 (earlier Form No. 16A), the TDS certificate for non-salary payments -
 *       incometaxindia.gov.in/documents/d/guest/form-131-faqs</li>
 *   <li>Form No. 140 (earlier Form 26Q), the quarterly TDS statement - incometax.gov.in Form 140 user manual</li>
 *   <li>Form 168 (earlier Form 26AS), the annual tax statement -
 *       incometaxindia.gov.in/tax-services/process-annual-tax-statement-e-filing-form-26as-form-168</li>
 * </ul>
 * Text only: API values and stored identifiers ({@code FORM_26AS} import source, {@code REFLECTED_IN_26AS} status,
 * {@code Form26asImport}) are unchanged, so existing clients and records keep working. The statutory due dates did not
 * change with the renumbering.
 */
public final class TdsForms {

    /** First day of tax year 2026-27: deductions from this date are reported on the renumbered forms. */
    public static final LocalDate RENUMBERED_FROM = LocalDate.of(2026, 4, 1);

    private TdsForms() {
    }

    /** Whether a deduction of this date is reported on the renumbered forms (unknown date: the current forms). */
    public static boolean renumbered(LocalDate deductionDate) {
        return deductionDate == null || !deductionDate.isBefore(RENUMBERED_FROM);
    }

    /** Whether a financial / tax year (e.g. 2026-27) is reported on the renumbered forms (unknown: the current forms). */
    public static boolean renumbered(String financialYear) {
        if (financialYear == null || financialYear.isBlank()) {
            return true;
        }
        try {
            return renumbered(TaxIdentifiers.financialYearStart(financialYear.trim()));
        } catch (RuntimeException unparseable) {
            return true;
        }
    }

    /** TDS certificate for non-salary payments: Form 131 (earlier Form 16A). */
    public static String certificate(boolean renumbered) {
        return renumbered ? "Form 131" : "Form 16A";
    }

    /** Quarterly TDS statement of the deductor (non-salary, residents): Form 140 (earlier Form 26Q). */
    public static String statement(boolean renumbered) {
        return renumbered ? "Form 140" : "Form 26Q";
    }

    /** Annual tax statement showing the TDS credit: Form 168 (earlier Form 26AS). */
    public static String taxCreditStatement(boolean renumbered) {
        return renumbered ? "Form 168" : "Form 26AS";
    }

    public static String certificate(LocalDate deductionDate) {
        return certificate(renumbered(deductionDate));
    }

    public static String certificate(String financialYear) {
        return certificate(renumbered(financialYear));
    }

    public static String taxCreditStatement(String financialYear) {
        return taxCreditStatement(renumbered(financialYear));
    }
}
