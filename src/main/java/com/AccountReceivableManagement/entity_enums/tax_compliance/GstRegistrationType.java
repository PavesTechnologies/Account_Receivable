package com.AccountReceivableManagement.entity_enums.tax_compliance;

/** GST registration type of the company or of a customer. */
public enum GstRegistrationType {
    REGULAR, COMPOSITION, UNREGISTERED, SEZ_UNIT, SEZ_DEVELOPER, OVERSEAS, UIN_HOLDER;

    public boolean isSez() {
        return this == SEZ_UNIT || this == SEZ_DEVELOPER;
    }
}
