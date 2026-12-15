package com.AccountReceivableManagement.entity_enums.tax_compliance;

/** How a TDS section threshold is tested: not at all, per invoice/payment, or on the customer's financial-year aggregate. */
public enum TdsThresholdType {
    NONE, PER_TRANSACTION, FINANCIAL_YEAR_AGGREGATE
}
