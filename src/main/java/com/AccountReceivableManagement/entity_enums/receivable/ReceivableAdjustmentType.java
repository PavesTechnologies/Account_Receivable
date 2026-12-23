package com.AccountReceivableManagement.entity_enums.receivable;

/**
 * Approved non-cash adjustment of an invoice's receivable. CREDIT_NOTE (GST document, reduces what is owed),
 * DEBIT_NOTE (GST document, increases what is owed), WRITE_OFF (no GST effect, reduces what is owed).
 */
public enum ReceivableAdjustmentType {
    CREDIT_NOTE, DEBIT_NOTE, WRITE_OFF;

    /** +1 when the adjustment reduces the balance, -1 when it increases it. */
    public int reductionSign() {
        return this == DEBIT_NOTE ? -1 : 1;
    }

    public boolean gstDocument() {
        return this != WRITE_OFF;
    }

    public String numberPrefix() {
        return switch (this) {
            case CREDIT_NOTE -> "CN";
            case DEBIT_NOTE -> "DN";
            case WRITE_OFF -> "WO";
        };
    }
}
