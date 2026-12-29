package com.AccountReceivableManagement.repo.projectbilling_config;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfigurationAudit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface BillingConfigurationAuditRepository extends JpaRepository<BillingConfigurationAudit, UUID> {

    /** Whole history of one billing setup, newest first. */
    List<BillingConfigurationAudit> findByBillingConfigurationIdOrderByPerformedAtDesc(UUID billingConfigurationId);

    /** History of one audited record (one rate card, say), oldest first. */
    List<BillingConfigurationAudit> findByEntityTypeAndEntityIdOrderByPerformedAtAsc(String entityType, UUID entityId);

    /*
     * Paged reads for the audit-trail endpoint. The three overloads replace a single query with nullable
     * filters: Hibernate cannot infer the type of a null UUID parameter in an "IS NULL" comparison, and a
     * query that fails only when a filter is omitted is worse than three derived queries. Ordering is applied
     * by the caller's Pageable (performedAt descending, then audit id, so a page boundary never repeats or
     * skips a row - every row written by one action shares that action's timestamp).
     */

    Page<BillingConfigurationAudit> findByBillingConfigurationId(
            UUID billingConfigurationId, Pageable pageable);

    Page<BillingConfigurationAudit> findByBillingConfigurationIdAndEntityType(
            UUID billingConfigurationId, String entityType, Pageable pageable);

    Page<BillingConfigurationAudit> findByBillingConfigurationIdAndEntityTypeAndEntityId(
            UUID billingConfigurationId, String entityType, UUID entityId, Pageable pageable);

    Page<BillingConfigurationAudit> findByBillingConfigurationIdAndEntityId(
            UUID billingConfigurationId, UUID entityId, Pageable pageable);
}
