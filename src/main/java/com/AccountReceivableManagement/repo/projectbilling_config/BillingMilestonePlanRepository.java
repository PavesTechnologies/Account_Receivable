package com.AccountReceivableManagement.repo.projectbilling_config;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BillingMilestonePlanRepository extends JpaRepository<BillingMilestonePlan, UUID> {

    Optional<BillingMilestonePlan> findByBillingConfigurationAndIsActiveTrue(BillingConfiguration billingConfiguration);

    boolean existsByBillingConfigurationAndIsActiveTrue(BillingConfiguration billingConfiguration);

    /**
     * Every plan row of a configuration, the deactivated ones included. Deleting a plan only deactivates it, so a
     * configuration that is being deleted outright (BillingConfigurationServiceImpl.delete) has to clear these too -
     * they hold a non-null foreign key to the configuration.
     */
    List<BillingMilestonePlan> findByBillingConfiguration(BillingConfiguration billingConfiguration);

    void deleteByBillingConfiguration(BillingConfiguration billingConfiguration);

}
