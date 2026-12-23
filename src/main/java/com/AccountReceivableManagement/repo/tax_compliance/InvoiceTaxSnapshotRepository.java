package com.AccountReceivableManagement.repo.tax_compliance;

import com.AccountReceivableManagement.entity.tax_compliance.InvoiceTaxSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InvoiceTaxSnapshotRepository extends JpaRepository<InvoiceTaxSnapshot, UUID> {

    Optional<InvoiceTaxSnapshot> findByInvoiceId(UUID invoiceId);

    /** Frozen (approved) documents of a period, optionally of one supplier GSTIN and one customer, oldest first. */
    @Query("SELECT s FROM InvoiceTaxSnapshot s WHERE s.frozen = true AND s.documentDate >= :from AND s.documentDate <= :to "
            + "AND (:gstin IS NULL OR s.supplierGstin = :gstin) AND (:clientId IS NULL OR s.clientId = :clientId) "
            + "ORDER BY s.documentDate, s.invoiceNumber")
    List<InvoiceTaxSnapshot> findFrozen(@Param("from") LocalDate from, @Param("to") LocalDate to,
                                        @Param("gstin") String gstin, @Param("clientId") UUID clientId);

    /**
     * Approved (or later) invoices dated in the period that have no frozen tax snapshot - they cannot be reported
     * in the Output GST register / GSTR-1 until GST context is configured. Rows: [invoiceId, invoiceNumber].
     */
    @Query("SELECT i.invoiceId, i.invoiceNumber FROM Invoice i WHERE i.invoiceDate >= :from AND i.invoiceDate <= :to "
            + "AND i.status IN (com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus.APPROVED, "
            + "com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus.READY_TO_SEND, "
            + "com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus.SENT) "
            + "AND NOT EXISTS (SELECT s.invoiceTaxSnapshotId FROM InvoiceTaxSnapshot s WHERE s.invoiceId = i.invoiceId "
            + "AND s.frozen = true) ORDER BY i.invoiceNumber")
    List<Object[]> findApprovedWithoutSnapshot(@Param("from") LocalDate from, @Param("to") LocalDate to);
}
