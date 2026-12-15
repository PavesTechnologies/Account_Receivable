package com.AccountReceivableManagement.dto.tax_compliance;

import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.Form26asEntryStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.Form26asImportStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstDocumentType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstRegistrationType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstReturnStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstSupplyCategory;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstTreatment;
import com.AccountReceivableManagement.entity_enums.tax_compliance.LutVerificationStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsCalculationBasis;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsDeductionStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsReconciliationStatus;
import com.AccountReceivableManagement.entity_enums.tax_compliance.TdsThresholdType;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request/response contracts of GST, TDS and LUT compliance. Persistence entities are never exposed. */
public final class TaxComplianceDtos {

    private TaxComplianceDtos() {
    }

    // ================================================================ shared

    public record ReasonRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    public record CommentRequest(@Size(max = 1000) String comment) {
    }

    public record AuditEventView(String action, String fromState, String toState, String note, String actorName,
                                 LocalDateTime occurredAt) {
    }

    public record DocumentView(UUID documentId, String fileName, String contentType, Long sizeBytes,
                               String uploadedBy, LocalDateTime createdAt) {
    }

    /** Maker-checker state common to every configuration record. */
    public record ApprovalView(boolean active, ApprovalStatus approvalStatus, String createdBy, String approvedBy,
                               LocalDateTime approvedAt, String rejectionReason, LocalDateTime createdAt,
                               LocalDateTime updatedAt) {
    }

    // ================================================================ Level 1A - TDS sections

    public record TdsSectionRequest(
            @NotBlank @Size(max = 20) String sectionCode,
            @NotBlank @Size(max = 150) String sectionName,
            @Size(max = 255) String natureOfPayment,
            @Size(max = 1000) String description,
            @NotNull @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal tdsRate,
            @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal rateWithoutPan,
            Boolean panRequired,
            @DecimalMin("0.00") BigDecimal thresholdAmount,
            @NotNull TdsThresholdType thresholdType,
            @NotNull TdsCalculationBasis calculationBasis,
            Boolean lowerDeductionAllowed,
            @Size(max = 2000) String deductionConditions,
            @NotNull LocalDate effectiveFrom,
            LocalDate effectiveTo) {
    }

    public record TdsSectionView(UUID tdsSectionId, String sectionCode, String sectionName, String natureOfPayment,
                                 String description, BigDecimal tdsRate, BigDecimal rateWithoutPan, boolean panRequired,
                                 BigDecimal thresholdAmount, TdsThresholdType thresholdType,
                                 TdsCalculationBasis calculationBasis, boolean lowerDeductionAllowed,
                                 String deductionConditions, LocalDate effectiveFrom, LocalDate effectiveTo,
                                 ApprovalView approval, List<AuditEventView> history) {
    }

    // ================================================================ Level 1B - GST

    public record GstRegistrationRequest(
            @NotBlank @Size(max = 15) String gstin,
            @NotBlank @Size(max = 255) String legalName,
            @Size(max = 255) String tradeName,
            @NotBlank @Size(max = 100) String stateName,
            @NotBlank @Size(max = 2) String stateCode,
            @NotNull GstRegistrationType registrationType,
            @Size(max = 10) String defaultSacCode,
            Boolean isDefault,
            @NotNull LocalDate effectiveFrom,
            LocalDate effectiveTo) {
    }

    public record GstRegistrationView(UUID gstRegistrationId, String gstin, String legalName, String tradeName,
                                      String stateName, String stateCode, GstRegistrationType registrationType,
                                      String defaultSacCode, boolean isDefault, LocalDate effectiveFrom,
                                      LocalDate effectiveTo, ApprovalView approval, List<AuditEventView> history) {
    }

    public record SacCodeRequest(@NotBlank @Size(max = 10) String sacCode,
                                 @NotBlank @Size(max = 500) String description) {
    }

    public record SacCodeView(UUID sacCodeId, String sacCode, String description, ApprovalView approval) {
    }

    public record GstRateRequest(
            @NotBlank @Size(max = 10) String sacCode,
            @NotNull @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal gstRate,
            @NotNull @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal cgstRate,
            @NotNull @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal sgstRate,
            @NotNull @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal igstRate,
            @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal cessRate,
            @NotNull LocalDate effectiveFrom,
            LocalDate effectiveTo) {
    }

    public record GstRateView(UUID gstRateId, String sacCode, BigDecimal gstRate, BigDecimal cgstRate,
                              BigDecimal sgstRate, BigDecimal igstRate, BigDecimal cessRate, LocalDate effectiveFrom,
                              LocalDate effectiveTo, ApprovalView approval, List<AuditEventView> history) {
    }

