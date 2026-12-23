package com.AccountReceivableManagement.entity_enums.tax_compliance;

/**
 * Settlement effect of a customer TDS deduction. Only ACTIVE (accepted by Finance) deductions reduce an invoice balance.
 * <ul>
 *   <li>PENDING_ACCEPTANCE - the customer says it deducted TDS (customer-confirmed claim); recorded, awaiting a Finance
 *       decision ({@code ar.tax-compliance.tds-acceptance-required=true}). It reserves the amount against
 *       over-allocation but does NOT settle the invoice, so the customer still owes it.</li>
 *   <li>ACTIVE - accepted by Finance: settles the invoice and is a TDS receivable until reconciled.</li>
 *   <li>REJECTED - a claim Finance did not accept (or withdrew before acceptance); never settled anything.</li>
 *   <li>REVERSED - an accepted deduction undone later; it settled the invoice until its reversal.</li>
 * </ul>
 * Values are stored as text in VARCHAR(20) columns; no database change is needed for the new values.
 */
public enum TdsDeductionStatus {
    ACTIVE, REVERSED, PENDING_ACCEPTANCE, REJECTED
}
