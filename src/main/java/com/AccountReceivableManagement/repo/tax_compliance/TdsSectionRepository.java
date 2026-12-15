package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.TdsSection;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface TdsSectionRepository extends JpaRepository<TdsSection, UUID> {

    List<TdsSection> findBySectionCodeIgnoreCaseOrderByEffectiveFromDesc(String sectionCode);

    List<TdsSection> findAllByOrderBySectionCodeAscEffectiveFromDesc();
}
