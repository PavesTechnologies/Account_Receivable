package com.AccountReceivableManagement.entity_enums.projectbilling_config;

/**
 * What happened to an audited record of a billing configuration.
 *
 * <p>{@code SUPERSEDED} / {@code REPLACED} are the two halves of a close-and-replace edit: the old row is
 * deactivated ({@code SUPERSEDED}) and a new active row carries the new values ({@code REPLACED}), so the
 * trail shows both ids.</p>
 */
public enum BillingAuditAction {
    CREATED,
    UPDATED,
    SUPERSEDED,
    REPLACED,
    DEACTIVATED,
    DELETED
}
