package com.AccountReceivableManagement.entity_enums.tax_compliance;

/** Lifecycle of a GST return period prepared in AR (filing itself happens outside AR). */
public enum GstReturnStatus {
    OPEN, PREPARED, VALIDATED, FILED
}
