package com.AccountReceivableManagement.entity_enums.tax_compliance;

/** Settlement effect of a customer TDS deduction: only ACTIVE deductions reduce an invoice balance. */
public enum TdsDeductionStatus {
    ACTIVE, REVERSED
}
