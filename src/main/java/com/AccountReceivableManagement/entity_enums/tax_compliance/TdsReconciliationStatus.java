package com.AccountReceivableManagement.entity_enums.tax_compliance;

/** Tax-evidence state of a customer TDS deduction (TDS receivable tracking). */
public enum TdsReconciliationStatus {
    DEDUCTED_BY_CUSTOMER, CERTIFICATE_PENDING, CERTIFICATE_RECEIVED, REFLECTED_IN_26AS, RECONCILED, MISMATCHED,
    NOT_REFLECTED, REVERSED
}
