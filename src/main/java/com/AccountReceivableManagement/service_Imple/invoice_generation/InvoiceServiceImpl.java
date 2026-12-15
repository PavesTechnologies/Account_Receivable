package com.AccountReceivableManagement.service_Imple.invoice_generation;

import com.AccountReceivableManagement.dto.company_profile.CompanyProfileResponseDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceApprovalHistoryResponseDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceApprovalSummaryResponseDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceApprovalWorkspaceResponseDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceItemResponseDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceNonFinancialCorrectionRequestDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceRejectionRequestDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceResponseDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceSummaryResponseDto;
import com.AccountReceivableManagement.dto.invoice_generation.InvoiceTaxComponentResponseDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationResponseDto;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshotItem;
import com.AccountReceivableManagement.entity.invoice_generation.Invoice;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceApprovalHistory;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceDocument;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceItem;
import com.AccountReceivableManagement.entity.invoice_generation.InvoiceTaxComponent;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingPaymentEntry;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingRecurringConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.projectbilling_config.PaymentTermsMaster;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculationComponent;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingItemType;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.common.LockResourceType;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceApprovalAction;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PaymentStructure;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxCalculationStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.entity_enums.automatic_billing.AutomaticBillingRunStatus;
import com.AccountReceivableManagement.repo.automatic_billing.AutomaticBillingRunRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceApprovalHistoryRepository;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceDocumentRepository;
import com.AccountReceivableManagement.service_interface.automatic_billing.AutomaticBillingRunService;
import com.AccountReceivableManagement.service_interface.invoice_generation.InvoiceDocumentService;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingMilestonePlanRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingPaymentEntryRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.PaymentTermsMasterRepository;
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import com.AccountReceivableManagement.service_interface.company_profile.CompanyProfileService;
import com.AccountReceivableManagement.service_interface.concurrency_approval.RecordActionLockService;
import com.AccountReceivableManagement.service_interface.invoice_generation.InvoiceService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingConfigurationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Generates the frozen, final Invoice for an already tax-completed
 * {@link BillingSnapshot}. Consumes the existing, persisted
 * {@link TaxCalculation} rather than recalculating it: {@code taxableAmount},
 * {@code totalTaxAmount} and {@code grandTotal} are copied as-is and are
 * never recomputed here. Invoice line items and tax components are likewise
 * copied verbatim from the snapshot's {@link BillingSnapshotItem}s and the
 * tax calculation's {@link TaxCalculationComponent}s - no TMS re-query, no
 * new {@link BillingSnapshot}, no call back into the tax engine.
 */
@Slf4j
@Service
@RequiredArgsConstructor(onConstructor_ = @Autowired)
@Transactional
public class InvoiceServiceImpl implements InvoiceService {

    private static final DateTimeFormatter INVOICE_NUMBER_FORMATTER =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private static final int INVOICE_NUMBER_SUFFIX_LENGTH = 6;

    /**
     * No authenticated-user context exists anywhere in this backend yet
     * (confirmed against the existing Billing Approval flow in
     * {@code BillingConfigurationServiceImpl}, which likewise records no
     * approver identity). This reuses the same literal convention already
     * used for {@code BillingSnapshot.createdBy}.
     */
    private static final String SYSTEM_ACTION_BY = "SYSTEM";

    /**
     * Recorded as the {@code SUBMITTED} history comment only when a
     * previously {@code REJECTED} invoice is resubmitted, so the audit
     * trail distinguishes a correction resubmission from the original
     * {@code GENERATED -> PENDING_APPROVAL} submission (which keeps its
     * existing {@code null} comment).
     */
    private static final String RESUBMISSION_COMMENT =
            "Invoice resubmitted for approval after correction.";

    /**
     * Recorded as the {@code CORRECTED} history comment by
     * {@link #correctNonFinancialFields(UUID, InvoiceNonFinancialCorrectionRequestDto)},
     * distinct from the fixed comment {@link #refreshAfterCorrection(UUID)}
     * records, so the audit trail can tell a non-financial correction apart
     * from a financial (billing/tax) refresh even though both share the same
     * {@code InvoiceApprovalAction.CORRECTED} action and satisfy the same
     * {@code correctionRequired} check.
     */
    private static final String NON_FINANCIAL_CORRECTION_COMMENT =
            "Non-financial invoice correction completed.";

    /**
     * Matches {@code Invoice.clientName}/{@code Invoice.projectName}'s
     * {@code length = 255} column definition - kept here as an explicit
     * service-layer guard since this project has no
     * {@code MethodArgumentNotValidException} handler wired to return 400
     * for a persistence-time value-too-long failure.
     */
    private static final int CLIENT_OR_PROJECT_NAME_MAX_LENGTH = 255;

    private final InvoiceRepository invoiceRepository;

    private final InvoiceApprovalHistoryRepository invoiceApprovalHistoryRepository;

    private final BillingSnapshotRepository billingSnapshotRepository;

    private final TaxCalculationRepository taxCalculationRepository;

    private final BillingConfigurationService billingConfigurationService;

    private final PaymentTermsMasterRepository paymentTermsMasterRepository;

        private final BillingScheduleRepository billingScheduleRepository;

        private final CompanyProfileService companyProfileService;

        private final RecordActionLockService recordActionLockService;

        /** Milestone Plan structure/remarks for occurrence-invoice line descriptions. */
        private final BillingMilestonePlanRepository billingMilestonePlanRepository;

        private final BillingPaymentEntryRepository billingPaymentEntryRepository;

        /** Existing PDF renderer - used to finalize an approved invoice's document. */
        private final InvoiceDocumentService invoiceDocumentService;

        private final InvoiceDocumentRepository invoiceDocumentRepository;

        /** Automatic billing runs that handed an invoice over for approval. */
        private final AutomaticBillingRunRepository automaticBillingRunRepository;

        private final AutomaticBillingRunService automaticBillingRunService;

        /** Who may approve; the acting user for audit (never a request value). */
        private final com.AccountReceivableManagement.security.FinancialActionAuthorizer financialActionAuthorizer;

        /** Financial checks shared with automatic billing (requireOccurrenceBillable). */
        private final com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl
                billingOccurrenceService;

        /**
         * Invoice Review step of GST / TDS compliance; setter-injected (optional) so the existing constructors are
         * unchanged. Absent, approval behaves exactly as before.
         */
        private com.AccountReceivableManagement.service_Imple.tax_compliance.InvoiceTaxReviewService invoiceTaxReviewService;

        @Autowired(required = false)
        public void setInvoiceTaxReviewService(
                        com.AccountReceivableManagement.service_Imple.tax_compliance.InvoiceTaxReviewService service) {
                this.invoiceTaxReviewService = service;
        }

        public InvoiceServiceImpl(
                        InvoiceRepository invoiceRepository,
                        InvoiceApprovalHistoryRepository invoiceApprovalHistoryRepository,
                        BillingSnapshotRepository billingSnapshotRepository,
                        TaxCalculationRepository taxCalculationRepository,
                        BillingConfigurationService billingConfigurationService,
                        PaymentTermsMasterRepository paymentTermsMasterRepository,
                        RecordActionLockService recordActionLockService
        ) {
                this.invoiceRepository = invoiceRepository;
                this.invoiceApprovalHistoryRepository = invoiceApprovalHistoryRepository;
                this.billingSnapshotRepository = billingSnapshotRepository;
                this.taxCalculationRepository = taxCalculationRepository;
                this.billingConfigurationService = billingConfigurationService;
                this.paymentTermsMasterRepository = paymentTermsMasterRepository;
                this.billingScheduleRepository = null;
                this.companyProfileService = null;
                this.recordActionLockService = recordActionLockService;
                this.billingMilestonePlanRepository = null;
                this.billingPaymentEntryRepository = null;
                this.invoiceDocumentService = null;
                this.invoiceDocumentRepository = null;
                this.automaticBillingRunRepository = null;
                this.automaticBillingRunService = null;
                this.financialActionAuthorizer = null;
                this.billingOccurrenceService = null;
        }

