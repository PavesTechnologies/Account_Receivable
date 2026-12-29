package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CustomerTaxProfileRepository extends JpaRepository<CustomerTaxProfile, UUID> {

    List<CustomerTaxProfile> findByClientIdOrderByEffectiveFromDesc(UUID clientId);

    List<CustomerTaxProfile> findAllByOrderByClientNameAscEffectiveFromDesc();
}
