package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.Form26asEntry;
import com.AccountReceivableManagement.entity_enums.tax_compliance.Form26asEntryStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface Form26asEntryRepository extends JpaRepository<Form26asEntry, UUID> {

    List<Form26asEntry> findByForm26asImportIdOrderByLineNumberAsc(UUID importId);

    List<Form26asEntry> findByStatusOrderByFinancialYearAscQuarterAsc(Form26asEntryStatus status);
}
