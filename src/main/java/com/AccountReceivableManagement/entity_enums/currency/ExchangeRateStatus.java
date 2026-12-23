package com.AccountReceivableManagement.entity_enums.currency;

/**
 * Maker-checker lifecycle of an exchange rate. Only APPROVED rates are ever used for GST determination, expense
 * conversion or any other calculation.
 * <pre>
 * DRAFT --submit--> PENDING_APPROVAL --approve--> APPROVED --deactivate--> INACTIVE --reopen--> DRAFT (revision + 1)
 *   ^                      |
 *   +---- edit / reject ---+--reject--> REJECTED --edit--> DRAFT
 * </pre>
 * An APPROVED rate is never edited. Rows that existed before the workflow was introduced are APPROVED (they carry
 * their original approver).
 */
public enum ExchangeRateStatus {
    DRAFT, PENDING_APPROVAL, APPROVED, REJECTED, INACTIVE
}
