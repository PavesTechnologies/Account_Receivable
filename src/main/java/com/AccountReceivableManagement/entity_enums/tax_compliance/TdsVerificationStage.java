package com.AccountReceivableManagement.entity_enums.tax_compliance;

/**
 * One business-level TDS verification stage, derived (never stored) from a deduction's settlement status
 * ({@link TdsDeductionStatus}) and tax-evidence status ({@link TdsReconciliationStatus}):
 * <pre>
 * EXPECTED             informational expected TDS of an invoice (InvoiceExpectedTds) - never a deduction
 * CUSTOMER_CONFIRMED   PENDING_ACCEPTANCE: claimed by the customer, awaiting Finance acceptance; does not settle
 * PENDING_VERIFICATION ACTIVE + DEDUCTED_BY_CUSTOMER / CERTIFICATE_PENDING / CERTIFICATE_RECEIVED / REFLECTED_IN_26AS:
 *                      accepted (settles the invoice), tax credit not yet verified by a Tax Credit Import (a certificate
 *                      is customer evidence, not a verified credit)
 * CERTIFICATE_PENDING  no longer produced (certificate registration is not a verification step); kept for API values
 * CREDIT_PENDING       no longer produced; kept for API values
 * RECONCILED           ACTIVE + RECONCILED: tax credit verified (final entry, company PAN) or a manual exception
 * DISCREPANCY          ACTIVE + MISMATCHED / NOT_REFLECTED
 * REJECTED             REJECTED: claim not accepted; never settled the invoice
 * REVERSED             REVERSED: accepted deduction undone
 * </pre>
 */
public enum TdsVerificationStage {
    EXPECTED, CUSTOMER_CONFIRMED, PENDING_VERIFICATION, CERTIFICATE_PENDING, CREDIT_PENDING, RECONCILED, DISCREPANCY,
    REJECTED, REVERSED;

    public static TdsVerificationStage of(TdsDeductionStatus status, TdsReconciliationStatus reconciliation) {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case PENDING_ACCEPTANCE -> CUSTOMER_CONFIRMED;
            case REJECTED -> REJECTED;
            case REVERSED -> REVERSED;
            case ACTIVE -> reconciliation == null ? PENDING_VERIFICATION : switch (reconciliation) {
                case DEDUCTED_BY_CUSTOMER, CERTIFICATE_PENDING, CERTIFICATE_RECEIVED, REFLECTED_IN_26AS ->
                        PENDING_VERIFICATION;
                case RECONCILED -> RECONCILED;
                case MISMATCHED, NOT_REFLECTED -> DISCREPANCY;
                case REVERSED, REJECTED -> PENDING_VERIFICATION; // not reachable for an ACTIVE deduction
            };
        };
    }
}
