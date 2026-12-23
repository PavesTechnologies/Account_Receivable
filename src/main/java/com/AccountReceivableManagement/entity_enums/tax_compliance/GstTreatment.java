package com.AccountReceivableManagement.entity_enums.tax_compliance;

/**
 * GST treatment of one supply. Intra-state: CGST + SGST. Inter-state, export with payment and SEZ with payment: IGST.
 * Export / SEZ under a valid LUT: zero-rated without payment of IGST. NON_TAXABLE only when the approved customer
 * profile says GST does not apply.
 */
public enum GstTreatment {
    INTRA_STATE, INTER_STATE, EXPORT_WITH_IGST, EXPORT_UNDER_LUT, SEZ_WITH_IGST, SEZ_UNDER_LUT, NON_TAXABLE;

    public boolean underLut() {
        return this == EXPORT_UNDER_LUT || this == SEZ_UNDER_LUT;
    }

    public boolean intraState() {
        return this == INTRA_STATE;
    }
}
