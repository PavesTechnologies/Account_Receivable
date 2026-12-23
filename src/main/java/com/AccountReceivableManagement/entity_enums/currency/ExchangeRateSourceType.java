package com.AccountReceivableManagement.entity_enums.currency;

/**
 * Where a rate came from. Either way it is DRAFT until a Finance Manager approves it: nothing retrieved from an
 * external source is ever usable automatically.
 */
public enum ExchangeRateSourceType {
    /** Typed in by Finance from a publication / treasury memo. */
    MANUAL,
    /** Retrieved from an externally authorized source (needs a source reference). No such adapter exists yet. */
    AUTHORIZED_EXTERNAL_SOURCE
}
