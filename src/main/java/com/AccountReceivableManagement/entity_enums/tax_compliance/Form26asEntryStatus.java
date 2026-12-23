package com.AccountReceivableManagement.entity_enums.tax_compliance;

/** Match state of one imported Form 26AS / AIS line. */
public enum Form26asEntryStatus {
    INVALID, UNMATCHED, MATCHED, MISMATCHED, IGNORED,
    /**
     * The amount agrees with AR but the tax credit is not verified: booking status is not F (Final), or the deductee
     * PAN is missing from the file / not configured. Nothing is reconciled until a verified entry is imported.
     */
    PENDING_VERIFICATION
}
