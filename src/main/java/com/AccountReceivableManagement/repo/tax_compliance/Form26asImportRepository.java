package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.Form26asImport;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface Form26asImportRepository extends JpaRepository<Form26asImport, UUID> {

    boolean existsByActiveChecksum(String activeChecksum);

    List<Form26asImport> findAllByOrderByCreatedAtDesc();
}
