package com.AccountReceivableManagement.entity_enums.tax_compliance;

/**
 * Tax-credit verification of a TDS deduction, derived (never stored) from its settlement and reconciliation statuses.
 * Verified only by a Tax Credit Import (Form 168 / 26AS / AIS) whose matching lines are final (booking status F) and
 * carry the company PAN, or by a manual reconciliation of a verified exception (note mandatory, audited):
 * <pre>
 * NOT_APPLICABLE  not an accepted deduction (pending acceptance, rejected, reversed): no TDS receivable to verify
 * PENDING         accepted; no verified tax credit yet (also a legacy REFLECTED_IN_26AS / certificate-only state)
 * VERIFIED        RECONCILED
 * MISMATCHED      the statement (or a certificate) disagrees with the deduction
 * NOT_REFLECTED   the company's own statement has no entry for the deduction
 * </pre>
 */
public enum TdsTaxCreditStatus {
    NOT_APPLICABLE, PENDING, VERIFIED, MISMATCHED, NOT_REFLECTED;

    public static TdsTaxCreditStatus of(TdsDeductionStatus status, TdsReconciliationStatus reconciliation) {
        if (status != TdsDeductionStatus.ACTIVE) {
            return NOT_APPLICABLE;
        }
        if (reconciliation == null) {
            return PENDING;
        }
        return switch (reconciliation) {
            case RECONCILED -> VERIFIED;
            case MISMATCHED -> MISMATCHED;
            case NOT_REFLECTED -> NOT_REFLECTED;
            default -> PENDING;
        };
    }
}
