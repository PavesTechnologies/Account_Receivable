package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.CustomerTdsCertificate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CustomerTdsCertificateRepository extends JpaRepository<CustomerTdsCertificate, UUID> {

    List<CustomerTdsCertificate> findByClientIdOrderByFinancialYearDescQuarterDesc(UUID clientId);

    boolean existsByCustomerTanIgnoreCaseAndCertificateNumberIgnoreCase(String customerTan, String certificateNumber);
}