    // ================================================================ Level 1C - LUT

    public record LutRequest(
            @NotBlank @Size(max = 50) String lutReferenceNumber,
            @NotNull UUID gstRegistrationId,
            @NotBlank @Size(max = 7) String financialYear,
            @NotNull LocalDate validFrom,
            @NotNull LocalDate validTo,
            @Size(max = 500) String documentReference,
            @Size(max = 1000) String remarks) {
    }

    public record LutVerificationRequest(@NotNull LutVerificationStatus verificationStatus,
                                         @Size(max = 1000) String remarks) {
    }

    /** {@code validityState}: VALID, EXPIRING_SOON, EXPIRED, NOT_YET_VALID or NOT_USABLE (not approved/verified). */
    public record LutView(UUID lutId, String lutReferenceNumber, UUID gstRegistrationId, String gstin,
                          String financialYear, LocalDate validFrom, LocalDate validTo, String documentReference,
                          UUID documentId, LutVerificationStatus verificationStatus, String verifiedBy,
                          LocalDateTime verifiedAt, String remarks, String validityState, Long daysToExpiry,
                          ApprovalView approval, List<DocumentView> documents, List<AuditEventView> history) {
    }

    // ================================================================ Level 2 - customer tax profile

    public record CustomerTaxProfileRequest(
            @NotNull UUID clientId,
            @NotNull GstRegistrationType registrationType,
            @Size(max = 15) String gstin,
            @Size(max = 10) String pan,
            @Size(max = 10) String tan,
            @Size(max = 100) String stateName,
            @Size(max = 2) String stateCode,
            @Size(max = 3) String countryCode,
            Boolean gstApplicable,
            @Size(max = 10) String defaultSacCode,
            Boolean tdsApplicable,
            @Size(max = 20) String tdsSectionCode,
            @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal tdsRateOverride,
            @Size(max = 500) String tdsRateOverrideReason,
            @Size(max = 50) String lowerDeductionCertificateNumber,
            @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal lowerDeductionRate,
            LocalDate certificateValidFrom,
            LocalDate certificateValidTo,
            @DecimalMin("0.00") BigDecimal certificateAmountLimit,
            @Size(max = 500) String supportingDocumentReference,
            @NotNull LocalDate effectiveFrom,
            LocalDate effectiveTo) {
    }

    public record CustomerTaxProfileView(UUID customerTaxProfileId, UUID clientId, String clientName,
                                         GstRegistrationType registrationType, String gstin, String pan, String tan,
                                         String stateName, String stateCode, String countryCode, boolean gstApplicable,
                                         String defaultSacCode, boolean tdsApplicable, String tdsSectionCode,
                                         BigDecimal tdsRateOverride, String tdsRateOverrideReason,
                                         String lowerDeductionCertificateNumber, BigDecimal lowerDeductionRate,
                                         LocalDate certificateValidFrom, LocalDate certificateValidTo,
                                         BigDecimal certificateAmountLimit, String supportingDocumentReference,
                                         UUID supportingDocumentId, LocalDate effectiveFrom, LocalDate effectiveTo,
                                         ApprovalView approval, List<DocumentView> documents,
                                         List<AuditEventView> history) {
    }

    // ================================================================ Level 3/4 - determination, snapshot, expected TDS

    /** Tax preview for a customer: nothing is saved. {@code taxableAmount} is the billing amount before GST. */
    public record TaxPreviewRequest(@NotNull UUID clientId, @NotNull @DecimalMin("0.00") BigDecimal taxableAmount,
                                    LocalDate documentDate, @Size(max = 10) String sacCode) {
    }

    public record GstBreakdown(GstTreatment treatment, GstSupplyCategory supplyCategory, String supplierGstin,
                               String supplierStateCode, String customerGstin, String customerStateCode,
                               String placeOfSupplyStateCode, String placeOfSupply, String sacCode, UUID gstRateId,
                               BigDecimal gstRate, BigDecimal cgstRate, BigDecimal sgstRate, BigDecimal igstRate,
                               BigDecimal cessRate, BigDecimal taxableAmount, BigDecimal cgstAmount,
                               BigDecimal sgstAmount, BigDecimal igstAmount, BigDecimal cessAmount, BigDecimal totalGst,
                               BigDecimal grandTotal, UUID lutId, String lutReferenceNumber, List<String> notes) {
    }