    @Override
    public InvoiceResponseDto generateInvoice(
            UUID billingSnapshotId
    ) {

        BillingSnapshot snapshot =
                billingSnapshotRepository.findById(
                                billingSnapshotId
                        )
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Billing snapshot could not be found."
                                )
                        );

        /*
         * Checked before the lifecycle state: once an invoice exists the
         * snapshot is INVOICED, so a repeated request (double-click, retry,
         * refresh) must be told an invoice already exists rather than that
         * tax calculation is incomplete.
         */
        if (invoiceRepository
                .existsByBillingSnapshotId(
                        billingSnapshotId
                )) {

            throw new GlobalExceptionHandler
                    .DuplicateResourceException(
                    "An invoice has already been generated for this billing snapshot."
            );
        }

        if (snapshot.getStatus()
                != BillingSnapshotStatus.TAX_COMPLETED) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Invoice cannot be generated because this billing snapshot has not completed tax calculation."
            );
        }

        TaxCalculation taxCalculation =
                taxCalculationRepository
                        .findByBillingSnapshotId(
                                billingSnapshotId
                        )
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "No tax calculation has been completed for this billing snapshot. Invoice cannot be generated."
                                )
                        );

        if (taxCalculation.getStatus()
                != TaxCalculationStatus.CALCULATED) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Invoice cannot be generated because the tax calculation has not completed successfully."
            );
        }

        /*
         * Authority hierarchy: the persisted TaxCalculation is the sole
         * source of the invoice's financial totals. Values are copied
         * as-is, never recomputed. The only check performed here is an
         * internal consistency guard - if the tax calculation's own totals
         * don't add up, invoice generation fails loudly instead of
         * silently "correcting" or recalculating anything.
         */
        validateTaxCalculationConsistency(
                taxCalculation,
                "Tax calculation totals are inconsistent for this billing snapshot. Invoice cannot be generated."
        );

        BillingConfigurationResponseDto configuration =
                billingConfigurationService
                        .getBillingConfiguration(
                                snapshot.getBillingConfigurationId()
                        );

        /*
         * Fails loudly (ResourceNotFoundException, via
         * CompanyProfileService.getActive()) rather than generating an
         * invoice with a fabricated or missing seller identity - the same
         * "never fabricate" convention already applied to every other
         * derived invoice field.
         */
        CompanyProfileResponseDto companyProfile =
                companyProfileService.getActive();

        LocalDate invoiceDate = LocalDate.now();

        Invoice invoice =
                Invoice.builder()
                        .invoiceNumber(generateInvoiceNumber())
                        .billingSnapshotId(snapshot.getId())
                        .billingSnapshotNumber(
                                snapshot.getSnapshotNumber()
                        )
                        .taxCalculationId(
                                taxCalculation.getTaxCalculationId()
                        )
                        .clientId(snapshot.getClientId())
                        .clientName(
                                configuration.getClientName()
                        )
                        .countryCode(configuration.getCountryCode())
                        .email(configuration.getEmail())
                        .phone(configuration.getPhone())
                        .projectId(snapshot.getProjectId())
                        .projectName(
                                configuration.getProjectName()
                        )
                        .projectStartDate(
                                configuration.getProjectStartDate()
                        )
                        .projectEndDate(
                                configuration.getProjectEndDate()
                        )
                        .billingPeriodStart(
                                snapshot.getBillingPeriodStart()
                        )
                        .billingPeriodEnd(
                                snapshot.getBillingPeriodEnd()
                        )
                        .currencyCode(snapshot.getCurrencyCode())
                        .paymentTermCode(
                                snapshot.getPaymentTermCode()
                        )
                        .paymentTermName(
                                snapshot.getPaymentTermName()
                        )
                        .sellerLegalName(companyProfile.getLegalName())
                        .sellerAddressLine1(companyProfile.getAddressLine1())
                        .sellerAddressLine2(companyProfile.getAddressLine2())
                        .sellerCity(companyProfile.getCity())
                        .sellerState(companyProfile.getState())
                        .sellerPostalCode(companyProfile.getPostalCode())
                        .sellerCountry(companyProfile.getCountry())
                        .sellerGstin(companyProfile.getGstin())
                        .sellerEmail(companyProfile.getEmail())
                        .sellerPhone(companyProfile.getPhone())
                        .sellerLogoReference(companyProfile.getLogoReference())
                        .sellerSignatureReference(companyProfile.getAuthorizedSignatureReference())
                        .invoiceNotes(companyProfile.getDefaultInvoiceNotes())
                        .termsAndConditions(companyProfile.getDefaultTermsAndConditions())
                        .paymentInstructions(companyProfile.getDefaultPaymentInstructions())
                        .taxRegionCode(snapshot.getTaxRegionCode())
                        .sourceTaxJurisdictionCode(
                                snapshot.getSourceTaxJurisdictionCode()
                        )
                        .destinationTaxJurisdictionCode(
                                snapshot.getDestinationTaxJurisdictionCode()
                        )
                        .subtotal(
                                taxCalculation.getTaxableAmount()
                        )
                        .totalTaxAmount(
                                taxCalculation.getTotalTaxAmount()
                        )
                        .grandTotal(
                                taxCalculation.getGrandTotal()
                        )
                        .invoiceDate(invoiceDate)
                        .dueDate(
                                resolveDueDate(
                                        snapshot,
                                        invoiceDate
                                )
                        )
                        .generatedAt(LocalDateTime.now())
                        .status(InvoiceStatus.GENERATED)
                        .build();

        for (
                BillingSnapshotItem snapshotItem
                : snapshot.getItems()
        ) {

            if (!com.AccountReceivableManagement.util.TmRateCalculator
                    .isIncluded(snapshotItem.getIncludeInInvoice())) {
                continue;
            }

            InvoiceItem invoiceItem =
                    InvoiceItem.builder()
                            .invoice(invoice)
                            .itemType(
                                    snapshotItem.getItemType()
                            )
                            .itemName(
                                    snapshotItem.getItemName()
                            )
                            .sourceReferenceId(
                                    snapshotItem
                                            .getSourceReferenceId()
                            )
                            .quantity(
                                    snapshotItem.getQuantity()
                            )
                            .rate(snapshotItem.getRate())
                            .amount(snapshotItem.getAmount())
                            .workDate(
                                    snapshotItem.getWorkDate()
                            )
                            .role(snapshotItem.getRole())
                            .resourceName(
                                    snapshotItem.getResourceName()
                            )
                            .baseRate(tmRateAudit(snapshotItem, snapshotItem.getBaseRate()))
                            .discountType(tmRateAudit(snapshotItem, snapshotItem.getDiscountType()))
                            .discountValue(tmRateAudit(snapshotItem, snapshotItem.getDiscountValue()))
                            .discountAmount(tmRateAudit(snapshotItem, snapshotItem.getDiscountAmount()))
                            .discountPeriodName(tmRateAudit(snapshotItem, snapshotItem.getDiscountPeriodName()))
                            .build();

            invoice.getItems().add(invoiceItem);
        }

        for (
                TaxCalculationComponent taxComponent
                : taxCalculation.getComponents()
        ) {

            InvoiceTaxComponent invoiceTaxComponent =
                    InvoiceTaxComponent.builder()
                            .invoice(invoice)
                            .taxTypeId(
                                    taxComponent.getTaxTypeId()
                            )
                            .taxTypeCode(
                                    taxComponent.getTaxTypeCode()
                            )
                            .taxTypeName(
                                    taxComponent.getTaxTypeName()
                            )
                            .appliedRate(
                                    taxComponent.getAppliedRate()
                            )
                            .taxAmount(
                                    taxComponent.getTaxAmount()
                            )
                            .applicabilityType(
                                    taxComponent
                                            .getApplicabilityType()
                            )
                            .build();

            invoice.getTaxComponents()
                    .add(invoiceTaxComponent);
        }

        Invoice saved;

        try {

            saved = invoiceRepository.save(invoice);

            // Flushed here so the unique constraint on billing_snapshot_id is
            // evaluated inside this try block. Without it the insert is deferred
            // to commit, where a concurrent duplicate surfaces as an untranslated
            // DataIntegrityViolationException (HTTP 500) instead of the
            // duplicate-invoice error below.
            invoiceRepository.flush();

        } catch (DataIntegrityViolationException ex) {

            throw new GlobalExceptionHandler
                    .DuplicateResourceException(
                    "An invoice has already been generated for this billing snapshot."
            );
        }

        snapshot.setStatus(
                BillingSnapshotStatus.INVOICED
        );

        billingSnapshotRepository.save(snapshot);

        return mapToResponse(saved);
    }

    /**
     * Idempotent form of {@link #generateInvoice(UUID)} for callers that may
     * repeat the request (retries after a timeout or restart): returns the
     * snapshot's existing invoice, whatever its approval status, instead of
     * failing; otherwise generates it through {@link #generateInvoice(UUID)}.
     * A concurrent generation that commits first still surfaces as
     * {@code DuplicateResourceException} - this transaction is then
     * rollback-only, so the caller re-invokes and receives the winner's invoice.
     */
    @Override
    public InvoiceResponseDto findOrGenerateInvoice(UUID billingSnapshotId) {
        Optional<Invoice> existing = invoiceRepository.findByBillingSnapshotId(billingSnapshotId);
        if (existing.isPresent()) {
            return mapToResponse(existing.get());
        }
        return generateInvoice(billingSnapshotId);
    }

    /**
     * Idempotent form of {@link #generateInvoiceForSchedule(UUID)} - see
     * {@link #findOrGenerateInvoice(UUID)}.
     */
    @Override
    public InvoiceResponseDto findOrGenerateInvoiceForSchedule(UUID billingScheduleId) {
        Optional<Invoice> existing = invoiceRepository.findByBillingScheduleId(billingScheduleId);
        if (existing.isPresent()) {
            return mapToResponse(existing.get());
        }
        return generateInvoiceForSchedule(billingScheduleId);
    }

    @Override
    public InvoiceResponseDto generateInvoiceForSchedule(UUID billingScheduleId) {

        BillingSchedule schedule =
                billingScheduleRepository.findByIdForUpdate(billingScheduleId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Billing occurrence could not be found."
                                ));

        if (!Boolean.TRUE.equals(schedule.getIsActive())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be generated because this billing occurrence is inactive."
            );
        }

        if (schedule.getPeriodStatus() != BillingPeriodStatus.TAX_CALCULATED
                || schedule.getTaxStatus() != BillingPeriodStatus.TAX_CALCULATED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be generated because this billing occurrence has not completed tax calculation."
            );
        }

        if (Boolean.TRUE.equals(schedule.getIsInvoiced())) {
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "An invoice has already been generated for this billing occurrence."
            );
        }

        TaxCalculation taxCalculation =
                taxCalculationRepository.findByBillingScheduleId(billingScheduleId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "No tax calculation has been completed for this billing occurrence. Invoice cannot be generated."
                                ));

        if (taxCalculation.getStatus() != TaxCalculationStatus.CALCULATED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be generated because the tax calculation has not completed successfully."
            );
        }

        if (invoiceRepository.existsByBillingScheduleId(billingScheduleId)) {
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "An invoice has already been generated for this billing occurrence."
            );
        }

        validateTaxCalculationConsistency(
                taxCalculation,
                "Tax calculation totals are inconsistent for this billing occurrence. Invoice cannot be generated."
        );

        // The same financial checks as tax calculation and automatic billing, so
        // a direct call cannot invoice an occurrence they would refuse.
        billingOccurrenceService.requireOccurrenceBillable(billingScheduleId);

        // The invoice is built from the tax calculation; the occurrence must still
        // carry the amount that was taxed.
        if (schedule.getBillingAmount() == null || taxCalculation.getTaxableAmount() == null
                || schedule.getBillingAmount().compareTo(taxCalculation.getTaxableAmount()) != 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be generated because the billing occurrence amount "
                            + schedule.getBillingAmount() + " no longer equals the taxable amount "
                            + taxCalculation.getTaxableAmount() + " of its tax calculation."
            );
        }

        BillingConfigurationResponseDto configuration =
                billingConfigurationService.getBillingConfiguration(
                        schedule.getBillingConfiguration().getBillingConfigurationId()
                );

        // G-12: the frozen amounts must not be paired with a tax region or
        // currency other than the ones they were calculated for.
        requireTaxContextUnchanged(taxCalculation, configuration);
        String invoiceCurrencyCode = taxCalculation.getCurrencyCode() != null
                ? taxCalculation.getCurrencyCode()
                : configuration.getCurrencyCode();

        // Determine billing type from BillingConfiguration
        String billingTypeName = configuration.getBillingTypeName();
        boolean isTimeMaterial = billingTypeName != null && 
                (billingTypeName.equalsIgnoreCase("Time & Material") || 
                 billingTypeName.equalsIgnoreCase("Time and Material") ||
                 billingTypeName.equalsIgnoreCase("TIME_MATERIAL"));

        // For Time & Material, fetch the Billing Snapshot
        UUID billingSnapshotId = null;
        String billingSnapshotNumber = null;
        
        if (isTimeMaterial) {
            // T&M requires a Billing Snapshot
            List<BillingSnapshot> periodSnapshots = billingSnapshotRepository
                    .findAllByBillingConfigurationIdAndBillingPeriodStartAndBillingPeriodEnd(
                            schedule.getBillingConfiguration().getBillingConfigurationId(),
                            schedule.getPeriodStartDate(),
                            schedule.getPeriodEndDate()
                    );
            if (periodSnapshots == null || periodSnapshots.isEmpty()) {
                throw new GlobalExceptionHandler.ResourceNotFoundException(
                        "Billing Snapshot not found for Time & Material billing occurrence. Invoice cannot be generated.");
            }
            if (periodSnapshots.size() > 1) {
                // Never guess which batch an occurrence bills: each batch is invoiced on its own.
                throw new GlobalExceptionHandler.ValidationException(
                        "This billing period was acquired in " + periodSnapshots.size() + " billing batches; "
                                + "generate each batch's invoice from its own Billing Snapshot.");
            }
            BillingSnapshot snapshot = periodSnapshots.get(0);
            
            if (snapshot.getStatus() != BillingSnapshotStatus.TAX_COMPLETED) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Invoice cannot be generated because the billing snapshot has not completed tax calculation."
                );
            }
            
            billingSnapshotId = snapshot.getId();
            billingSnapshotNumber = snapshot.getSnapshotNumber();
        }

        // Fails loudly rather than generating an invoice with a fabricated
        // or missing seller identity - see the equivalent comment in
        // generateInvoice(UUID).
        CompanyProfileResponseDto companyProfile =
                companyProfileService.getActive();

        LocalDate invoiceDate = LocalDate.now();
        BigDecimal billingAmount = schedule.getBillingAmount();

        Invoice.InvoiceBuilder invoiceBuilder = Invoice.builder()
                        .invoiceNumber(generateInvoiceNumber())
                        .billingScheduleId(schedule.getBillingScheduleId())
                        .billingSnapshotId(billingSnapshotId)
                        .billingSnapshotNumber(billingSnapshotNumber)
                        .taxCalculationId(taxCalculation.getTaxCalculationId())
                        .clientId(configuration.getClientId())
                        .clientName(configuration.getClientName())
                        .countryCode(configuration.getCountryCode())
                        .email(configuration.getEmail())
                        .phone(configuration.getPhone())
                        .projectId(configuration.getProjectId())
                        .projectName(configuration.getProjectName())
                        .projectStartDate(configuration.getProjectStartDate())
                        .projectEndDate(configuration.getProjectEndDate())
                        .billingPeriodStart(schedule.getPeriodStartDate())
                        .billingPeriodEnd(schedule.getPeriodEndDate())
                        .currencyCode(invoiceCurrencyCode)
                        .paymentTermCode(configuration.getPaymentTermCode())
                        .paymentTermName(configuration.getPaymentTermName())
                        .sellerLegalName(companyProfile.getLegalName())
                        .sellerAddressLine1(companyProfile.getAddressLine1())
                        .sellerAddressLine2(companyProfile.getAddressLine2())
                        .sellerCity(companyProfile.getCity())
                        .sellerState(companyProfile.getState())
                        .sellerPostalCode(companyProfile.getPostalCode())
                        .sellerCountry(companyProfile.getCountry())
                        .sellerGstin(companyProfile.getGstin())
                        .sellerEmail(companyProfile.getEmail())
                        .sellerPhone(companyProfile.getPhone())
                        .sellerLogoReference(companyProfile.getLogoReference())
                        .sellerSignatureReference(companyProfile.getAuthorizedSignatureReference())
                        .invoiceNotes(companyProfile.getDefaultInvoiceNotes())
                        .termsAndConditions(companyProfile.getDefaultTermsAndConditions())
                        .paymentInstructions(companyProfile.getDefaultPaymentInstructions())
                        // The schedule tax path does not persist the jurisdictions
                        // it compared, so only the Tax Region is frozen here - the
                        // one tax was calculated for (requireTaxContextUnchanged).
                        .taxRegionCode(configuration.getTaxRegionCode())
                        .subtotal(taxCalculation.getTaxableAmount())
                        .totalTaxAmount(taxCalculation.getTotalTaxAmount())
                        .grandTotal(taxCalculation.getGrandTotal())
                        .invoiceDate(invoiceDate)
                        .dueDate(resolveDueDate(configuration.getPaymentTermId(), invoiceDate))
                        .generatedAt(LocalDateTime.now())
                        .status(InvoiceStatus.GENERATED);

        Invoice invoice = invoiceBuilder.build();

        ScheduleInvoiceLine line = isTimeMaterial
                ? new ScheduleInvoiceLine(BillingItemType.TIME_MATERIAL,
                        "Time & Material - Period " + schedule.getPeriodNumber())
                : describeScheduleInvoiceLine(schedule, configuration);

        invoice.getItems().add(
                InvoiceItem.builder()
                        .invoice(invoice)
                        .itemType(line.itemType())
                        .itemName(line.itemName())
                        .sourceReferenceId(schedule.getBillingScheduleId().toString())
                        .quantity(BigDecimal.ONE)
                        .rate(billingAmount)
                        .amount(billingAmount)
                        .build()
        );

        for (TaxCalculationComponent taxComponent : taxCalculation.getComponents()) {
            invoice.getTaxComponents().add(
                    InvoiceTaxComponent.builder()
                            .invoice(invoice)
                            .taxTypeId(taxComponent.getTaxTypeId())
                            .taxTypeCode(taxComponent.getTaxTypeCode())
                            .taxTypeName(taxComponent.getTaxTypeName())
                            .appliedRate(taxComponent.getAppliedRate())
                            .taxAmount(taxComponent.getTaxAmount())
                            .applicabilityType(taxComponent.getApplicabilityType())
                            .build()
            );
        }

        Invoice saved;
        try {
            saved = invoiceRepository.save(invoice);

            // Flushed so uk_invoice_billing_schedule / uk_invoice_billing_snapshot
            // are evaluated here and reported as a duplicate, instead of failing
            // untranslated at commit - same as generateInvoice(UUID).
            invoiceRepository.flush();
        } catch (DataIntegrityViolationException ex) {
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "An invoice has already been generated for this billing occurrence."
            );
        }

        schedule.setIsInvoiced(true);
        schedule.setInvoiceDate(invoiceDate);
        schedule.setPeriodStatus(BillingPeriodStatus.INVOICED);
        billingScheduleRepository.save(schedule);

        return mapToResponse(saved);
    }

    private static final String LINE_SEPARATOR = " — ";

    private static final DateTimeFormatter LINE_MONTH_FORMATTER =
            DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    private static final DateTimeFormatter LINE_DATE_FORMATTER =
            DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

    /** Matches {@code InvoiceItem.itemName}'s {@code length = 255}. */
    private static final int LINE_ITEM_NAME_MAX_LENGTH = 255;

    private record ScheduleInvoiceLine(BillingItemType itemType, String itemName) {
    }

    /**
     * Item type and description of the single line an occurrence invoice
     * carries, from the billing type that produced the occurrence:
     * Fixed Price -> FIXED_PRICE, Milestone Plan -> MILESTONE, Recurring /
     * Subscription -> RETAINER. Any other type keeps the previous generic
     * FIXED_PRICE "{billing type} - Period n" line. Descriptive only - the
     * quantity, rate and amount are unchanged.
     */
    private ScheduleInvoiceLine describeScheduleInvoiceLine(
            BillingSchedule schedule,
            BillingConfigurationResponseDto configuration
    ) {
        String billingTypeName = configuration.getBillingTypeName() != null
                ? configuration.getBillingTypeName().trim()
                : "";

        if (schedule.getRecurringConfiguration() != null
                || billingTypeName.equalsIgnoreCase("Recurring")
                || billingTypeName.equalsIgnoreCase("Subscription")) {
            return new ScheduleInvoiceLine(BillingItemType.RETAINER,
                    describeRecurringLine(schedule, configuration));
        }

        if (billingTypeName.equalsIgnoreCase("Milestone Plan")) {
            return new ScheduleInvoiceLine(BillingItemType.MILESTONE,
                    describeMilestoneLine(schedule));
        }

        if (billingTypeName.equalsIgnoreCase("Fixed Price")) {
            return new ScheduleInvoiceLine(BillingItemType.FIXED_PRICE,
                    describeFixedPriceLine(schedule, configuration));
        }

        String typeLabel = billingTypeName.isEmpty() ? "Billing" : billingTypeName;
        return new ScheduleInvoiceLine(BillingItemType.FIXED_PRICE,
                truncateLineName(typeLabel + " - Period " + schedule.getPeriodNumber()));
    }

    /** "Fixed Price — Website Redesign", plus " — Period n" when billed over several periods. */
    private String describeFixedPriceLine(
            BillingSchedule schedule,
            BillingConfigurationResponseDto configuration
    ) {
        String subject = firstNonBlank(configuration.getProjectName(), configuration.getProductName());

        StringBuilder name = new StringBuilder("Fixed Price");
        if (subject != null) {
            name.append(LINE_SEPARATOR).append(subject);
        }
        if (!isOneTimeFrequency(configuration.getBillingFrequencyName())) {
            name.append(LINE_SEPARATOR).append("Period ").append(schedule.getPeriodNumber());
        }
        return truncateLineName(name.toString());
    }

    /**
     * INSTALLMENTS: "Installment 2 of 4"; FULL_PAYMENT: "Milestone 1 — Payment".
     * Either uses the payment entry's remarks when present. Occurrences map
     * to their payment entry by sequence (= period number), which is how
     * BillingOccurrenceServiceImpl.generateOccurrencesForMilestonePlan
     * numbers them.
     */
    private String describeMilestoneLine(BillingSchedule schedule) {
        Integer sequence = schedule.getPeriodNumber();

        BillingMilestonePlan plan = billingMilestonePlanRepository
                .findByBillingConfigurationAndIsActiveTrue(schedule.getBillingConfiguration())
                .orElse(null);

        List<BillingPaymentEntry> entries = plan != null
                ? billingPaymentEntryRepository.findByMilestonePlanAndIsActiveTrueOrderBySequenceAsc(plan)
                : List.of();

        BillingPaymentEntry entry = entries.stream()
                .filter(candidate -> sequence != null && sequence.equals(candidate.getSequence()))
                .findFirst()
                .orElse(null);

        String remarks = entry != null ? firstNonBlank(entry.getRemarks()) : null;

        String name;
        if (plan != null && plan.getPaymentStructure() == PaymentStructure.INSTALLMENTS) {
            name = "Installment " + sequence + " of " + entries.size();
            if (remarks != null) {
                name += LINE_SEPARATOR + remarks;
            }
        } else {
            name = "Milestone " + sequence + LINE_SEPARATOR
                    + (remarks != null
                            ? remarks
                            : firstNonBlank(plan != null ? plan.getRemarks() : null, "Payment"));
        }
        return truncateLineName(name);
    }

    /** "Monthly Retainer — October 2026" for a calendar-month period, otherwise the period's dates. */
    private String describeRecurringLine(
            BillingSchedule schedule,
            BillingConfigurationResponseDto configuration
    ) {
        BillingRecurringConfiguration recurring = schedule.getRecurringConfiguration();

        String serviceName = firstNonBlank(
                recurring != null ? recurring.getRecurringName() : null,
                configuration.getProductName(),
                "Recurring Service");

        return truncateLineName(serviceName + LINE_SEPARATOR
                + describePeriod(schedule.getPeriodStartDate(), schedule.getPeriodEndDate()));
    }

    /**
     * Labels the occurrence's own period - it never decides one. A period
     * that is exactly one calendar month reads "October 2026"; any other
     * (weekly, mid-month, quarterly, partial) reads "15 Oct 2026 – 14 Nov 2026".
     */
    private String describePeriod(LocalDate start, LocalDate end) {
        if (start == null || end == null) {
            return "Period";
        }
        boolean wholeCalendarMonth = start.getDayOfMonth() == 1
                && end.equals(start.withDayOfMonth(start.lengthOfMonth()));
        if (wholeCalendarMonth) {
            return start.format(LINE_MONTH_FORMATTER);
        }
        return start.format(LINE_DATE_FORMATTER) + " – " + end.format(LINE_DATE_FORMATTER);
    }

    private boolean isOneTimeFrequency(String billingFrequencyName) {
        return billingFrequencyName != null
                && billingFrequencyName.trim().equalsIgnoreCase("One-Time");
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static String truncateLineName(String name) {
        return name.length() <= LINE_ITEM_NAME_MAX_LENGTH
                ? name
                : name.substring(0, LINE_ITEM_NAME_MAX_LENGTH);
    }

    @Override
    @Transactional(readOnly = true)
    public InvoiceResponseDto previewInvoice(UUID billingSnapshotId) {

        BillingSnapshot snapshot =
                billingSnapshotRepository.findById(billingSnapshotId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Billing snapshot could not be found."
                                )
                        );

        java.util.Optional<Invoice> existing =
                invoiceRepository.findByBillingSnapshotId(billingSnapshotId);

        if (existing.isPresent()) {
            InvoiceResponseDto response = mapToResponse(existing.get());
            // The invoice was found by this snapshot, so it shares its configuration.
            response.setBillingConfigurationId(snapshot.getBillingConfigurationId());
            return response;
        }

        if (snapshot.getStatus() != BillingSnapshotStatus.TAX_COMPLETED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice preview is available only for a billing snapshot that has completed tax calculation."
            );
        }

        TaxCalculation taxCalculation =
                taxCalculationRepository
                        .findByBillingSnapshotId(billingSnapshotId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "No tax calculation has been completed for this billing snapshot."
                                )
                        );

        if (taxCalculation.getStatus() != TaxCalculationStatus.CALCULATED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The tax calculation for this billing snapshot has not completed successfully."
            );
        }

        validateTaxCalculationConsistency(
                taxCalculation,
                "Tax calculation totals are inconsistent for this billing snapshot."
        );

        BillingConfigurationResponseDto configuration =
                billingConfigurationService.getBillingConfiguration(
                        snapshot.getBillingConfigurationId());

        // Seller identity as generation would snapshot it. Unlike generation
        // this never fails the preview: seller fields stay null when no
        // active profile exists.
        CompanyProfileResponseDto companyProfile = null;
        try {
            if (companyProfileService != null) {
                companyProfile = companyProfileService.getActive();
            }
        } catch (GlobalExceptionHandler.ResourceNotFoundException ex) {
            // Seller fields stay null.
        }

        // One line per snapshot item, amounts copied as-is (never
        // recomputed or aggregated); ordered by work date, then resource.
        List<BillingSnapshotItem> snapshotItems =
                snapshot.getItems().stream()
                        .filter(item -> com.AccountReceivableManagement.util.TmRateCalculator
                                .isIncluded(item.getIncludeInInvoice()))
                        .sorted(java.util.Comparator
                                .comparing(
                                        BillingSnapshotItem::getWorkDate,
                                        java.util.Comparator.nullsLast(
                                                java.util.Comparator.<LocalDate>naturalOrder()))
                                .thenComparing(
                                        BillingSnapshotItem::getResourceName,
                                        java.util.Comparator.nullsLast(
                                                java.util.Comparator.<String>naturalOrder())))
                        .toList();

        List<InvoiceItemResponseDto> items =
                java.util.stream.IntStream
                        .range(0, snapshotItems.size())
                        .mapToObj(index -> {
                                BillingSnapshotItem item = snapshotItems.get(index);
                                return InvoiceItemResponseDto.builder()
                                        .lineNumber(index + 1)
                                        .itemType(item.getItemType())
                                        .itemName(item.getItemName())
                                        .sourceReferenceId(item.getSourceReferenceId())
                                        .resourceName(item.getResourceName())
                                        .quantity(item.getQuantity())
                                        .rate(item.getRate())
                                        .amount(item.getAmount())
                                        .workDate(item.getWorkDate())
                                        .role(item.getRole())
                                        .baseRate(tmRateAudit(item, item.getBaseRate()))
                                        .discountType(tmRateAudit(item, item.getDiscountType()))
                                        .discountValue(tmRateAudit(item, item.getDiscountValue()))
                                        .discountAmount(tmRateAudit(item, item.getDiscountAmount()))
                                        .discountPeriodName(tmRateAudit(item, item.getDiscountPeriodName()))
                                        .build();
                        })
                        .toList();

        List<InvoiceTaxComponentResponseDto> taxComponents =
                taxCalculation.getComponents().stream()
                        .map(component ->
                                InvoiceTaxComponentResponseDto.builder()
                                        .taxTypeId(component.getTaxTypeId())
                                        .taxTypeCode(component.getTaxTypeCode())
                                        .taxTypeName(component.getTaxTypeName())
                                        .appliedRate(component.getAppliedRate())
                                        .taxAmount(component.getTaxAmount())
                                        .applicabilityType(component.getApplicabilityType())
                                        .build())
                        .toList();

        return InvoiceResponseDto.builder()
                .generated(false)
                .billingSnapshotId(snapshot.getId())
                .billingConfigurationId(snapshot.getBillingConfigurationId())
                .billingSnapshotNumber(snapshot.getSnapshotNumber())
                .taxCalculationId(taxCalculation.getTaxCalculationId())
                .clientId(snapshot.getClientId())
                .clientName(configuration.getClientName())
                .countryCode(configuration.getCountryCode())
                .clientCountryName(configuration.getCountryName())
                .clientCountryCode(configuration.getCountryCode())
                .email(configuration.getEmail())
                .phone(configuration.getPhone())
                .projectId(snapshot.getProjectId())
                .projectName(configuration.getProjectName())
                .projectCode(configuration.getProjectCode())
                .billingPeriodStart(snapshot.getBillingPeriodStart())
                .billingPeriodEnd(snapshot.getBillingPeriodEnd())
                .currencyCode(snapshot.getCurrencyCode())
                .paymentTermCode(snapshot.getPaymentTermCode())
                .paymentTermName(snapshot.getPaymentTermName())
                .sellerLegalName(companyProfile != null ? companyProfile.getLegalName() : null)
                .sellerAddressLine1(companyProfile != null ? companyProfile.getAddressLine1() : null)
                .sellerAddressLine2(companyProfile != null ? companyProfile.getAddressLine2() : null)
                .sellerCity(companyProfile != null ? companyProfile.getCity() : null)
                .sellerState(companyProfile != null ? companyProfile.getState() : null)
                .sellerPostalCode(companyProfile != null ? companyProfile.getPostalCode() : null)
                .sellerCountry(companyProfile != null ? companyProfile.getCountry() : null)
                .sellerGstin(companyProfile != null ? companyProfile.getGstin() : null)
                .sellerEmail(companyProfile != null ? companyProfile.getEmail() : null)
                .sellerPhone(companyProfile != null ? companyProfile.getPhone() : null)
                .sellerLogoReference(companyProfile != null ? companyProfile.getLogoReference() : null)
                .sellerSignatureReference(companyProfile != null ? companyProfile.getAuthorizedSignatureReference() : null)
                .invoiceNotes(companyProfile != null ? companyProfile.getDefaultInvoiceNotes() : null)
                .termsAndConditions(companyProfile != null ? companyProfile.getDefaultTermsAndConditions() : null)
                .paymentInstructions(companyProfile != null ? companyProfile.getDefaultPaymentInstructions() : null)
                .taxRegionCode(snapshot.getTaxRegionCode())
                .sourceTaxJurisdictionCode(snapshot.getSourceTaxJurisdictionCode())
                .destinationTaxJurisdictionCode(snapshot.getDestinationTaxJurisdictionCode())
                .items(items)
                .timeMaterialSubtotal(sumLinesOfType(items, BillingItemType.TIME_ENTRY))
                .expenseSubtotal(sumLinesOfType(items, BillingItemType.EXPENSE))
                .taxComponents(taxComponents)
                .subtotal(taxCalculation.getTaxableAmount())
                .totalTaxAmount(taxCalculation.getTotalTaxAmount())
                .grandTotal(taxCalculation.getGrandTotal())
                .correctionRequired(false)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public InvoiceResponseDto getInvoiceByBillingSnapshotId(
            UUID billingSnapshotId
    ) {

        if (!billingSnapshotRepository.existsById(
                billingSnapshotId
        )) {

            throw new GlobalExceptionHandler
                    .ResourceNotFoundException(
                    "Billing snapshot could not be found."
            );
        }

        Invoice invoice =
                invoiceRepository
                        .findByBillingSnapshotId(
                                billingSnapshotId
                        )
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "No invoice has been generated for this billing snapshot."
                                )
                        );

        return mapToResponse(invoice);
    }

    @Override
    @Transactional(readOnly = true)
    public InvoiceResponseDto getInvoiceById(UUID invoiceId) {

        Invoice invoice =
                invoiceRepository.findById(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Invoice could not be found."
                                )
                        );

        // Detail only: the owning configuration is looked up from the source,
        // which the other invoice operations do not need to read.
        InvoiceResponseDto response = mapToResponse(invoice);
        response.setBillingConfigurationId(billingConfigurationIdOf(invoice));
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public List<InvoiceSummaryResponseDto> getAllInvoices() {

        return invoiceRepository
                .findAllByOrderByGeneratedAtDesc()
                .stream()
                .map(this::mapToSummary)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceResponseDto
    getInvoiceGenerationWorkspace() {

        List<Invoice> invoices =
                invoiceRepository.findAllByOrderByGeneratedAtDesc();

        java.util.Set<UUID> invoicedSnapshotIds =
                invoices.stream()
                        .map(Invoice::getBillingSnapshotId)
                        .filter(java.util.Objects::nonNull)
                        .collect(Collectors.toSet());

        Map<UUID, BillingSnapshot> snapshotsById =
                billingSnapshotRepository
                        .findAllById(invoicedSnapshotIds)
                        .stream()
                        .collect(Collectors.toMap(
                                BillingSnapshot::getId, s -> s));

        List<com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceRowDto> rows =
                new java.util.ArrayList<>();

        BigDecimal readyAmount = BigDecimal.ZERO;

        // Candidates: TAX_COMPLETED and no invoice. The invoice check keeps a
        // snapshot with an existing invoice from being shown as a candidate.
        for (BillingSnapshot snapshot
                : billingSnapshotRepository
                .findAllByStatusOrderByCreatedDateDesc(
                        BillingSnapshotStatus.TAX_COMPLETED)) {

            if (invoicedSnapshotIds.contains(snapshot.getId())) {
                continue;
            }

            var row = mapCandidateToWorkspaceRow(snapshot);
            rows.add(row);

            if (row.getGrandTotal() != null) {
                readyAmount = readyAmount.add(row.getGrandTotal());
            }
        }

        // Candidates without a snapshot: schedules whose tax calculation is
        // complete (the schedule-based flow never creates a BillingSnapshot).
        // Eligibility is the lifecycle stage only - not the billing type.
        java.util.Set<UUID> invoicedScheduleIds =
                invoices.stream()
                        .map(Invoice::getBillingScheduleId)
                        .filter(java.util.Objects::nonNull)
                        .collect(Collectors.toSet());

        for (BillingSchedule schedule
                : billingScheduleRepository
                .findByPeriodStatusAndTaxStatusAndIsActiveTrue(
                        BillingPeriodStatus.TAX_CALCULATED,
                        BillingPeriodStatus.TAX_CALCULATED)) {

            if (Boolean.TRUE.equals(schedule.getIsInvoiced())
                    || invoicedScheduleIds.contains(schedule.getBillingScheduleId())
                    || schedule.getBillingConfiguration() == null) {
                continue;
            }

            // A schedule that has a snapshot is represented by that snapshot.
            List<BillingSnapshot> scheduleSnapshots = billingSnapshotRepository
                    .findAllByBillingConfigurationIdAndBillingPeriodStartAndBillingPeriodEnd(
                            schedule.getBillingConfiguration().getBillingConfigurationId(),
                            schedule.getPeriodStartDate(),
                            schedule.getPeriodEndDate());
            if (scheduleSnapshots != null && !scheduleSnapshots.isEmpty()) {
                continue;
            }

            var row = mapScheduleCandidateToWorkspaceRow(schedule);
            rows.add(row);

            if (row.getGrandTotal() != null) {
                readyAmount = readyAmount.add(row.getGrandTotal());
            }
        }

        long readyCount = rows.size();
        long generated = 0, pending = 0, approved = 0, rejected = 0, readyToSend = 0, sent = 0;
        BigDecimal invoicedAmount = BigDecimal.ZERO;

        for (Invoice invoice : invoices) {

            rows.add(mapInvoiceToWorkspaceRow(
                    invoice,
                    snapshotsById.get(invoice.getBillingSnapshotId())));

            switch (invoice.getStatus()) {
                case GENERATED -> generated++;
                case PENDING_APPROVAL -> pending++;
                case APPROVED -> approved++;
                case REJECTED -> rejected++;
                case READY_TO_SEND -> readyToSend++;
                case SENT -> sent++;
            }

            if (invoice.getStatus() != InvoiceStatus.REJECTED
                    && invoice.getGrandTotal() != null) {
                invoicedAmount = invoicedAmount.add(invoice.getGrandTotal());
            }
        }

        return com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceResponseDto.builder()
                .summary(
                        com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceSummaryDto.builder()
                                .readyForInvoiceCount(readyCount)
                                .readyForInvoiceAmount(readyAmount)
                                .generatedCount(generated)
                                .pendingApprovalCount(pending)
                                .approvedCount(approved)
                                .rejectedCount(rejected)
                                .readyToSendCount(readyToSend)
                                .sentCount(sent)
                                .invoicedCount(invoices.size())
                                .totalInvoicedAmount(invoicedAmount)
                                .build())
                .rows(rows)
                .build();
    }

    private com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceRowDto
    mapCandidateToWorkspaceRow(BillingSnapshot snapshot) {

        TaxCalculation tax =
                taxCalculationRepository
                        .findByBillingSnapshotId(snapshot.getId())
                        .orElse(null);

        // Client/project names live on the billing configuration, exactly as
        // generateInvoice() resolves them. Left null if it cannot be loaded.
        BillingConfigurationResponseDto configuration = null;
        try {
            configuration =
                    billingConfigurationService.getBillingConfiguration(
                            snapshot.getBillingConfigurationId());
        } catch (RuntimeException ex) {
            // Row is still returned; names are simply unavailable.
        }

        return com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceRowDto.builder()
                .workspaceStatus(
                        com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceWorkspaceStatus.READY_FOR_INVOICE)
                .snapshotId(snapshot.getId())
                .snapshotNumber(snapshot.getSnapshotNumber())
                .snapshotStatus(snapshot.getStatus())
                .clientName(configuration != null ? configuration.getClientName() : null)
                .projectName(configuration != null ? configuration.getProjectName() : null)
                .projectCode(configuration != null ? configuration.getProjectCode() : null)
                .billingType(snapshot.getBillingType())
                .billingPeriodStart(snapshot.getBillingPeriodStart())
                .billingPeriodEnd(snapshot.getBillingPeriodEnd())
                .currencyCode(snapshot.getCurrencyCode())
                .amount(tax != null ? tax.getTaxableAmount() : snapshot.getTotalAmount())
                .totalTaxAmount(tax != null ? tax.getTotalTaxAmount() : null)
                .grandTotal(tax != null ? tax.getGrandTotal() : null)
                .build();
    }

    private com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceRowDto
    mapScheduleCandidateToWorkspaceRow(BillingSchedule schedule) {

        TaxCalculation tax =
                taxCalculationRepository
                        .findByBillingScheduleId(schedule.getBillingScheduleId())
                        .orElse(null);

        BillingConfigurationResponseDto configuration = null;
        try {
            configuration =
                    billingConfigurationService.getBillingConfiguration(
                            schedule.getBillingConfiguration().getBillingConfigurationId());
        } catch (RuntimeException ex) {
            // Row is still returned; names are simply unavailable.
        }

        return com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceRowDto.builder()
                .workspaceStatus(
                        com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceWorkspaceStatus.READY_FOR_INVOICE)
                .billingScheduleId(schedule.getBillingScheduleId())
                .clientName(configuration != null ? configuration.getClientName() : null)
                .projectName(configuration != null ? configuration.getProjectName() : null)
                .projectCode(configuration != null ? configuration.getProjectCode() : null)
                .billingType(configuration != null ? configuration.getBillingTypeName() : null)
                .billingPeriodStart(schedule.getPeriodStartDate())
                .billingPeriodEnd(schedule.getPeriodEndDate())
                .currencyCode(configuration != null ? configuration.getCurrencyCode() : null)
                .amount(tax != null ? tax.getTaxableAmount() : schedule.getBillingAmount())
                .totalTaxAmount(tax != null ? tax.getTotalTaxAmount() : null)
                .grandTotal(tax != null ? tax.getGrandTotal() : null)
                .build();
    }

    private com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceRowDto
    mapInvoiceToWorkspaceRow(Invoice invoice, BillingSnapshot snapshot) {

        return com.AccountReceivableManagement.dto.invoice_generation.InvoiceGenerationWorkspaceRowDto.builder()
                .workspaceStatus(
                        com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceWorkspaceStatus
                                .of(invoice.getStatus()))
                .snapshotId(invoice.getBillingSnapshotId())
                .snapshotNumber(invoice.getBillingSnapshotNumber())
                .snapshotStatus(snapshot != null ? snapshot.getStatus() : null)
                .clientName(invoice.getClientName())
                .projectName(invoice.getProjectName())
                .billingType(snapshot != null ? snapshot.getBillingType() : null)
                .billingPeriodStart(invoice.getBillingPeriodStart())
                .billingPeriodEnd(invoice.getBillingPeriodEnd())
                .currencyCode(invoice.getCurrencyCode())
                .amount(invoice.getSubtotal())
                .totalTaxAmount(invoice.getTotalTaxAmount())
                .grandTotal(invoice.getGrandTotal())
                .invoiceId(invoice.getInvoiceId())
                .invoiceNumber(invoice.getInvoiceNumber())
                .invoiceStatus(invoice.getStatus())
                .invoiceDate(invoice.getInvoiceDate())
                .dueDate(invoice.getDueDate())
                .build();
    }

    @Override
    public InvoiceResponseDto submitForApproval(
            UUID invoiceId
    ) {

        Invoice invoice =
                invoiceRepository.findById(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Invoice could not be found."
                                )
                        );

        InvoiceStatus previousStatus = invoice.getStatus();

        if (previousStatus != InvoiceStatus.GENERATED
                && previousStatus != InvoiceStatus.REJECTED) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Only invoices with status GENERATED or REJECTED can be submitted for approval."
            );
        }

        if (previousStatus == InvoiceStatus.REJECTED
                && resolveCorrectionState(
                        invoiceId,
                        InvoiceStatus.REJECTED
                ).correctionRequired()) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Invoice must be refreshed after correction before resubmission."
            );
        }

        invoice.setStatus(InvoiceStatus.PENDING_APPROVAL);

        Invoice saved = invoiceRepository.save(invoice);

        recordHistory(
                saved.getInvoiceId(),
                previousStatus,
                InvoiceStatus.PENDING_APPROVAL,
                InvoiceApprovalAction.SUBMITTED,
                previousStatus == InvoiceStatus.REJECTED
                        ? RESUBMISSION_COMMENT
                        : null
        );

        return mapToResponse(saved);
    }

    @Override
    public InvoiceResponseDto rejectInvoice(
            UUID invoiceId,
            InvoiceRejectionRequestDto request
    ) {

        com.AccountReceivableManagement.security.Actor approver = financialActionAuthorizer.requirePermission(
                com.AccountReceivableManagement.security.FinancialAction.INVOICE_APPROVAL);

        if (request.getReason() == null
                || request.getReason().isBlank()) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Rejection reason is required."
            );
        }

        Invoice invoice =
                invoiceRepository.findById(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Invoice could not be found."
                                )
                        );

        // =========================================================
        // VALIDATE APPROVAL LOCK
        // =========================================================

        recordActionLockService.validateLockOwner(LockResourceType.INVOICE, invoiceId,
                com.AccountReceivableManagement.entity_enums.common.LockActionType.APPROVAL);

        if (invoice.getStatus()
                != InvoiceStatus.PENDING_APPROVAL) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Only invoices pending approval can be rejected."
            );
        }

        InvoiceStatus previousStatus = invoice.getStatus();

        invoice.setStatus(InvoiceStatus.REJECTED);

        Invoice saved = invoiceRepository.save(invoice);

        recordHistory(
                saved.getInvoiceId(),
                previousStatus,
                InvoiceStatus.REJECTED,
                InvoiceApprovalAction.REJECTED,
                request.getReason()
        );

        return mapToResponse(saved);
    }

    @Override
    public InvoiceResponseDto refreshAfterCorrection(
            UUID invoiceId
    ) {
        return refreshAfterCorrection(invoiceId, null);
    }

    /** Column limit of {@code InvoiceApprovalHistory.comment}. */
    private static final int HISTORY_COMMENT_MAX_LENGTH = 500;

    private static final String REFRESH_COMMENT = "Invoice refreshed from corrected billing/tax data.";

    /**
     * Standard refresh comment plus the repricing summary when one is supplied. The summary is appended whole or
     * not at all (never cut); if it cannot fit, the standard comment says so.
     */
    static String refreshComment(String repricingSummary) {
        if (repricingSummary == null || repricingSummary.isBlank()) {
            return REFRESH_COMMENT;
        }
        String combined = REFRESH_COMMENT + " " + repricingSummary.trim();
        return combined.length() <= HISTORY_COMMENT_MAX_LENGTH
                ? combined
                : REFRESH_COMMENT + " Repricing summary omitted (too long); see the [SnapshotRebuildRepriced] log.";
    }

    @Override
    public InvoiceResponseDto refreshAfterCorrection(
            UUID invoiceId,
            String repricingSummary
    ) {

        Invoice invoice =
                invoiceRepository.findById(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Invoice could not be found."
                                )
                        );

        if (invoice.getStatus()
                != InvoiceStatus.REJECTED) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Only rejected invoices can be refreshed after correction."
            );
        }

        // Fixed Price, Milestone Plan and Recurring invoices are built from a billing occurrence, not from a
        // Time & Material billing snapshot - their billingSnapshotId is null.
        if (invoice.getBillingSnapshotId() == null) {
            if (invoice.getBillingScheduleId() == null) {
                throw new GlobalExceptionHandler.ValidationException(
                        "Invoice cannot be refreshed because it is linked to neither a billing snapshot nor a "
                                + "billing occurrence.");
            }
            return refreshScheduleInvoiceAfterCorrection(invoice, repricingSummary);
        }

        BillingSnapshot snapshot =
                billingSnapshotRepository
                        .findById(invoice.getBillingSnapshotId())
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Billing snapshot could not be found."
                                )
                        );

        if (snapshot.getStatus() != BillingSnapshotStatus.TAX_COMPLETED
                && snapshot.getStatus() != BillingSnapshotStatus.INVOICED) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Invoice cannot be refreshed because this billing snapshot has not completed tax calculation."
            );
        }

        TaxCalculation taxCalculation =
                taxCalculationRepository
                        .findByBillingSnapshotId(
                                invoice.getBillingSnapshotId()
                        )
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "No tax calculation has been completed for this billing snapshot. Invoice cannot be refreshed."
                                )
                        );

        if (taxCalculation.getStatus()
                != TaxCalculationStatus.CALCULATED) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Invoice cannot be refreshed because tax calculation has not completed successfully."
            );
        }

        validateTaxCalculationConsistency(
                taxCalculation,
                "Tax calculation totals are inconsistent for this billing snapshot. Invoice cannot be refreshed."
        );

        BillingConfigurationResponseDto configuration =
                billingConfigurationService.getBillingConfiguration(
                        snapshot.getBillingConfigurationId()
                );

        refreshInvoiceFromAuthoritativeData(invoice, snapshot, taxCalculation, configuration);

        snapshot.setStatus(BillingSnapshotStatus.INVOICED);

        billingSnapshotRepository.save(snapshot);

        Invoice saved = invoiceRepository.save(invoice);

        recordHistory(
                saved.getInvoiceId(),
                InvoiceStatus.REJECTED,
                InvoiceStatus.REJECTED,
                InvoiceApprovalAction.CORRECTED,
                refreshComment(repricingSummary)
        );

        return mapToResponse(saved);
    }

    /**
     * Refresh of a rejected occurrence-based (Fixed Price / Milestone Plan / Recurring) invoice: re-reads its
     * billing occurrence, the occurrence's tax calculation and the billing configuration, with the same financial
     * checks {@link #generateInvoiceForSchedule(UUID)} applies, and re-copies amounts, the occurrence line, tax
     * components, payment term and due date onto the existing invoice. Invoice id, number, date and status are
     * kept; the occurrence stays invoiced (to this invoice). Records the CORRECTED history entry that allows
     * resubmission.
     */
    private InvoiceResponseDto refreshScheduleInvoiceAfterCorrection(Invoice invoice, String repricingSummary) {

        BillingSchedule schedule =
                billingScheduleRepository.findByIdForUpdate(invoice.getBillingScheduleId())
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Billing occurrence of this invoice could not be found."
                                ));

        if (!Boolean.TRUE.equals(schedule.getIsActive())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be refreshed because its billing occurrence is inactive."
            );
        }

        TaxCalculation taxCalculation =
                taxCalculationRepository.findByBillingScheduleId(schedule.getBillingScheduleId())
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "No tax calculation exists for this billing occurrence. Invoice cannot be refreshed."
                                ));

        if (taxCalculation.getStatus() != TaxCalculationStatus.CALCULATED) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be refreshed because the tax calculation has not completed successfully."
            );
        }

        validateTaxCalculationConsistency(
                taxCalculation,
                "Tax calculation totals are inconsistent for this billing occurrence. Invoice cannot be refreshed."
        );

        if (schedule.getBillingAmount() == null || taxCalculation.getTaxableAmount() == null
                || schedule.getBillingAmount().compareTo(taxCalculation.getTaxableAmount()) != 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be refreshed because the billing occurrence amount "
                            + schedule.getBillingAmount() + " no longer equals the taxable amount "
                            + taxCalculation.getTaxableAmount() + " of its tax calculation. Recalculate tax first."
            );
        }

        BillingConfigurationResponseDto configuration =
                billingConfigurationService.getBillingConfiguration(
                        schedule.getBillingConfiguration().getBillingConfigurationId()
                );
        requireTaxContextUnchanged(taxCalculation, configuration);

        invoice.setTaxCalculationId(taxCalculation.getTaxCalculationId());
        invoice.setProjectStartDate(configuration.getProjectStartDate());
        invoice.setProjectEndDate(configuration.getProjectEndDate());
        invoice.setBillingPeriodStart(schedule.getPeriodStartDate());
        invoice.setBillingPeriodEnd(schedule.getPeriodEndDate());
        invoice.setCurrencyCode(taxCalculation.getCurrencyCode() != null
                ? taxCalculation.getCurrencyCode() : configuration.getCurrencyCode());
        invoice.setTaxRegionCode(configuration.getTaxRegionCode());
        invoice.setPaymentTermCode(configuration.getPaymentTermCode());
        invoice.setPaymentTermName(configuration.getPaymentTermName());
        invoice.setSubtotal(taxCalculation.getTaxableAmount());
        invoice.setTotalTaxAmount(taxCalculation.getTotalTaxAmount());
        invoice.setGrandTotal(taxCalculation.getGrandTotal());
        invoice.setDueDate(resolveDueDate(configuration.getPaymentTermId(), invoice.getInvoiceDate()));

        ScheduleInvoiceLine line = describeScheduleInvoiceLine(schedule, configuration);
        invoice.getItems().clear();
        invoice.getItems().add(
                InvoiceItem.builder()
                        .invoice(invoice)
                        .itemType(line.itemType())
                        .itemName(line.itemName())
                        .sourceReferenceId(schedule.getBillingScheduleId().toString())
                        .quantity(BigDecimal.ONE)
                        .rate(schedule.getBillingAmount())
                        .amount(schedule.getBillingAmount())
                        .build()
        );

        invoice.getTaxComponents().clear();
        for (TaxCalculationComponent taxComponent : taxCalculation.getComponents()) {
            invoice.getTaxComponents().add(
                    InvoiceTaxComponent.builder()
                            .invoice(invoice)
                            .taxTypeId(taxComponent.getTaxTypeId())
                            .taxTypeCode(taxComponent.getTaxTypeCode())
                            .taxTypeName(taxComponent.getTaxTypeName())
                            .appliedRate(taxComponent.getAppliedRate())
                            .taxAmount(taxComponent.getTaxAmount())
                            .applicabilityType(taxComponent.getApplicabilityType())
                            .build()
            );
        }

        Invoice saved = invoiceRepository.save(invoice);

        recordHistory(
                saved.getInvoiceId(),
                InvoiceStatus.REJECTED,
                InvoiceStatus.REJECTED,
                InvoiceApprovalAction.CORRECTED,
                refreshComment(repricingSummary)
        );

        return mapToResponse(saved);
    }

    /**
     * Re-copies every financial field, line item, and tax component onto
     * the existing, already-persisted Invoice from its authoritative
     * BillingSnapshot/TaxCalculation - the same copy-as-is population used
     * by {@link #generateInvoice(UUID)}, applied in place instead of to a
     * newly built Invoice. {@code invoiceId}, {@code invoiceNumber}, and
     * {@code status} are never touched here.
     */
    private void refreshInvoiceFromAuthoritativeData(
            Invoice invoice,
            BillingSnapshot snapshot,
            TaxCalculation taxCalculation,
            BillingConfigurationResponseDto configuration
    ) {

        invoice.setBillingSnapshotNumber(
                snapshot.getSnapshotNumber()
        );
        invoice.setTaxCalculationId(
                taxCalculation.getTaxCalculationId()
        );
        invoice.setProjectStartDate(
                configuration.getProjectStartDate()
        );
        invoice.setProjectEndDate(
                configuration.getProjectEndDate()
        );
        invoice.setBillingPeriodStart(
                snapshot.getBillingPeriodStart()
        );
        invoice.setBillingPeriodEnd(
                snapshot.getBillingPeriodEnd()
        );
        invoice.setCurrencyCode(snapshot.getCurrencyCode());
        invoice.setTaxRegionCode(snapshot.getTaxRegionCode());
        invoice.setSourceTaxJurisdictionCode(
                snapshot.getSourceTaxJurisdictionCode()
        );
        invoice.setDestinationTaxJurisdictionCode(
                snapshot.getDestinationTaxJurisdictionCode()
        );
        invoice.setPaymentTermCode(
                snapshot.getPaymentTermCode()
        );
        invoice.setPaymentTermName(
                snapshot.getPaymentTermName()
        );

        invoice.setSubtotal(
                taxCalculation.getTaxableAmount()
        );
        invoice.setTotalTaxAmount(
                taxCalculation.getTotalTaxAmount()
        );
        invoice.setGrandTotal(
                taxCalculation.getGrandTotal()
        );
        invoice.setDueDate(
                resolveDueDate(
                        snapshot,
                        invoice.getInvoiceDate()
                )
        );

        invoice.getItems().clear();

        for (
                BillingSnapshotItem snapshotItem
                : snapshot.getItems()
        ) {

            if (!com.AccountReceivableManagement.util.TmRateCalculator
                    .isIncluded(snapshotItem.getIncludeInInvoice())) {
                continue;
            }

            invoice.getItems().add(
                    InvoiceItem.builder()
                            .invoice(invoice)
                            .itemType(
                                    snapshotItem.getItemType()
                            )
                            .itemName(
                                    snapshotItem.getItemName()
                            )
                            .sourceReferenceId(
                                    snapshotItem
                                            .getSourceReferenceId()
                            )
                            .quantity(
                                    snapshotItem.getQuantity()
                            )
                            .rate(snapshotItem.getRate())
                            .amount(snapshotItem.getAmount())
                            .workDate(
                                    snapshotItem.getWorkDate()
                            )
                            .role(snapshotItem.getRole())
                            .resourceName(
                                    snapshotItem.getResourceName()
                            )
                            .baseRate(tmRateAudit(snapshotItem, snapshotItem.getBaseRate()))
                            .discountType(tmRateAudit(snapshotItem, snapshotItem.getDiscountType()))
                            .discountValue(tmRateAudit(snapshotItem, snapshotItem.getDiscountValue()))
                            .discountAmount(tmRateAudit(snapshotItem, snapshotItem.getDiscountAmount()))
                            .discountPeriodName(tmRateAudit(snapshotItem, snapshotItem.getDiscountPeriodName()))
                            .build()
            );
        }

        invoice.getTaxComponents().clear();

        for (
                TaxCalculationComponent taxComponent
                : taxCalculation.getComponents()
        ) {

            invoice.getTaxComponents().add(
                    InvoiceTaxComponent.builder()
                            .invoice(invoice)
                            .taxTypeId(
                                    taxComponent.getTaxTypeId()
                            )
                            .taxTypeCode(
                                    taxComponent.getTaxTypeCode()
                            )
                            .taxTypeName(
                                    taxComponent.getTaxTypeName()
                            )
                            .appliedRate(
                                    taxComponent.getAppliedRate()
                            )
                            .taxAmount(
                                    taxComponent.getTaxAmount()
                            )
                            .applicabilityType(
                                    taxComponent
                                            .getApplicabilityType()
                            )
                            .build()
            );
        }
    }

    @Override
    public InvoiceResponseDto correctNonFinancialFields(
            UUID invoiceId,
            InvoiceNonFinancialCorrectionRequestDto request
    ) {

        String clientName = validateAndTrimName(
                request.getClientName(),
                "Client name is required.",
                "Client name must not exceed "
                        + CLIENT_OR_PROJECT_NAME_MAX_LENGTH
                        + " characters."
        );

        String projectName = validateAndTrimName(
                request.getProjectName(),
                "Project name is required.",
                "Project name must not exceed "
                        + CLIENT_OR_PROJECT_NAME_MAX_LENGTH
                        + " characters."
        );

        Invoice invoice =
                invoiceRepository.findById(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Invoice could not be found."
                                )
                        );

        if (invoice.getStatus()
                != InvoiceStatus.REJECTED) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Only rejected invoices can be corrected."
            );
        }

        if (!resolveCorrectionState(
                invoiceId,
                InvoiceStatus.REJECTED
        ).correctionRequired()) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Invoice has already been corrected since its latest rejection. Wait for a new rejection before correcting again."
            );
        }

        invoice.setClientName(clientName);
        invoice.setProjectName(projectName);

        Invoice saved = invoiceRepository.save(invoice);

        recordHistory(
                saved.getInvoiceId(),
                InvoiceStatus.REJECTED,
                InvoiceStatus.REJECTED,
                InvoiceApprovalAction.CORRECTED,
                NON_FINANCIAL_CORRECTION_COMMENT
        );

        return mapToResponse(saved);
    }

    /**
     * Shared blank/length guard for {@code clientName}/{@code projectName}
     * in {@link #correctNonFinancialFields(UUID, InvoiceNonFinancialCorrectionRequestDto)} -
     * mirrors the manual validation style already used by
     * {@link #rejectInvoice(UUID, InvoiceRejectionRequestDto)} rather than
     * relying on {@code @Valid} binding.
     */
    private String validateAndTrimName(
            String value,
            String blankMessage,
            String tooLongMessage
    ) {

        if (value == null || value.isBlank()) {

            throw new GlobalExceptionHandler
                    .ValidationException(blankMessage);
        }

        String trimmed = value.trim();

        if (trimmed.length() > CLIENT_OR_PROJECT_NAME_MAX_LENGTH) {

            throw new GlobalExceptionHandler
                    .ValidationException(tooLongMessage);
        }

        return trimmed;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isCorrectionRequired(
            UUID invoiceId
    ) {

        Invoice invoice =
                invoiceRepository.findById(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Invoice could not be found."
                                )
                        );

        return resolveCorrectionState(
                invoiceId,
                invoice.getStatus()
        ).correctionRequired();
    }

    @Override
    public InvoiceResponseDto approveInvoice(
            UUID invoiceId
    ) {
        return approveInvoice(invoiceId, null);
    }

    @Override
    public InvoiceResponseDto approveInvoice(
            UUID invoiceId,
            String comment
    ) {

        String approvalComment = comment == null || comment.isBlank() ? null : comment.trim();
        if (approvalComment != null && approvalComment.length() > HISTORY_COMMENT_MAX_LENGTH) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Approval comment must not exceed " + HISTORY_COMMENT_MAX_LENGTH + " characters.");
        }

        com.AccountReceivableManagement.security.Actor approver = financialActionAuthorizer.requirePermission(
                com.AccountReceivableManagement.security.FinancialAction.INVOICE_APPROVAL);

        Invoice invoice =
                invoiceRepository.findById(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler
                                        .ResourceNotFoundException(
                                        "Invoice could not be found."
                                )
                        );

        // =========================================================
        // VALIDATE APPROVAL LOCK
        // =========================================================

        recordActionLockService.validateLockOwner(LockResourceType.INVOICE, invoiceId,
                com.AccountReceivableManagement.entity_enums.common.LockActionType.APPROVAL);

        if (invoice.getStatus()
                != InvoiceStatus.PENDING_APPROVAL) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    "Only invoices pending approval can be approved."
            );
        }

        // Maker-checker: whoever submitted it for approval cannot approve it.
        financialActionAuthorizer.requireDifferentFromMaker(
                invoiceApprovalHistoryRepository
                        .findTopByInvoiceIdAndActionOrderByActionAtDesc(invoiceId, InvoiceApprovalAction.SUBMITTED)
                        .map(InvoiceApprovalHistory::getActionByUserId)
                        .orElse(null),
                approver, "invoice");

        InvoiceStatus previousStatus = invoice.getStatus();

        // GST / expected-TDS review frozen with the approval (refused if the invoice's GST is inconsistent).
        if (invoiceTaxReviewService != null) {
            invoiceTaxReviewService.freezeForApproval(invoiceId, approver);
        }

        invoice.setStatus(InvoiceStatus.APPROVED);


        Invoice saved = invoiceRepository.save(invoice);

        recordHistory(
                saved.getInvoiceId(),
                previousStatus,
                InvoiceStatus.APPROVED,
                InvoiceApprovalAction.APPROVED,
                approvalComment
        );

        completeAutomaticBillingRunsAfterCommit(saved.getInvoiceId());

        return mapToResponse(saved);
    }

    /**
     * An automatic billing run stops at PENDING_APPROVAL once it has handed
     * its invoice over; the manual approval ends it (PENDING_APPROVAL ->
     * COMPLETED). Done only after the approval has committed, through the
     * run service's own transaction, and never fails the approval: the run
     * is execution tracking, the invoice status is the business state.
     */
    private void completeAutomaticBillingRunsAfterCommit(UUID invoiceId) {
        if (automaticBillingRunRepository == null || automaticBillingRunService == null
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    automaticBillingRunRepository.findAllByInvoiceId(invoiceId).stream()
                            .filter(run -> run.getStatus() == AutomaticBillingRunStatus.PENDING_APPROVAL)
                            .forEach(run -> automaticBillingRunService.completeAfterApproval(
                                    run.getAutomaticBillingRunId()));
                } catch (RuntimeException ex) {
                    log.error("Invoice {} was approved but its automatic billing run could not be marked "
                            + "COMPLETED.", invoiceId, ex);
                }
            }
        });
    }

    private static final String INVOICE_DOCUMENT_CONTENT_TYPE = "application/pdf";

    /** One cent per line: line amounts are stored rounded, the subtotal from the unrounded total. */
    private static final BigDecimal LINE_ROUNDING_TOLERANCE_PER_ITEM = new BigDecimal("0.01");

    @Override
    public InvoiceResponseDto finalizeInvoiceDocument(UUID invoiceId) {

        com.AccountReceivableManagement.security.Actor approver = financialActionAuthorizer.requirePermission(
                com.AccountReceivableManagement.security.FinancialAction.INVOICE_APPROVAL);

        // Serializes concurrent approve/finalize requests: the second sees READY_TO_SEND.
        Invoice invoice =
                invoiceRepository.findByIdForUpdate(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Invoice could not be found."
                                ));

        // Already finalized (and possibly already sent): never regenerate the official document.
        if ((invoice.getStatus() == InvoiceStatus.READY_TO_SEND || invoice.getStatus() == InvoiceStatus.SENT)
                && invoiceDocumentRepository.existsByInvoiceId(invoiceId)) {
            return mapToResponse(invoice);
        }

        if (invoice.getStatus() != InvoiceStatus.APPROVED
                && invoice.getStatus() != InvoiceStatus.READY_TO_SEND) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Only an approved invoice can have its document generated (current status "
                            + invoice.getStatus() + ")."
            );
        }

        validateInvoiceReadyForDocument(invoice);

        InvoiceResponseDto content = mapToResponse(invoice);

        // Renders from the persisted invoice only; throws PdfGenerationException on failure.
        byte[] pdf = invoiceDocumentService.generateInvoicePdf(content);
        if (pdf == null || pdf.length == 0) {
            throw new PdfGenerationException("The invoice document was empty.", null);
        }

        InvoiceDocument document = invoiceDocumentRepository.findByInvoiceId(invoiceId)
                .orElseGet(() -> InvoiceDocument.builder().invoiceId(invoiceId).build());
        document.setFileName("invoice-" + invoice.getInvoiceNumber() + ".pdf");
        document.setContentType(INVOICE_DOCUMENT_CONTENT_TYPE);
        document.setContent(pdf);
        document.setSizeBytes((long) pdf.length);
        document.setChecksumSha256(sha256Hex(pdf));
        document.setGeneratedAt(LocalDateTime.now());

        try {
            invoiceDocumentRepository.saveAndFlush(document);
        } catch (DataIntegrityViolationException ex) {
            // A concurrent finalization stored it first (uk_invoice_document_invoice).
            throw new GlobalExceptionHandler.DuplicateResourceException(
                    "The invoice document has already been generated."
            );
        }

        invoice.setStatus(InvoiceStatus.READY_TO_SEND);
        Invoice saved = invoiceRepository.save(invoice);

        log.info("Invoice {} document finalized ({} bytes); invoice is READY_TO_SEND.",
                invoice.getInvoiceNumber(), pdf.length);

        return mapToResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public InvoiceDocument getInvoiceDocument(UUID invoiceId) {

        Invoice invoice =
                invoiceRepository.findById(invoiceId)
                        .orElseThrow(() ->
                                new GlobalExceptionHandler.ResourceNotFoundException(
                                        "Invoice could not be found."
                                ));

        if (invoice.getStatus() != InvoiceStatus.READY_TO_SEND && invoice.getStatus() != InvoiceStatus.SENT) {
            throw new GlobalExceptionHandler.ResourceNotFoundException(
                    "The invoice document has not been generated yet."
            );
        }

        return invoiceDocumentRepository.findByInvoiceId(invoiceId)
                .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                        "The invoice document has not been generated yet."
                ));
    }

    /**
     * What the finalized document needs and must agree with: client,
     * project, billing period, currency, line items and tax breakdown, with
     * totals that reconcile. Every value is the persisted invoice's own.
     */
    private void validateInvoiceReadyForDocument(Invoice invoice) {

        List<String> missing = new java.util.ArrayList<>();
        if (isBlank(invoice.getInvoiceNumber())) missing.add("invoice number");
        if (invoice.getInvoiceDate() == null) missing.add("invoice date");
        if (isBlank(invoice.getClientName())) missing.add("client");
        if (invoice.getProjectId() == null && isBlank(invoice.getProjectName())) missing.add("project");
        if (invoice.getBillingPeriodStart() == null || invoice.getBillingPeriodEnd() == null) {
            missing.add("billing period");
        }
        if (isBlank(invoice.getCurrencyCode())) missing.add("currency");
        if (invoice.getItems() == null || invoice.getItems().isEmpty()) missing.add("line items");
        if (invoice.getSubtotal() == null || invoice.getTotalTaxAmount() == null
                || invoice.getGrandTotal() == null) {
            missing.add("totals");
        }
        if (!missing.isEmpty()) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The invoice document cannot be generated because the invoice has no "
                            + String.join(", ", missing) + "."
            );
        }

        if (invoice.getSubtotal().add(invoice.getTotalTaxAmount()).compareTo(invoice.getGrandTotal()) != 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The invoice document cannot be generated because the grand total does not equal "
                            + "the subtotal plus tax."
            );
        }

        BigDecimal componentTax = invoice.getTaxComponents() == null ? BigDecimal.ZERO
                : invoice.getTaxComponents().stream()
                        .map(InvoiceTaxComponent::getTaxAmount)
                        .filter(java.util.Objects::nonNull)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (componentTax.compareTo(invoice.getTotalTaxAmount()) != 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The invoice document cannot be generated because the tax breakdown does not add up "
                            + "to the total tax."
            );
        }

        BigDecimal lineTotal = invoice.getItems().stream()
                .map(InvoiceItem::getAmount)
                .filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal tolerance = LINE_ROUNDING_TOLERANCE_PER_ITEM.multiply(
                BigDecimal.valueOf(invoice.getItems().size()));
        if (lineTotal.subtract(invoice.getSubtotal()).abs().compareTo(tolerance) > 0) {
            throw new GlobalExceptionHandler.ValidationException(
                    "The invoice document cannot be generated because the line items total "
                            + lineTotal + " does not match the subtotal " + invoice.getSubtotal() + "."
            );
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String sha256Hex(byte[] content) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available.", ex);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<InvoiceApprovalHistoryResponseDto> getApprovalHistory(
            UUID invoiceId
    ) {

        if (!invoiceRepository.existsById(invoiceId)) {

            throw new GlobalExceptionHandler
                    .ResourceNotFoundException(
                    "Invoice could not be found."
            );
        }

        return invoiceApprovalHistoryRepository
                .findByInvoiceIdOrderByActionAtAsc(invoiceId)
                .stream()
                .map(this::mapToHistoryResponse)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<InvoiceApprovalSummaryResponseDto> getPendingApprovalInvoices() {

        return invoiceRepository
                .findAllByStatusOrderByGeneratedAtDesc(
                        InvoiceStatus.PENDING_APPROVAL
                )
                .stream()
                .map(this::mapToApprovalSummary)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<InvoiceApprovalWorkspaceResponseDto> getApprovalWorkspaceInvoices() {

        List<Invoice> invoices =
                invoiceRepository
                        .findAllInApprovalWorkflowOrderByGeneratedAtDesc();

        if (invoices.isEmpty()) {
            return List.of();
        }

        List<UUID> invoiceIds =
                invoices.stream()
                        .map(Invoice::getInvoiceId)
                        .toList();

        Map<UUID, List<InvoiceApprovalHistory>> historyByInvoiceId =
                invoiceApprovalHistoryRepository
                        .findByInvoiceIdInOrderByActionAtAsc(invoiceIds)
                        .stream()
                        .collect(
                                Collectors.groupingBy(
                                        InvoiceApprovalHistory::getInvoiceId
                                )
                        );

        return invoices.stream()
                .map(invoice ->
                        mapToWorkspaceSummary(
                                invoice,
                                historyByInvoiceId.getOrDefault(
                                        invoice.getInvoiceId(),
                                        List.of()
                                )
                        )
                )
                .toList();
    }

    /**
     * Defensive guard only - does not recompute anything. Fails invoice
     * generation (or, reused, invoice correction-refresh) if the persisted
     * TaxCalculation's own totals are internally inconsistent, rather than
     * silently correcting them.
     */
    private void validateTaxCalculationConsistency(
            TaxCalculation taxCalculation,
            String inconsistencyMessage
    ) {

        BigDecimal expectedGrandTotal =
                taxCalculation.getTaxableAmount()
                        .add(taxCalculation.getTotalTaxAmount());

        if (expectedGrandTotal.compareTo(
                taxCalculation.getGrandTotal()
        ) != 0) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    inconsistencyMessage
            );
        }

        // The invoice copies both the total and the components, so they
        // must agree - the breakdown has to explain the tax charged.
        BigDecimal componentTaxTotal =
                taxCalculation.getComponents()
                        .stream()
                        .map(TaxCalculationComponent::getTaxAmount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);

        if (componentTaxTotal.compareTo(
                taxCalculation.getTotalTaxAmount()
        ) != 0) {

            throw new GlobalExceptionHandler
                    .ValidationException(
                    inconsistencyMessage
            );
        }
    }

    /**
     * {@code INV-yyyyMMddHHmmss-XXXXXX} (25 chars, fits the 30-char
     * invoice_number column). The timestamp alone has one-second resolution,
     * so two invoices generated in the same second - an automatic billing
     * batch, or two users - collided on uk_invoice_number and the second was
     * rejected as a duplicate; the random suffix keeps them unique, as it does
     * for billing snapshot numbers. Existing numbers are left as they are.
     */
    String generateInvoiceNumber() {
        String suffix = UUID.randomUUID().toString().replace("-", "")
                .substring(0, INVOICE_NUMBER_SUFFIX_LENGTH).toUpperCase(Locale.ROOT);
        return "INV-" + LocalDateTime.now()
                .format(INVOICE_NUMBER_FORMATTER) + "-" + suffix;
    }

    /**
     * Resolves the due date from the billing snapshot's own (frozen)
     * payment term. Returns {@code null} - never a guessed value - when the
     * snapshot has no payment term or it cannot be resolved to a
     * {@code paymentDays} figure.
     */
    private LocalDate resolveDueDate(
            BillingSnapshot snapshot,
            LocalDate invoiceDate
    ) {

        if (snapshot.getPaymentTermId() == null) {
            return null;
        }

        return paymentTermsMasterRepository
                .findById(snapshot.getPaymentTermId())
                .map(PaymentTermsMaster::getPaymentDays)
                .map(invoiceDate::plusDays)
                .orElse(null);
    }

        private LocalDate resolveDueDate(
                        UUID paymentTermId,
                        LocalDate invoiceDate
        ) {

        if (paymentTermId == null) {
            return null;
        }

        return paymentTermsMasterRepository
                .findById(paymentTermId)
                .map(PaymentTermsMaster::getPaymentDays)
                .map(invoiceDate::plusDays)
                .orElse(null);
    }

    /**
     * G-12: an occurrence's tax calculation is frozen; the invoice copies its
     * amounts. If the billing configuration's tax region or currency changed
     * since (an edit re-approved after tax was calculated), those amounts
     * would be invoiced under a region or currency they were never calculated
     * for. Refuse instead of silently mixing them; a calculation made before
     * the currency was recorded is checked on its tax region only.
     */
    private void requireTaxContextUnchanged(
            TaxCalculation taxCalculation,
            BillingConfigurationResponseDto configuration
    ) {
        if (taxCalculation.getTaxRegionId() != null && configuration.getTaxRegionId() != null
                && !taxCalculation.getTaxRegionId().equals(configuration.getTaxRegionId())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be generated because the billing configuration's tax region changed "
                            + "after tax was calculated for this billing occurrence. The tax calculation "
                            + "must be corrected before invoicing."
            );
        }
        if (taxCalculation.getCurrencyCode() != null && configuration.getCurrencyCode() != null
                && !taxCalculation.getCurrencyCode().equalsIgnoreCase(configuration.getCurrencyCode())) {
            throw new GlobalExceptionHandler.ValidationException(
                    "Invoice cannot be generated because the billing configuration's currency changed from "
                            + taxCalculation.getCurrencyCode() + " to " + configuration.getCurrencyCode()
                            + " after tax was calculated for this billing occurrence. The tax calculation "
                            + "must be corrected before invoicing."
            );
        }
    }

    /**
     * The T&M rate audit (base rate, discount) belongs to TIME_ENTRY lines only. An expense is billed at its approved
     * cost basis, so none of it is ever carried onto an EXPENSE line, whatever the snapshot item holds.
     */
    /** Sum of the persisted line amounts of one type (null when the invoice has no line of it); never recomputed from rate x quantity. */
    static BigDecimal sumLinesOfType(List<InvoiceItemResponseDto> items, BillingItemType type) {
        List<BigDecimal> amounts = items.stream()
                .filter(item -> item.getItemType() == type && item.getAmount() != null)
                .map(InvoiceItemResponseDto::getAmount)
                .toList();
        return amounts.isEmpty() ? null : amounts.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static <T> T tmRateAudit(BillingSnapshotItem item, T value) {
        return item.getItemType() == BillingItemType.TIME_ENTRY ? value : null;
    }

    /**
     * The billing configuration the invoice was generated under, through its
     * source - the snapshot (T&amp;M) or the occurrence. Invoices do not store
     * it; a project can have several configurations over time. Null when the
     * source cannot be read.
     */
    private UUID billingConfigurationIdOf(Invoice invoice) {
        if (invoice.getBillingSnapshotId() != null && billingSnapshotRepository != null) {
            return billingSnapshotRepository.findById(invoice.getBillingSnapshotId())
                    .map(BillingSnapshot::getBillingConfigurationId)
                    .orElse(null);
        }
        if (invoice.getBillingScheduleId() != null && billingScheduleRepository != null) {
            return billingScheduleRepository.findById(invoice.getBillingScheduleId())
                    .map(BillingSchedule::getBillingConfiguration)
                    .map(com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration::getBillingConfigurationId)
                    .orElse(null);
        }
        return null;
    }

    private InvoiceResponseDto mapToResponse(
            Invoice invoice
    ) {

        // A document is available when its finalized PDF is actually stored,
        // not merely because the status says so (READY_TO_SEND_WITHOUT_DOCUMENT
        // is a reconciliation finding precisely because the two can diverge).
        boolean documentAvailable = (invoice.getStatus() == InvoiceStatus.READY_TO_SEND
                || invoice.getStatus() == InvoiceStatus.SENT)
                && invoice.getInvoiceId() != null
                && invoiceDocumentRepository.existsByInvoiceId(invoice.getInvoiceId());

        List<InvoiceItemResponseDto> items =
                java.util.stream.IntStream
                        .range(0, invoice.getItems().size())
                        .mapToObj(index -> {
                                InvoiceItem item = invoice.getItems().get(index);
                                return InvoiceItemResponseDto.builder()
                                        .invoiceItemId(
                                                item.getInvoiceItemId()
                                        )
                                        .lineNumber(index + 1)
                                        .itemType(item.getItemType())
                                        .itemName(item.getItemName())
                                        .sourceReferenceId(
                                                item
                                                        .getSourceReferenceId()
                                        )
                                        .quantity(item.getQuantity())
                                        .rate(item.getRate())
                                        .amount(item.getAmount())
                                        .workDate(item.getWorkDate())
                                        .role(item.getRole())
                                        .resourceName(
                                                item.getResourceName()
                                        )
                                        .baseRate(item.getBaseRate())
                                        .discountType(item.getDiscountType())
                                        .discountValue(item.getDiscountValue())
                                        .discountAmount(item.getDiscountAmount())
                                        .discountPeriodName(item.getDiscountPeriodName())
                                        .build();
                        })
                        .toList();

        List<InvoiceTaxComponentResponseDto> taxComponents =
                invoice.getTaxComponents()
                        .stream()
                        .map(component ->
                                InvoiceTaxComponentResponseDto
                                        .builder()
                                        .invoiceTaxComponentId(
                                                component
                                                        .getInvoiceTaxComponentId()
                                        )
                                        .taxTypeId(
                                                component.getTaxTypeId()
                                        )
                                        .taxTypeCode(
                                                component
                                                        .getTaxTypeCode()
                                        )
                                        .taxTypeName(
                                                component
                                                        .getTaxTypeName()
                                        )
                                        .appliedRate(
                                                component
                                                        .getAppliedRate()
                                        )
                                        .taxAmount(
                                                component.getTaxAmount()
                                        )
                                        .applicabilityType(
                                                component
                                                        .getApplicabilityType()
                                        )
                                        .build()
                        )
                        .toList();

        CorrectionState correctionState =
                resolveCorrectionState(
                        invoice.getInvoiceId(),
                        invoice.getStatus()
                );

        return InvoiceResponseDto.builder()
                .generated(true)
                .invoiceId(invoice.getInvoiceId())
                .invoiceNumber(invoice.getInvoiceNumber())
                .status(invoice.getStatus())
                .billingSnapshotId(
                        invoice.getBillingSnapshotId()
                )
                .billingScheduleId(invoice.getBillingScheduleId())
                .billingSnapshotNumber(
                        invoice.getBillingSnapshotNumber()
                )
                .taxCalculationId(
                        invoice.getTaxCalculationId()
                )
                .clientId(invoice.getClientId())
                .clientName(invoice.getClientName())
                .countryCode(invoice.getCountryCode())
                .billingAddress(invoice.getBillingAddress())
                .gstinOrTaxId(invoice.getGstinOrTaxId())
                .contact(invoice.getContact())
                .projectId(invoice.getProjectId())
                .projectName(invoice.getProjectName())
                .projectStartDate(invoice.getProjectStartDate())
                .projectEndDate(invoice.getProjectEndDate())
                .billingPeriodStart(
                        invoice.getBillingPeriodStart()
                )
                .billingPeriodEnd(
                        invoice.getBillingPeriodEnd()
                )
                .currencyCode(invoice.getCurrencyCode())
                .paymentTermCode(invoice.getPaymentTermCode())
                .paymentTermName(invoice.getPaymentTermName())
                .email(invoice.getEmail())
                .phone(invoice.getPhone())
                .sellerLegalName(invoice.getSellerLegalName())
                .sellerAddressLine1(invoice.getSellerAddressLine1())
                .sellerAddressLine2(invoice.getSellerAddressLine2())
                .sellerCity(invoice.getSellerCity())
                .sellerState(invoice.getSellerState())
                .sellerPostalCode(invoice.getSellerPostalCode())
                .sellerCountry(invoice.getSellerCountry())
                .sellerGstin(invoice.getSellerGstin())
                .sellerEmail(invoice.getSellerEmail())
                .sellerPhone(invoice.getSellerPhone())
                .sellerLogoReference(invoice.getSellerLogoReference())
                .sellerSignatureReference(invoice.getSellerSignatureReference())
                .invoiceNotes(invoice.getInvoiceNotes())
                .termsAndConditions(invoice.getTermsAndConditions())
                .paymentInstructions(invoice.getPaymentInstructions())
                .taxRegionCode(invoice.getTaxRegionCode())
                .sourceTaxJurisdictionCode(invoice.getSourceTaxJurisdictionCode())
                .destinationTaxJurisdictionCode(invoice.getDestinationTaxJurisdictionCode())
                .invoiceDate(invoice.getInvoiceDate())
                .dueDate(invoice.getDueDate())
                .items(items)
                .timeMaterialSubtotal(sumLinesOfType(items, BillingItemType.TIME_ENTRY))
                .expenseSubtotal(sumLinesOfType(items, BillingItemType.EXPENSE))
                .taxComponents(taxComponents)
                .subtotal(invoice.getSubtotal())
                .totalTaxAmount(invoice.getTotalTaxAmount())
                .grandTotal(invoice.getGrandTotal())
                .generatedAt(invoice.getGeneratedAt())
                .correctionRequired(
                        correctionState.correctionRequired()
                )
                .lastCorrectedAt(
                        correctionState.lastCorrectedAt()
                )
                .documentAvailable(documentAvailable)
                .documentUrl(documentAvailable
                        ? "/api/v1/invoices/" + invoice.getInvoiceId() + "/document"
                        : null)
                .build();
    }

    /**
     * Maps one row of {@code GET /api/v1/invoices} directly from the
     * persisted Invoice - every value copied as-is, nothing recalculated.
     */
    private InvoiceSummaryResponseDto mapToSummary(
            Invoice invoice
    ) {

        return InvoiceSummaryResponseDto.builder()
                .invoiceId(invoice.getInvoiceId())
                .invoiceNumber(invoice.getInvoiceNumber())
                .status(invoice.getStatus())
                .billingSnapshotId(
                        invoice.getBillingSnapshotId()
                )
                .billingSnapshotNumber(
                        invoice.getBillingSnapshotNumber()
                )
                .clientName(invoice.getClientName())
                .projectName(invoice.getProjectName())
                .billingPeriodStart(
                        invoice.getBillingPeriodStart()
                )
                .billingPeriodEnd(
                        invoice.getBillingPeriodEnd()
                )
                .invoiceDate(invoice.getInvoiceDate())
                .dueDate(invoice.getDueDate())
                .currencyCode(invoice.getCurrencyCode())
                .paymentTermCode(invoice.getPaymentTermCode())
                .subtotal(invoice.getSubtotal())
                .totalTaxAmount(invoice.getTotalTaxAmount())
                .grandTotal(invoice.getGrandTotal())
                .build();
    }

    /**
     * Appended independently of the Invoice's own save - not cascaded
     * through it - matching the standalone-audit-table convention already
     * used by {@code SoftwareBillingHistory}.
     */
    private void recordHistory(
            UUID invoiceId,
            InvoiceStatus previousStatus,
            InvoiceStatus newStatus,
            InvoiceApprovalAction action,
            String comment
    ) {

        com.AccountReceivableManagement.security.Actor actor = financialActionAuthorizer != null
                ? financialActionAuthorizer.currentActor()
                : com.AccountReceivableManagement.security.Actor.SYSTEM;

        InvoiceApprovalHistory history =
                InvoiceApprovalHistory.builder()
                        .invoiceId(invoiceId)
                        .previousStatus(previousStatus)
                        .newStatus(newStatus)
                        .action(action)
                        .actionBy(actor.label())
                        .actionByUserId(actor.userId())
                        .actionAt(LocalDateTime.now())
                        .comment(comment)
                        .build();

        invoiceApprovalHistoryRepository.save(history);
    }

    private InvoiceApprovalHistoryResponseDto mapToHistoryResponse(
            InvoiceApprovalHistory history
    ) {

        return InvoiceApprovalHistoryResponseDto.builder()
                .action(history.getAction())
                .previousStatus(history.getPreviousStatus())
                .newStatus(history.getNewStatus())
                .actionBy(history.getActionBy())
                .actionAt(history.getActionAt())
                .comment(history.getComment())
                .build();
    }

    /**
     * Maps one row of {@code GET /api/v1/invoices/pending-approval} directly
     * from the persisted Invoice, enriched with its latest SUBMITTED
     * history entry - nothing recalculated.
     */
    private InvoiceApprovalSummaryResponseDto mapToApprovalSummary(
            Invoice invoice
    ) {

        InvoiceApprovalHistory latestSubmission =
                invoiceApprovalHistoryRepository
                        .findTopByInvoiceIdAndActionOrderByActionAtDesc(
                                invoice.getInvoiceId(),
                                InvoiceApprovalAction.SUBMITTED
                        )
                        .orElse(null);

        return InvoiceApprovalSummaryResponseDto.builder()
                .invoiceId(invoice.getInvoiceId())
                .invoiceNumber(invoice.getInvoiceNumber())
                .status(invoice.getStatus())
                .billingSnapshotId(
                        invoice.getBillingSnapshotId()
                )
                .billingSnapshotNumber(
                        invoice.getBillingSnapshotNumber()
                )
                .clientName(invoice.getClientName())
                .projectName(invoice.getProjectName())
                .billingPeriodStart(
                        invoice.getBillingPeriodStart()
                )
                .billingPeriodEnd(
                        invoice.getBillingPeriodEnd()
                )
                .invoiceDate(invoice.getInvoiceDate())
                .dueDate(invoice.getDueDate())
                .currencyCode(invoice.getCurrencyCode())
                .grandTotal(invoice.getGrandTotal())
                .submittedAt(
                        latestSubmission != null
                                ? latestSubmission.getActionAt()
                                : null
                )
                .submittedBy(
                        latestSubmission != null
                                ? latestSubmission.getActionBy()
                                : null
                )
                .build();
    }

    /**
     * Maps one row of {@code GET /api/v1/invoices/approval-workspace}
     * directly from the persisted Invoice, enriched from its already
     * bulk-fetched history (ascending by actionAt) - no per-invoice query,
     * nothing recalculated.
     */
    private InvoiceApprovalWorkspaceResponseDto mapToWorkspaceSummary(
            Invoice invoice,
            List<InvoiceApprovalHistory> history
    ) {

        InvoiceApprovalHistory latestSubmission = null;
        InvoiceApprovalHistory latestAction = null;

        for (InvoiceApprovalHistory entry : history) {

            if (entry.getAction()
                    == InvoiceApprovalAction.SUBMITTED) {
                latestSubmission = entry;
            }

            latestAction = entry;
        }

        CorrectionState correctionState =
                invoice.getStatus() == InvoiceStatus.REJECTED
                        ? computeCorrectionState(history)
                        : new CorrectionState(false, null);

        return InvoiceApprovalWorkspaceResponseDto.builder()
                .invoiceId(invoice.getInvoiceId())
                .invoiceNumber(invoice.getInvoiceNumber())
                .status(invoice.getStatus())
                .billingSnapshotId(
                        invoice.getBillingSnapshotId()
                )
                .billingSnapshotNumber(
                        invoice.getBillingSnapshotNumber()
                )
                .clientName(invoice.getClientName())
                .projectName(invoice.getProjectName())
                .billingPeriodStart(
                        invoice.getBillingPeriodStart()
                )
                .billingPeriodEnd(
                        invoice.getBillingPeriodEnd()
                )
                .invoiceDate(invoice.getInvoiceDate())
                .dueDate(invoice.getDueDate())
                .currencyCode(invoice.getCurrencyCode())
                .grandTotal(invoice.getGrandTotal())
                .submittedAt(
                        latestSubmission != null
                                ? latestSubmission.getActionAt()
                                : null
                )
                .submittedBy(
                        latestSubmission != null
                                ? latestSubmission.getActionBy()
                                : null
                )
                .lastAction(
                        latestAction != null
                                ? latestAction.getAction()
                                : null
                )
                .lastActionAt(
                        latestAction != null
                                ? latestAction.getActionAt()
                                : null
                )
                .correctionRequired(
                        correctionState.correctionRequired()
                )
                .lastCorrectedAt(
                        correctionState.lastCorrectedAt()
                )
                .build();
    }

    /**
     * {@code correctionRequired} is {@code true} only when the invoice is
     * currently {@code REJECTED} and no {@code CORRECTED} history entry has
     * been recorded since the latest {@code REJECTED} entry - i.e. a prior
     * correction from an earlier rejection cycle does not satisfy a newer
     * rejection (see {@link #submitForApproval(UUID)}). Fetches history
     * itself - only called for a {@code REJECTED} invoice, so this is a
     * single extra query on an already-infrequent path, never inside a bulk
     * listing.
     */
    private CorrectionState resolveCorrectionState(
            UUID invoiceId,
            InvoiceStatus status
    ) {

        if (status != InvoiceStatus.REJECTED) {
            return new CorrectionState(false, null);
        }

        return computeCorrectionState(
                invoiceApprovalHistoryRepository
                        .findByInvoiceIdOrderByActionAtAsc(invoiceId)
        );
    }

    /**
     * Pure computation over an already-fetched, ascending-by-actionAt
     * history list - used both by {@link #resolveCorrectionState(UUID,
     * InvoiceStatus)} (single-invoice paths) and by
     * {@link #mapToWorkspaceSummary(Invoice, List)} (which already
     * bulk-fetches history for every returned invoice, so no extra query is
     * incurred there).
     */
    private CorrectionState computeCorrectionState(
            List<InvoiceApprovalHistory> historyAscendingByActionAt
    ) {

        LocalDateTime latestCorrectionAt = null;

        // Decided by the history's order, not by comparing timestamps: a
        // correction and a later rejection recorded within the same clock
        // tick compare equal, which let a rejected invoice be resubmitted
        // without its correction. Each rejection requires a correction that
        // comes after it.
        boolean correctionRequired = false;

        for (
                InvoiceApprovalHistory entry
                : historyAscendingByActionAt
        ) {

            if (entry.getAction()
                    == InvoiceApprovalAction.REJECTED) {
                correctionRequired = true;
            } else if (entry.getAction()
                    == InvoiceApprovalAction.CORRECTED) {
                latestCorrectionAt = entry.getActionAt();
                correctionRequired = false;
            }
        }

        return new CorrectionState(
                correctionRequired,
                latestCorrectionAt
        );
    }

    /**
     * {@code lastCorrectedAt} is the most recent {@code CORRECTED} entry's
     * {@code actionAt} regardless of cycle - purely informational - while
     * {@code correctionRequired} is the authoritative, cycle-aware
     * readiness flag actually enforced by {@link #submitForApproval(UUID)}.
     */
    private record CorrectionState(
            boolean correctionRequired,
            LocalDateTime lastCorrectedAt
    ) {
    }
}
