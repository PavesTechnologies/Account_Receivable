package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.CompanyGstRegistration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CompanyGstRegistrationRepository extends JpaRepository<CompanyGstRegistration, UUID> {

    List<CompanyGstRegistration> findAllByOrderByStateCodeAscEffectiveFromDesc();

    List<CompanyGstRegistration> findByGstinIgnoreCaseOrderByEffectiveFromDesc(String gstin);

    List<CompanyGstRegistration> findByIsDefaultTrue();
}
