package com.AccountReceivableManagement.service_interface.projectbilling_config;

import com.AccountReceivableManagement.dto.centralizeddto.PagedResponse;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationAuditResponseDto;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingAuditAction;

import java.util.List;
import java.util.UUID;

/**
 * Writes the billing configuration audit trail. Every method joins the caller's transaction, so an audit row
 * is committed with the change it describes and rolled back with it - the trail can never disagree with the data.
 */
public interface BillingConfigurationAuditService {

    /** Audited record types. Kept as constants rather than an enum so new child tables need no schema change. */
    String ENTITY_BILLING_CONFIGURATION = "BILLING_CONFIGURATION";
    String ENTITY_TM_RATE_CARD = "BILLING_TM_RATE_CARD";
    String ENTITY_TM_RATE_DISCOUNT = "BILLING_TM_RATE_DISCOUNT";

    /** One changed property. Values may be any type; they are formatted for storage (dates ISO, decimals plain). */
    record FieldChange(String fieldName, Object oldValue, Object newValue) {
    }

    /**
     * Records a whole-record action (no field diff), e.g. a rate card being created or superseded.
     */
    void recordAction(UUID billingConfigurationId,
                      String entityType,
                      UUID entityId,
                      BillingAuditAction action,
                      String remarks);

    /**
     * Records one row per field whose value actually changed. Unchanged fields are skipped (values are compared
     * semantically: {@code 5000.00} equals {@code 5000}, blank equals null), so no row is written when the edit
     * changed nothing.
     *
     * @return how many rows were written
     */
    int recordFieldChanges(UUID billingConfigurationId,
                           String entityType,
                           UUID entityId,
                           BillingAuditAction action,
                           String remarks,
                           List<FieldChange> changes);

    /**
     * One page of a billing configuration's audit trail, newest entry first.
     *
     * @param entityType optional filter, e.g. {@code BILLING_TM_RATE_CARD}; null or blank means every type
     * @param entityId   optional filter on one audited record, e.g. a single rate card; null means every record
     * @throws com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler.ResourceNotFoundException
     *         when no such billing configuration exists (an empty trail on a real configuration is a valid
     *         empty page, not a 404)
     */
    PagedResponse<BillingConfigurationAuditResponseDto> getAuditTrail(UUID billingConfigurationId,
                                                                      String entityType,
                                                                      UUID entityId,
                                                                      int page,
                                                                      int size);
}
