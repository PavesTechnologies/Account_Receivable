package com.AccountReceivableManagement.entity_enums.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsDeduction;
import com.AccountReceivableManagement.service_Imple.tax_compliance.TdsSettlementService;

/**
 * Customer deduction evidence of a TDS deduction, derived (never stored): what the customer supplied to support its
 * claim - a stored document, its reference, or a Form 131 / 16A number or linked certificate. Independent of the tax
 * credit ({@link TdsTaxCreditStatus}): evidence is not proof that the credit reached the company's statement.
 */
public enum TdsEvidenceStatus {
    PROVIDED, NOT_PROVIDED;

    public static TdsEvidenceStatus of(CustomerTdsDeduction d) {
        return TdsSettlementService.hasEvidence(d) ? PROVIDED : NOT_PROVIDED;
    }
}
