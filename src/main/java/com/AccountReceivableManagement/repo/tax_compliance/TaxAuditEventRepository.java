package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.TaxAuditEvent;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TaxRecordType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface TaxAuditEventRepository extends JpaRepository<TaxAuditEvent, UUID> {

    List<TaxAuditEvent> findByRecordTypeAndRecordIdOrderByOccurredAtAsc(TaxRecordType recordType, UUID recordId);
}