    /** Informational: never reduces any invoice total or balance. */
    public record ExpectedTdsView(boolean tdsApplicable, String sectionCode, String calculationBasis,
                                  BigDecimal baseAmount, BigDecimal appliedRate, BigDecimal expectedAmount,
                                  String rateSource, String explanation, BigDecimal netReceivableIfDeducted) {
    }

    public record TaxPreview(UUID clientId, LocalDate documentDate, GstBreakdown gst, ExpectedTdsView expectedTds) {
    }

    public record InvoiceTaxReview(UUID invoiceId, String invoiceNumber, GstDocumentType documentType,
                                   LocalDate documentDate, String currencyCode, GstBreakdown gst,
                                   ExpectedTdsView expectedTds, boolean consistent, List<String> validationMessages,
                                   boolean frozen, LocalDateTime frozenAt, String frozenBy, UUID taxCalculationId,
                                   UUID taxConfigurationId) {
    }

    // ================================================================ Level 5 - TDS settlement

    /**
     * TDS the customer deducted from one invoice. {@code sectionCode} and {@code customerTan} default to the customer's
     * approved tax profile. {@code baseAmount} defaults to the invoice's TDS base under the section's calculation
     * basis (taxable value or invoice total).
     */
    public record TdsLine(
            @NotNull @DecimalMin("0.01") BigDecimal tdsAmount,
            @DecimalMin("0.01") BigDecimal baseAmount,
            @Size(max = 20) String sectionCode,
            @Size(max = 10) String customerTan,
            LocalDate deductionDate,
            @Size(max = 50) String certificateNumber,
            @Size(max = 500) String supportingDocumentReference,
            @Size(max = 1000) String remarks) {
    }

    /** TDS settlement without (or after) the bank receipt: {@code paymentId} optional, must be POSTED when given. */
    public record TdsDeductionRequest(
            @NotNull UUID invoiceId,
            UUID paymentId,
            @NotNull @jakarta.validation.Valid TdsLine tds,
            @Size(max = 100) String idempotencyKey) {
    }

    public record TdsDeductionView(UUID tdsDeductionId, UUID invoiceId, String invoiceNumber, UUID clientId,
                                   String clientName, UUID paymentId, UUID paymentAllocationId, String currencyCode,
                                   String sectionCode, BigDecimal tdsRate, BigDecimal expectedRate,
                                   BigDecimal baseAmount, BigDecimal deductedAmount, BigDecimal rateVarianceAmount,
                                   LocalDate deductionDate, String customerTan, String financialYear, String quarter,
                                   UUID certificateId, String certificateNumber, UUID supportingDocumentId,
                                   String supportingDocumentReference, TdsDeductionStatus status,
                                   TdsReconciliationStatus reconciliationStatus, boolean evidencePending,
                                   String reconciliationNote, String remarks, String recordedBy,
                                   LocalDateTime recordedAt, String reversedBy, LocalDateTime reversedAt,
                                   String reversalReason) {
    }

    /** Settlement of one invoice: invoice total = bank/cash + TDS + outstanding (other adjustments: none exist in AR). */
    public record InvoiceSettlement(UUID invoiceId, String invoiceNumber, UUID clientId, String currencyCode,
                                    BigDecimal invoiceTotal, BigDecimal bankReceived, BigDecimal tdsSettled,
                                    BigDecimal otherAdjustments, BigDecimal totalSettled, BigDecimal outstanding,
                                    String settlementStatus, ExpectedTdsView expectedTds,
                                    List<TdsDeductionView> tdsDeductions) {
    }

    public record TdsReceivableSummary(String financialYear, String quarter, String sectionCode, String customerTan,
                                       UUID clientId, String clientName, long deductions, BigDecimal deductedAmount,
                                       Map<TdsReconciliationStatus, BigDecimal> byReconciliationStatus) {
    }

    // ================================================================ Level 7 - reconciliation

    public record TdsCertificateRequest(
            @NotNull UUID clientId,
            @NotBlank @Size(max = 50) String certificateNumber,
            @NotBlank @Size(max = 10) String customerTan,
            @NotBlank @Size(max = 20) String sectionCode,
            @NotBlank @Size(max = 7) String financialYear,
            @NotBlank @Size(max = 2) String quarter,
            LocalDate certificateDate,
            @NotNull @DecimalMin("0.00") BigDecimal certifiedAmount,
            List<UUID> tdsDeductionIds,
            @Size(max = 1000) String remarks) {
    }

    public record TdsCertificateView(UUID certificateId, UUID clientId, String certificateNumber, String customerTan,
                                     String sectionCode, String financialYear, String quarter,
                                     LocalDate certificateDate, BigDecimal certifiedAmount, BigDecimal linkedAmount,
                                     BigDecimal differenceAmount, UUID documentId, String remarks, String createdBy,
                                     LocalDateTime createdAt, List<UUID> tdsDeductionIds) {
    }

