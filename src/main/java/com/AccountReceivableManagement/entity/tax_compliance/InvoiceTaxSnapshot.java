package com.AccountReceivableManagement.entity.tax_compliance;

import com.AccountReceivableManagement.entity_enums.tax_compliance.GstDocumentType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstSupplyCategory;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstTreatment;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * The GST facts of one invoice as reviewed and frozen at Finance Manager approval: supplier and recipient GST
 * identity, place of supply, treatment, SAC, rates and the CGST / SGST / IGST / cess split, with references to the
 * exact configuration rows used. The amounts are those of the invoice's own (frozen) tax components; the invoice
 * total is never changed here. Once {@code frozen}, the row is the source of the Output GST register and GSTR-1.
 */
@Entity
@Table(
        name = "invoice_tax_snapshot",
        uniqueConstraints = @UniqueConstraint(name = "uk_invoice_tax_snapshot_invoice", columnNames = "invoice_id"),
        indexes = {
                @Index(name = "idx_invoice_tax_snapshot_date", columnList = "document_date"),
                @Index(name = "idx_invoice_tax_snapshot_client", columnList = "client_id"),
                @Index(name = "idx_invoice_tax_snapshot_rate", columnList = "exchange_rate_id")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class InvoiceTaxSnapshot {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "invoice_tax_snapshot_id")
    private UUID invoiceTaxSnapshotId;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "invoice_number", length = 30)
    private String invoiceNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "document_type", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private GstDocumentType documentType;

    /** Original invoice of a credit / debit note. */
    @Column(name = "original_invoice_id")
    private UUID originalInvoiceId;

    @Column(name = "document_date", nullable = false)
    private LocalDate documentDate;

    @Column(name = "client_id", nullable = false)
    private UUID clientId;

    @Column(name = "client_name", length = 255)
    private String clientName;

    @Column(name = "currency_code", length = 10)
    private String currencyCode;

    // ------------------------------------------------------------ parties and place of supply

    @Column(name = "gst_registration_id")
    private UUID gstRegistrationId;

    @Column(name = "supplier_gstin", length = 15)
    private String supplierGstin;

    @Column(name = "supplier_state_code", length = 2)
    private String supplierStateCode;

    @Column(name = "customer_tax_profile_id")
    private UUID customerTaxProfileId;

    @Column(name = "customer_gstin", length = 15)
    private String customerGstin;

    @Column(name = "customer_state_code", length = 2)
    private String customerStateCode;

    @Column(name = "place_of_supply_state_code", length = 2)
    private String placeOfSupplyStateCode;

    @Column(name = "place_of_supply", length = 100)
    private String placeOfSupply;

    @Enumerated(EnumType.STRING)
    @Column(name = "gst_treatment", nullable = false, length = 30, columnDefinition = "VARCHAR(30)")
    private GstTreatment gstTreatment;

    @Enumerated(EnumType.STRING)
    @Column(name = "supply_category", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private GstSupplyCategory supplyCategory;

    @Column(name = "lut_id")
    private UUID lutId;

    @Column(name = "lut_reference_number", length = 50)
    private String lutReferenceNumber;

    // ------------------------------------------------------------ rates and amounts

    @Column(name = "sac_code", length = 10)
    private String sacCode;

    @Column(name = "gst_rate_id")
    private UUID gstRateId;

    /** The existing tax configuration the invoice's tax calculation used. */
    @Column(name = "tax_configuration_id")
    private UUID taxConfigurationId;

    @Column(name = "tax_calculation_id")
    private UUID taxCalculationId;

    @Column(name = "gst_rate", precision = 9, scale = 4)
    private BigDecimal gstRate;

    @Column(name = "taxable_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal taxableAmount;

    @Column(name = "cgst_rate", precision = 9, scale = 4)
    private BigDecimal cgstRate;

    @Column(name = "cgst_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal cgstAmount;

    @Column(name = "sgst_rate", precision = 9, scale = 4)
    private BigDecimal sgstRate;

    @Column(name = "sgst_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal sgstAmount;

    @Column(name = "igst_rate", precision = 9, scale = 4)
    private BigDecimal igstRate;

    @Column(name = "igst_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal igstAmount;

    @Column(name = "cess_rate", precision = 9, scale = 4)
    private BigDecimal cessRate;

    @Column(name = "cess_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal cessAmount;

    @Column(name = "total_gst", nullable = false, precision = 19, scale = 2)
    private BigDecimal totalGst;

    @Column(name = "grand_total", nullable = false, precision = 19, scale = 2)
    private BigDecimal grandTotal;

    // ------------------------------------------------------------ INR values (GST is reported in INR)

    /** Document currency -> INR rate used (1 for INR documents), from the approved exchange-rate master. */
    @Column(name = "exchange_rate", precision = 19, scale = 8)
    private BigDecimal exchangeRate;

    /** Effective date of the rate record that was used (equals the document date under the EXACT_DATE policy). */
    @Column(name = "exchange_rate_date")
    private LocalDate exchangeRateDate;

    /** The {@code currency_exchange_rate} row used (null for INR documents, which need no rate). */
    @Column(name = "exchange_rate_id", length = 36)
    private String exchangeRateId;

    /** {@code revision} of that row when it was used, so a later correction of the row can be told apart. */
    @Column(name = "exchange_rate_revision")
    private Integer exchangeRateRevision;

    @Column(name = "exchange_rate_source", length = 255)
    private String exchangeRateSource;

    /** MANUAL, AUTHORIZED_EXTERNAL_SOURCE, or IDENTITY for INR documents. */
    @Column(name = "exchange_rate_source_type", length = 30)
    private String exchangeRateSourceType;

    @Column(name = "exchange_rate_source_reference", length = 500)
    private String exchangeRateSourceReference;

    /** EXACT_DATE or LATEST_ON_OR_BEFORE: the lookup policy in force when the rate was selected. */
    @Column(name = "exchange_rate_policy", length = 30)
    private String exchangeRatePolicy;

    @Column(name = "reporting_currency", length = 10)
    private String reportingCurrency;

    @Column(name = "converted_at")
    private LocalDateTime convertedAt;

    @Column(name = "taxable_amount_inr", precision = 19, scale = 2)
    private BigDecimal taxableAmountInr;

    @Column(name = "cgst_amount_inr", precision = 19, scale = 2)
    private BigDecimal cgstAmountInr;

    @Column(name = "sgst_amount_inr", precision = 19, scale = 2)
    private BigDecimal sgstAmountInr;

    @Column(name = "igst_amount_inr", precision = 19, scale = 2)
    private BigDecimal igstAmountInr;

    @Column(name = "cess_amount_inr", precision = 19, scale = 2)
    private BigDecimal cessAmountInr;

    @Column(name = "total_gst_inr", precision = 19, scale = 2)
    private BigDecimal totalGstInr;

    @Column(name = "grand_total_inr", precision = 19, scale = 2)
    private BigDecimal grandTotalInr;

    /** Problems found at review (e.g. "invoice tax components disagree with the determined treatment"). */
    @Column(name = "validation_messages", length = 2000)
    private String validationMessages;

    @Column(name = "consistent", nullable = false)
    private Boolean consistent;

    /** Determination input/output as JSON, for audit of how the treatment was reached. */
    @Lob
    @Column(name = "calculation_snapshot", columnDefinition = "LONGTEXT")
    private String calculationSnapshot;

    @Column(name = "frozen", nullable = false)
    private Boolean frozen;

    @Column(name = "frozen_at")
    private LocalDateTime frozenAt;

    @Column(name = "frozen_by", length = 100)
    private String frozenBy;

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
