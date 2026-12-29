package com.AccountReceivableManagement.repo.billing_data_acquisition;

import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingAcquisition;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BillingAcquisitionRepository extends JpaRepository<BillingAcquisition, UUID> {

    /** Every acquisition record (one per acquisition batch) of the configuration's billing period. */
    List<BillingAcquisition> findAllByBillingConfiguration_BillingConfigurationIdAndBillingPeriodStartAndBillingPeriodEnd(
            UUID billingConfigurationId,
            LocalDate billingPeriodStart,
            LocalDate billingPeriodEnd
    );

    /** The acquisition record of one acquisition batch (uk_billing_acq_snapshot). */
    Optional<BillingAcquisition> findFirstBySnapshotId(UUID snapshotId);

    Optional<BillingAcquisition> findFirstByBillingConfiguration_BillingConfigurationIdAndBillingPeriodStartAndBillingPeriodEnd(
            UUID billingConfigurationId,
            LocalDate billingPeriodStart,
            LocalDate billingPeriodEnd
    );

    Optional<BillingAcquisition> findFirstByProjectIdOrderByCreatedAtDesc(Long projectId);

    Optional<BillingAcquisition> findFirstByBillingConfiguration_BillingConfigurationIdOrderByCreatedAtDesc(UUID billingConfigurationId);

    /**
     * The configuration's most recent acquisition batches, newest billing period first.
     *
     * <p>Bounded because the Billing Data Acquisition console resolves one of these
     * per listed row: it needs the current period's batch (always the newest, so
     * always in range) and the most recent batch that produced an invoice. A
     * configuration billed weekly for years would otherwise load its whole history
     * to answer a ten-row page.
     */
    List<BillingAcquisition>
    findTop12ByBillingConfiguration_BillingConfigurationIdOrderByBillingPeriodEndDescCreatedAtDesc(
            UUID billingConfigurationId);

    List<BillingAcquisition> findByProjectId(Long projectId);

    /** Acquisition records are operational billing history; a configuration they reference must not be deleted. */
    boolean existsByBillingConfiguration_BillingConfigurationId(UUID billingConfigurationId);
}