    public record ManualReconciliationRequest(@NotNull TdsReconciliationStatus reconciliationStatus,
                                              @NotBlank @Size(max = 1000) String note) {
    }

    public record Form26asEntryView(UUID entryId, int lineNumber, String deductorName, String deductorTan,
                                    String sectionCode, LocalDate transactionDate, String financialYear,
                                    String quarter, BigDecimal amountPaid, BigDecimal tdsAmount, String bookingStatus,
                                    Form26asEntryStatus status, UUID clientId, BigDecimal arTdsAmount,
                                    BigDecimal differenceAmount, String message) {
    }

    public record Form26asImportView(UUID importId, String sourceType, String financialYear, String fileName,
                                     Form26asImportStatus status, int totalLines, int invalidLines,
                                     Integer matchedLines, String importedBy, LocalDateTime createdAt,
                                     String confirmedBy, LocalDateTime confirmedAt, List<Form26asEntryView> entries) {
    }

    // ================================================================ Level 8 - GST reporting

    public record OutputGstLine(UUID invoiceId, String invoiceNumber, GstDocumentType documentType,
                                LocalDate documentDate, UUID clientId, String clientName, String customerGstin,
                                String placeOfSupplyStateCode, GstTreatment treatment, GstSupplyCategory category,
                                String sacCode, BigDecimal gstRate, String currencyCode, BigDecimal taxableAmount,
                                BigDecimal cgstAmount, BigDecimal sgstAmount, BigDecimal igstAmount,
                                BigDecimal cessAmount, BigDecimal totalGst, BigDecimal grandTotal,
                                String lutReferenceNumber, UUID originalInvoiceId, BigDecimal exchangeRate,
                                BigDecimal taxableAmountInr, BigDecimal cgstAmountInr, BigDecimal sgstAmountInr,
                                BigDecimal igstAmountInr, BigDecimal cessAmountInr, BigDecimal totalGstInr,
                                BigDecimal grandTotalInr) {
        /* Amounts are in the document currency; the *Inr values (GST is reported in INR) feed every total. */
    }

    public record GstTotals(String key, String label, long documents, BigDecimal taxableAmount, BigDecimal cgstAmount,
                            BigDecimal sgstAmount, BigDecimal igstAmount, BigDecimal cessAmount,
                            BigDecimal totalGst) {
    }

    /** {@code totalsInr}: totals in INR (credit notes subtracted). */
    public record OutputGstRegister(LocalDate fromDate, LocalDate toDate, String supplierGstin,
                                    List<OutputGstLine> lines, List<GstTotals> totalsInr,
                                    List<String> warnings) {
    }

    public record GstReturnPeriodRequest(@NotNull UUID gstRegistrationId,
                                         @NotBlank @Size(min = 6, max = 6) String periodCode) {
    }

    public record GstReturnFilingRequest(@NotBlank @Size(max = 50) String arn, @NotNull LocalDate filedOn) {
    }

    /** GSTR-1 sections as prepared (B2B, SEZ, B2CL, B2CS, EXP, CDNR, CDNUR, NIL, HSN/SAC summary); amounts in INR. */
    public record Gstr1Data(String gstin, String periodCode, Map<String, List<OutputGstLine>> sections,
                            List<GstTotals> sectionTotals, List<GstTotals> sacSummary, List<String> warnings) {
    }

    public record GstReturnPeriodView(UUID gstReturnPeriodId, UUID gstRegistrationId, String gstin,
                                      String returnType, String periodCode, LocalDate periodStart,
                                      LocalDate periodEnd, LocalDate dueDate, GstReturnStatus status,
                                      Integer documentCount, BigDecimal taxableValue, BigDecimal totalTax,
                                      List<String> validationMessages, String preparedBy, LocalDateTime preparedAt,
                                      String validatedBy, LocalDateTime validatedAt, String arn, LocalDate filedOn,
                                      String filedBy, Gstr1Data data, List<AuditEventView> history) {
    }

    public record ExportInvoiceCheck(UUID invoiceId, String invoiceNumber, LocalDate documentDate,
                                     GstTreatment treatment, String lutReferenceNumber, boolean valid,
                                     List<String> problems) {
    }

    /** Settlement id list used when Finance links deductions to a certificate after creating it. */
    public record LinkDeductionsRequest(@NotEmpty List<UUID> tdsDeductionIds) {
    }
}
