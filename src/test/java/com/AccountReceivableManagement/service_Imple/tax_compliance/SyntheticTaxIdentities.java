package com.AccountReceivableManagement.service_Imple.tax_compliance;

/**
 * SYNTHETIC tax identities for tests and local demos - NOT real taxpayers, never to be used in a shared or production
 * database.
 * <p>
 * Why these values cannot belong to anyone: the 4th character of a PAN is the holder-status code allotted by the
 * Income Tax Department (P, C, H, F, A, T, B, L, J, G). Every PAN here has {@code Z} in that position, which is not an
 * allotted status, so it is not an issuable PAN - and a GSTIN embeds its holder's PAN (characters 3-12), so no GSTIN
 * built on it can be a real registration. The {@code SYN} prefix makes the intent visible wherever the value appears.
 * <p>
 * They still pass the application's real validation unchanged ({@link TaxIdentifiers}): the PAN / TAN / GSTIN
 * patterns, the GSTIN mod-36 check character, the state-code prefix and the embedded-PAN consistency. The check
 * characters were computed independently of {@link TaxIdentifiers} (published GSTIN check-digit algorithm) and are
 * hard-coded, so {@code SyntheticTaxIdentitiesTest} cross-checks the application's implementation rather than reusing it.
 * <p>
 * TANs have no structurally reserved character, so a synthetic TAN cannot be proven unallotted; {@code SYNZ00001Z} is
 * marked synthetic the same way and must likewise never leave test data.
 */
public final class SyntheticTaxIdentities {

    private SyntheticTaxIdentities() {
    }

    // ------------------------------------------------------------ customer, Karnataka (intra-state with the supplier)

    /** Synthetic customer PAN (4th character Z = no allotted holder status). */
    public static final String CUSTOMER_PAN = "SYNZC0001Z";

    /** Synthetic customer GSTIN: state 29 + {@link #CUSTOMER_PAN} + entity 1 + Z + check character T. */
    public static final String CUSTOMER_GSTIN_KA = "29SYNZC0001Z1ZT";

    public static final String CUSTOMER_STATE_CODE_KA = "29";
    public static final String CUSTOMER_STATE_NAME_KA = "Karnataka";

    /** Synthetic deductor TAN of the customer (TDS). */
    public static final String CUSTOMER_TAN = "SYNZ00001Z";

    // ------------------------------------------------------------ customer, Maharashtra (inter-state)

    public static final String OTHER_STATE_CUSTOMER_PAN = "SYNZD0001Z";

    /** Synthetic customer GSTIN: state 27 + {@link #OTHER_STATE_CUSTOMER_PAN} + 1 + Z + check character W. */
    public static final String CUSTOMER_GSTIN_MH = "27SYNZD0001Z1ZW";

    public static final String CUSTOMER_STATE_CODE_MH = "27";
    public static final String CUSTOMER_STATE_NAME_MH = "Maharashtra";

    // ------------------------------------------------------------ customer, Telangana (inter-state)

    /** Synthetic customer PAN (4th character Z = no allotted holder status; T = Telangana, for readability only). */
    public static final String TELANGANA_CUSTOMER_PAN = "SYNZT0001Z";

    /** Synthetic customer GSTIN: state 36 + {@link #TELANGANA_CUSTOMER_PAN} + 1 + Z + check character H. */
    public static final String CUSTOMER_GSTIN_TS = "36SYNZT0001Z1ZH";

    public static final String CUSTOMER_STATE_CODE_TS = "36";
    public static final String CUSTOMER_STATE_NAME_TS = "Telangana";

    // ------------------------------------------------------------ supplier (the invoicing company) registrations

    public static final String SUPPLIER_PAN = "SYNZS0001Z";

    /** Synthetic supplier GSTIN in Karnataka (29); check character D. */
    public static final String SUPPLIER_GSTIN_KA = "29SYNZS0001Z1ZD";

    /** Synthetic supplier GSTIN in Maharashtra (27); check character H. */
    public static final String SUPPLIER_GSTIN_MH = "27SYNZS0001Z1ZH";

    /** Synthetic supplier GSTIN in Delhi (07); check character J. */
    public static final String SUPPLIER_GSTIN_DL = "07SYNZS0001Z1ZJ";
}
