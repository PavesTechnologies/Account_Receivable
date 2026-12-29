package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.LutRegistration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface LutRegistrationRepository extends JpaRepository<LutRegistration, UUID> {

    List<LutRegistration> findByGstRegistrationIdOrderByValidFromDesc(UUID gstRegistrationId);

    List<LutRegistration> findAllByOrderByValidFromDesc();

    boolean existsByLutReferenceNumberIgnoreCase(String lutReferenceNumber);
}
