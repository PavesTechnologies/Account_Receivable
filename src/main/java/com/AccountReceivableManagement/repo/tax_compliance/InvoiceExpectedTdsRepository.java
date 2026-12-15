package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.InvoiceExpectedTds;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface InvoiceExpectedTdsRepository extends JpaRepository<InvoiceExpectedTds, UUID> {

    Optional<InvoiceExpectedTds> findByInvoiceId(UUID invoiceId);
}
