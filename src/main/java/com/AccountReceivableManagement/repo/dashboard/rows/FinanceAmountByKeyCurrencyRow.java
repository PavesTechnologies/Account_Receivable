package com.AccountReceivableManagement.repo.dashboard.rows;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * An amount attached to some key, in the currency it was recorded in.
 *
 * <p>Used for the payments and adjustments applied to a receivable. They are
 * kept in their own currency so the caller can net them against the
 * receivable's original amount before converting: netting first means a fully
 * settled invoice is exactly zero, where converting each movement at its own
 * rate would leave an exchange difference behind that reads as a balance the
 * customer still owes.
 */
public record FinanceAmountByKeyCurrencyRow(UUID key, String currency, BigDecimal amount) {
}
