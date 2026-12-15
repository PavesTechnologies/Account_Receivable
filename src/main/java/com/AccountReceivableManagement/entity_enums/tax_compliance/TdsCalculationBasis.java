package com.AccountReceivableManagement.entity_enums.tax_compliance;

/**
 * Finance-approved base on which TDS is computed. Whether GST is excluded from the base is a configuration decision
 * (CBDT Circular 23/2017 allows exclusion when GST is shown separately), never assumed in code.
 */
public enum TdsCalculationBasis {
    TAXABLE_VALUE_EXCLUDING_GST, INVOICE_VALUE_INCLUDING_GST
}
