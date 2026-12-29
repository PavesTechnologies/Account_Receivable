package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.TaxDocument;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface TaxDocumentRepository extends JpaRepository<TaxDocument, UUID> {

    List<TaxDocument> findByRecordTypeAndRecordIdOrderByCreatedAtAsc(TaxRecordType recordType, UUID recordId);
}
