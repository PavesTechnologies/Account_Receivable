package com.AccountReceivableManagement.entity_enums.tax_compliance;

/**
 * Tax-evidence state of a customer TDS deduction (TDS receivable tracking). REJECTED marks a claim Finance did not
 * accept: there is no TDS receivable to prove.
 */
public enum TdsReconciliationStatus {
    DEDUCTED_BY_CUSTOMER, CERTIFICATE_PENDING, CERTIFICATE_RECEIVED, REFLECTED_IN_26AS, RECONCILED, MISMATCHED,
    NOT_REFLECTED, REVERSED, REJECTED
}
