package com.AccountReceivableManagement.service_Imple.projectbilling_config;

import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingMilestonePlanResponseDto;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingPaymentEntryResponseDto;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.ApprovalStatus;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PaymentStructure;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.automatic_billing.AutomaticBillingRunRepository;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingAcquisitionRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.dto.projectbilling_config.BillingConfigurationRejectRequestDto;
import org.springframework.security.access.AccessDeniedException;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.client.ClientRepository;
import com.AccountReceivableManagement.repo.project.ProjectMasterReferenceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.*;
import com.AccountReceivableManagement.service_interface.concurrency_approval.RecordActionLockService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingMilestonePlanService;
import com.AccountReceivableManagement.service_interface.projectbilling_config.BillingPeriodCalculatorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BillingConfigurationServiceImplTest {

    @Mock private BillingConfigurationRepository billingConfigurationRepository;
    @Mock private com.AccountReceivableManagement.repo.projectbilling_config
            .BillingConfigurationOverviewQueryRepository billingConfigurationOverviewQueryRepository;
    @Mock private ClientRepository clientRepository;
    @Mock private ProjectMasterReferenceRepository projectRepository;
    @Mock private BillingTypeMasterRepository billingTypeRepository;
    @Mock private CurrencyMasterRepository currencyRepository;
    @Mock private PaymentTermsMasterRepository paymentTermsRepository;
    @Mock private BillingFrequencyMasterRepository billingFrequencyRepository;
    @Mock private TaxRegionMasterRepository taxRegionRepository;
    @Mock private BillingTMRateCardRepository billingTMRateCardRepository;
    @Mock private BillingFixedPriceRepository billingFixedPriceRepository;
    @Mock private BillingRecurringConfigurationRepository billingRecurringConfigurationRepository;
    @Mock private ProjectMasterReferenceRepository projectMasterReferenceRepository;
    @Mock private BillingScheduleRepository billingScheduleRepository;
    @Mock private BillingSnapshotRepository billingSnapshotRepository;
    @Mock private BillingOccurrenceServiceImpl billingOccurrenceService;
    @Mock private ProjectEligibilityRepository projectEligibilityRepository;
    @Mock private BillingPeriodCalculatorService billingPeriodCalculatorService;
    @Mock private BillingMilestonePlanRepository billingMilestonePlanRepository;
    @Mock private BillingPaymentEntryRepository billingPaymentEntryRepository;
    @Mock private BillingMilestonePlanService billingMilestonePlanService;
    @Mock private BillingConfigurationChangeTrackingService changeTrackingService;
    @Mock private RecordActionLockService recordActionLockService;
    @Mock private BillingConfigurationSnapshotRepository snapshotRepository;
    @Mock private BillingAcquisitionRepository billingAcquisitionRepository;
    @Mock private FinancialActionAuthorizer financialActionAuthorizer;
    @Mock private AutomaticBillingRunRepository automaticBillingRunRepository;
    @Mock private com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository invoiceRepository;
    @Mock private com.AccountReceivableManagement.service_Imple.billing_data_acquisition
            .BillingConfigurationSnapshotResyncService snapshotResyncService;

    private static final Actor FINANCE_MANAGER = new Actor(20L, "finance.manager@example.com");

    private BillingConfigurationServiceImpl service;

    private UUID configurationId;
    private BillingConfiguration draftConfiguration;

    @BeforeEach
    void setUp() {
        service = new BillingConfigurationServiceImpl(
                billingConfigurationRepository,
                billingConfigurationOverviewQueryRepository,
                clientRepository,
                projectRepository,
                billingTypeRepository,
                currencyRepository,
                paymentTermsRepository,
                billingFrequencyRepository,
                taxRegionRepository,
                billingTMRateCardRepository,
                billingFixedPriceRepository,
                billingRecurringConfigurationRepository,
                projectMasterReferenceRepository,
                billingScheduleRepository,
                billingSnapshotRepository,
                billingOccurrenceService,
                projectEligibilityRepository,
                billingPeriodCalculatorService,
                financialActionAuthorizer,
                billingMilestonePlanRepository,
                billingPaymentEntryRepository,
                billingMilestonePlanService,
                changeTrackingService,
                recordActionLockService,
                snapshotRepository,
                billingAcquisitionRepository,
                automaticBillingRunRepository,
                invoiceRepository,
                snapshotResyncService);

        configurationId = UUID.randomUUID();
        draftConfiguration = BillingConfiguration.builder()
                .billingConfigurationId(configurationId)
                .approvalStatus(ApprovalStatus.DRAFT)
                .build();
    }

    // =========================================================
    // E. Referenced by a historical BillingSnapshot -> rejected
    // =========================================================

    @Test
    void deleteBillingConfiguration_referencedBySnapshot_rejectsDeletion() {
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(draftConfiguration));
        when(billingSnapshotRepository.existsByBillingConfigurationId(configurationId))
                .thenReturn(true);

        assertThatThrownBy(() -> service.deleteBillingConfiguration(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("referenced by historical Billing Snapshot data");

        verify(billingConfigurationRepository, never()).delete(any());
        verify(billingFixedPriceRepository, never()).deleteByBillingConfiguration(any());
        verify(billingRecurringConfigurationRepository, never()).deleteByBillingConfiguration(any());
        verify(billingScheduleRepository, never()).deleteByBillingConfiguration(any());
    }

    // =========================================================
    // F. Unreferenced draft configuration -> deletion still works
    // =========================================================

    @Test
    void deleteBillingConfiguration_unreferencedDraftConfiguration_stillDeletes() {
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(draftConfiguration));
        when(billingSnapshotRepository.existsByBillingConfigurationId(configurationId))
                .thenReturn(false);

        service.deleteBillingConfiguration(configurationId);

        verify(billingFixedPriceRepository, times(1)).deleteByBillingConfiguration(draftConfiguration);
        verify(billingRecurringConfigurationRepository, times(1)).deleteByBillingConfiguration(draftConfiguration);
        verify(billingScheduleRepository, times(1)).deleteByBillingConfiguration(draftConfiguration);
        verify(billingConfigurationRepository, times(1)).delete(draftConfiguration);
    }

    // A plan is deleted by deactivating it, so a configuration can still hold deactivated plans. They keep a non-null
    // foreign key to the configuration, so deleting the configuration has to clear them too - otherwise the delete
    // below fails on that foreign key.
    @Test
    void deleteBillingConfiguration_deactivatedMilestonePlans_areDeletedWithTheirEntries() {
        com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan deactivated =
                com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan.builder()
                        .milestonePlanId(UUID.randomUUID())
                        .billingConfiguration(draftConfiguration)
                        .isActive(false)
                        .build();
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(draftConfiguration));
        when(billingSnapshotRepository.existsByBillingConfigurationId(configurationId))
                .thenReturn(false);
        when(billingMilestonePlanRepository.findByBillingConfiguration(draftConfiguration))
                .thenReturn(List.of(deactivated));

        service.deleteBillingConfiguration(configurationId);

        verify(billingPaymentEntryRepository, times(1)).deleteByMilestonePlan(deactivated);
        verify(billingMilestonePlanRepository, times(1)).delete(deactivated);
        verify(billingConfigurationRepository, times(1)).delete(draftConfiguration);
    }

    @Test
    void deleteBillingConfiguration_notDraft_rejectsRegardlessOfSnapshotReference() {
        BillingConfiguration approvedConfiguration = BillingConfiguration.builder()
                .billingConfigurationId(configurationId)
                .approvalStatus(ApprovalStatus.APPROVED)
                .build();

        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(approvedConfiguration));

        assertThatThrownBy(() -> service.deleteBillingConfiguration(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Only draft billing configurations can be deleted.");

        verify(billingSnapshotRepository, never()).existsByBillingConfigurationId(any());
        verify(billingConfigurationRepository, never()).delete(any());
    }

    // =========================================================
    // APPROVE - occurrence reconciliation is atomic with approval
    // =========================================================

    private BillingConfiguration pendingConfiguration() {
        return BillingConfiguration.builder()
                .billingConfigurationId(configurationId)
                .approvalStatus(ApprovalStatus.PENDING_APPROVAL)
                .billingStatus(com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus.INACTIVE)
                .effectiveFrom(java.time.LocalDate.now().minusDays(1))
                .build();
    }

    private void stubApprovableConfiguration(BillingConfiguration configuration) {
        when(financialActionAuthorizer.requirePermission(FinancialAction.BILLING_CONFIGURATION_APPROVAL))
                .thenReturn(FINANCE_MANAGER);
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingConfigurationRepository.save(any(BillingConfiguration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void approve_pendingConfiguration_becomesApprovedActiveAndReconcilesThenPromotesOccurrences() {
        BillingConfiguration configuration = pendingConfiguration();
        stubApprovableConfiguration(configuration);

        service.approve(configurationId);

        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(configuration.getBillingStatus())
                .isEqualTo(com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus.ACTIVE);
        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(billingOccurrenceService);
        inOrder.verify(billingOccurrenceService).reconcileOccurrencesOnConfigurationUpdate(configurationId);
        inOrder.verify(billingOccurrenceService).promoteDueOccurrencesToTaxPending(configurationId);
    }

    @Test
    void approve_notPending_isRejectedWithoutTouchingOccurrences() {
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(draftConfiguration));

        assertThatThrownBy(() -> service.approve(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessage("Only configurations pending approval can be approved.");

        verifyNoInteractions(billingOccurrenceService);
    }

    // The reconciliation failure must propagate (rolling the approval back) instead of being
    // swallowed inside the transaction, which is what produced "marked as rollback-only".
    @Test
    void approve_occurrenceConstraintViolation_propagatesAsBusinessErrorInsteadOfBeingSwallowed() {
        stubApprovableConfiguration(pendingConfiguration());
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataIntegrityViolationException(
                        "could not execute statement",
                        new java.sql.SQLException("Duplicate entry for key 'uk_billing_schedule_period'")))
                .when(billingOccurrenceService).reconcileOccurrencesOnConfigurationUpdate(configurationId);

        assertThatThrownBy(() -> service.approve(configurationId))
                .isInstanceOf(GlobalExceptionHandler.DuplicateResourceException.class)
                .hasMessageContaining("could not be approved")
                .hasMessageContaining("uk_billing_schedule_period");

        verify(billingOccurrenceService, never()).promoteDueOccurrencesToTaxPending(any());
    }

    @Test
    void approve_unexpectedReconciliationFailure_propagatesWithRealCause() {
        stubApprovableConfiguration(pendingConfiguration());
        org.mockito.Mockito.doThrow(new IllegalStateException("query did not return a unique result"))
                .when(billingOccurrenceService).reconcileOccurrencesOnConfigurationUpdate(configurationId);

        assertThatThrownBy(() -> service.approve(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("billing occurrences could not be generated")
                .hasMessageContaining("query did not return a unique result");
    }

    @Test
    void approve_businessValidationFailureFromReconciliation_isPassedThroughUnchanged() {
        stubApprovableConfiguration(pendingConfiguration());
        org.mockito.Mockito.doThrow(new GlobalExceptionHandler.ValidationException(
                        "Billing date is required for all payment entries"))
                .when(billingOccurrenceService).reconcileOccurrencesOnConfigurationUpdate(configurationId);

        assertThatThrownBy(() -> service.approve(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessage("Billing date is required for all payment entries");
    }

    // =========================================================
    // APPROVE / REJECT - authorization and maker-checker
    // =========================================================

    @Test
    void approve_authorizedFinanceManager_recordsThemAsTheDecider() {
        BillingConfiguration configuration = pendingConfiguration();
        configuration.setSubmittedByUserId(7L);
        stubApprovableConfiguration(configuration);

        service.approve(configurationId);

        verify(financialActionAuthorizer).requireDifferentFromMaker(7L, FINANCE_MANAGER, "billing configuration");
        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(configuration.getApprovalDecidedByUserId()).isEqualTo(20L);
        assertThat(configuration.getApprovalDecidedBy()).isEqualTo("finance.manager@example.com");
    }

    @Test
    void approve_userWithoutTheConfiguredAuthority_isDeniedBeforeAnythingIsRead() {
        when(financialActionAuthorizer.requirePermission(FinancialAction.BILLING_CONFIGURATION_APPROVAL))
                .thenThrow(new AccessDeniedException("You are not authorized to approve or reject billing configurations."));

        assertThatThrownBy(() -> service.approve(configurationId))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("You are not authorized to approve or reject billing configurations.");

        verifyNoInteractions(billingConfigurationRepository, recordActionLockService, billingOccurrenceService);
    }

    @Test
    void approve_bySubmitter_isRejectedByMakerCheckerAndStaysPending() {
        BillingConfiguration configuration = pendingConfiguration();
        configuration.setSubmittedByUserId(FINANCE_MANAGER.userId());
        when(financialActionAuthorizer.requirePermission(FinancialAction.BILLING_CONFIGURATION_APPROVAL))
                .thenReturn(FINANCE_MANAGER);
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        org.mockito.Mockito.doThrow(new AccessDeniedException(
                        "You submitted this billing configuration for approval, so it must be approved by another authorized user."))
                .when(financialActionAuthorizer)
                .requireDifferentFromMaker(FINANCE_MANAGER.userId(), FINANCE_MANAGER, "billing configuration");

        assertThatThrownBy(() -> service.approve(configurationId))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("must be approved by another authorized user");

        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.PENDING_APPROVAL);
        assertThat(configuration.getApprovalDecidedByUserId()).isNull();
        verify(billingConfigurationRepository, never()).save(any());
        verifyNoInteractions(billingOccurrenceService);
    }

    @Test
    void reject_authorizedFinanceManager_rejectsManuallyWithReasonAndRecordsThem() {
        BillingConfiguration configuration = pendingConfiguration();
        configuration.setSubmittedByUserId(7L);
        stubApprovableConfiguration(configuration);

        service.reject(configurationId, new BillingConfigurationRejectRequestDto("Wrong rate"));

        verify(recordActionLockService).validateLockOwner(
                com.AccountReceivableManagement.entity_enums.common.LockResourceType.BILLING_CONFIGURATION, configurationId,
                com.AccountReceivableManagement.entity_enums.common.LockActionType.APPROVAL);
        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.REJECTED);
        assertThat(configuration.getRejectionReason()).isEqualTo("Wrong rate");
        assertThat(configuration.getApprovalDecidedByUserId()).isEqualTo(20L);
        verifyNoInteractions(billingOccurrenceService);
    }

    @Test
    void reject_userWithoutTheConfiguredAuthority_isDeniedAndNothingChanges() {
        when(financialActionAuthorizer.requirePermission(FinancialAction.BILLING_CONFIGURATION_APPROVAL))
                .thenThrow(new AccessDeniedException("You are not authorized to approve or reject billing configurations."));

        assertThatThrownBy(() -> service.reject(configurationId, new BillingConfigurationRejectRequestDto("Wrong rate")))
                .isInstanceOf(AccessDeniedException.class);

        verifyNoInteractions(billingConfigurationRepository, recordActionLockService, snapshotRepository);
    }

    @Test
    void deleteBillingConfiguration_nonexistentId_throwsResourceNotFoundException() {
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteBillingConfiguration(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ResourceNotFoundException.class);
    }

    // =========================================================
    // Client country is read from the Client entity
    // =========================================================

    @Test
    void getBillingConfiguration_clientCountryComesFromClient_notProjectPrimaryLocation() {
        draftConfiguration.setClient(Client.builder()
                .clientId(UUID.randomUUID())
                .clientName("Aditya Teja")
                .countryName("India")
                .countryCode("IN")
                .build());
        draftConfiguration.setProject(ProjectMasterReference.builder()
                .pmsProjectId(23L)
                .primaryLocation("Domestic")
                .build());
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(draftConfiguration));

        var response = service.getBillingConfiguration(configurationId);

        assertThat(response.getCountryName()).isEqualTo("India");
        assertThat(response.getCountryCode()).isEqualTo("IN");
    }

    @Test
    void getBillingConfiguration_clientCountryNull_isNullEvenWhenProjectHasLocation() {
        draftConfiguration.setClient(Client.builder()
                .clientId(UUID.randomUUID())
                .clientName("Aditya Teja")
                .build());
        draftConfiguration.setProject(ProjectMasterReference.builder()
                .pmsProjectId(23L)
                .primaryLocation("Domestic")
                .build());
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(draftConfiguration));

        var response = service.getBillingConfiguration(configurationId);

        assertThat(response.getCountryName()).isNull();
        assertThat(response.getCountryCode()).isNull();
    }

    // =========================================================
    // Pending approvals: Milestone Plan payment structure
    // =========================================================

    private BillingConfiguration pendingConfiguration(String billingTypeName) {
        BillingConfiguration configuration = BillingConfiguration.builder()
                .billingConfigurationId(UUID.randomUUID())
                .approvalStatus(ApprovalStatus.PENDING_APPROVAL)
                .billingType(BillingTypeMaster.builder().billingTypeName(billingTypeName).build())
                .build();
        when(billingConfigurationRepository.findByApprovalStatus(ApprovalStatus.PENDING_APPROVAL))
                .thenReturn(List.of(configuration));
        return configuration;
    }

    private BillingMilestonePlanResponseDto milestonePlan(PaymentStructure structure, BigDecimal... percentages) {
        List<BillingPaymentEntryResponseDto> entries = new java.util.ArrayList<>();
        for (int i = 0; i < percentages.length; i++) {
            entries.add(BillingPaymentEntryResponseDto.builder()
                    .sequence(i + 1)
                    .percentage(percentages[i])
                    .amount(new BigDecimal("95000.00").multiply(percentages[i]).divide(new BigDecimal("100")))
                    .billingDate(LocalDate.of(2026, 10, 12).plusDays(i))
                    .build());
        }
        return BillingMilestonePlanResponseDto.builder()
                .paymentStructure(structure)
                .totalContractValue(new BigDecimal("95000.00"))
                .entries(entries)
                .build();
    }

    @Test
    void getPendingApprovals_milestoneInstallmentsBeforeFirstApproval_exposesPaymentStructureAndEntries() {
        BillingConfiguration configuration = pendingConfiguration("Milestone Plan");
        when(billingMilestonePlanService.findActiveByBillingConfiguration(configuration))
                .thenReturn(Optional.of(milestonePlan(PaymentStructure.INSTALLMENTS,
                        new BigDecimal("40"), new BigDecimal("20"), new BigDecimal("40"))));

        var response = service.getPendingApprovals().get(0);

        assertThat(response.getPaymentStructure()).isEqualTo(PaymentStructure.INSTALLMENTS);
        assertThat(response.getMilestonePlanDetails().getEntries())
                .extracting(BillingPaymentEntryResponseDto::getPercentage)
                .containsExactly(new BigDecimal("40"), new BigDecimal("20"), new BigDecimal("40"));
        // Occurrences are only generated on approval
        assertThat(response.getMilestoneSchedules()).isEmpty();
    }

    @Test
    void getPendingApprovals_milestoneFullPayment_isNotReportedAsInstallments() {
        BillingConfiguration configuration = pendingConfiguration("Milestone Plan");
        when(billingMilestonePlanService.findActiveByBillingConfiguration(configuration))
                .thenReturn(Optional.of(milestonePlan(PaymentStructure.FULL_PAYMENT, new BigDecimal("100"))));

        var response = service.getPendingApprovals().get(0);

        assertThat(response.getPaymentStructure()).isEqualTo(PaymentStructure.FULL_PAYMENT);
        assertThat(response.getMilestonePlanDetails().getEntries()).hasSize(1);
    }

    @Test
    void getPendingApprovals_recurring_hasNoMilestonePaymentStructure() {
        pendingConfiguration("Recurring");

        var response = service.getPendingApprovals().get(0);

        assertThat(response.getPaymentStructure()).isNull();
        assertThat(response.getMilestonePlanDetails()).isNull();
        verifyNoInteractions(billingMilestonePlanService);
    }

    @Test
    void getPendingApprovals_timesheetBased_hasNoMilestonePaymentStructure() {
        pendingConfiguration("Timesheet Based");

        var response = service.getPendingApprovals().get(0);

        assertThat(response.getPaymentStructure()).isNull();
        assertThat(response.getMilestonePlanDetails()).isNull();
        verifyNoInteractions(billingMilestonePlanService);
    }

    // =========================================================
    // Deactivation: a configuration the client has been invoiced from is closed
    // =========================================================

    /** APPROVED + ACTIVE, the only state manual deactivation is offered from. */
    private BillingConfiguration activeConfiguration() {
        return BillingConfiguration.builder()
                .billingConfigurationId(configurationId)
                .approvalStatus(ApprovalStatus.APPROVED)
                .billingStatus(com.AccountReceivableManagement.entity_enums
                        .projectbilling_config.BillingConfigurationStatus.ACTIVE)
                .build();
    }

    @Test
    void deactivate_invoiceFromAnOccurrenceAlreadySentToTheClient_isRefused() {
        BillingConfiguration configuration = activeConfiguration();
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(configuration));
        when(invoiceRepository.findConfigurationIdsWithInvoiceFromOccurrences(
                List.of(configurationId),
                java.util.EnumSet.of(com.AccountReceivableManagement.entity_enums
                        .invoice_generation.InvoiceStatus.SENT)))
                .thenReturn(List.of(configurationId));

        assertThatThrownBy(() -> service.deactivateBillingConfiguration(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("already been sent to the client");

        assertThat(configuration.getBillingStatus()).isEqualTo(
                com.AccountReceivableManagement.entity_enums
                        .projectbilling_config.BillingConfigurationStatus.ACTIVE);
        verify(billingConfigurationRepository, never()).save(any());
        verify(billingScheduleRepository, never()).save(any());
    }

    /**
     * Time &amp; Material invoices hang off a Billing Snapshot, not an occurrence,
     * so they reach the configuration by the other path - and have to block it
     * just the same.
     */
    @Test
    void deactivate_invoiceFromATimeAndMaterialSnapshotAlreadySent_isRefused() {
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(activeConfiguration()));
        when(invoiceRepository.findConfigurationIdsWithInvoiceFromOccurrences(
                List.of(configurationId),
                java.util.EnumSet.of(com.AccountReceivableManagement.entity_enums
                        .invoice_generation.InvoiceStatus.SENT)))
                .thenReturn(List.of());
        when(invoiceRepository.findConfigurationIdsWithInvoiceFromSnapshots(
                List.of(configurationId),
                java.util.EnumSet.of(com.AccountReceivableManagement.entity_enums
                        .invoice_generation.InvoiceStatus.SENT)))
                .thenReturn(List.of(configurationId));

        assertThatThrownBy(() -> service.deactivateBillingConfiguration(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("already been sent to the client");

        verify(billingConfigurationRepository, never()).save(any());
    }

    // SUBMIT / APPROVE - billing terms must exist (no silent zero-occurrence approval)
    // =========================================================

    private BillingConfiguration configurationOfType(String billingTypeName, ApprovalStatus status) {
        return BillingConfiguration.builder()
                .billingConfigurationId(configurationId)
                .billingType(BillingTypeMaster.builder().billingTypeId(UUID.randomUUID())
                        .billingTypeName(billingTypeName).build())
                .approvalStatus(status)
                .billingStatus(com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingConfigurationStatus.INACTIVE)
                .effectiveFrom(LocalDate.now().minusDays(1))
                .effectiveTo(LocalDate.now().plusMonths(6))
                .taxRegion(TELANGANA)
                .build();
    }

    private static final com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster TELANGANA =
            com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster.builder()
                    .taxRegionId(UUID.randomUUID()).taxRegionCode("IN-TS").taxRegionName("Telangana")
                    .taxRegime("GST").isActive(true).build();

    // =========================================================
    // TAX REGION - defaulted, not chosen
    // =========================================================

    @Test
    void submitForApproval_withoutTaxRegion_getsTheConfiguredDefault() {
        BillingConfiguration configuration = configurationOfType("Recurring", ApprovalStatus.DRAFT);
        configuration.setTaxRegion(null);
        service.setDefaultTaxRegionCode("IN-TS");
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(true);
        when(taxRegionRepository.findByTaxRegionCodeIgnoreCase("IN-TS")).thenReturn(Optional.of(TELANGANA));
        when(billingConfigurationRepository.save(any(BillingConfiguration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.submitForApproval(configurationId);

        assertThat(configuration.getTaxRegion()).isSameAs(TELANGANA);
        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.PENDING_APPROVAL);
    }

    @Test
    void submitForApproval_withoutTaxRegionAndWithoutDefault_isRefused() {
        BillingConfiguration configuration = configurationOfType("Recurring", ApprovalStatus.DRAFT);
        configuration.setTaxRegion(null);
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(true);

        assertThatThrownBy(() -> service.submitForApproval(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("Tax Region is required")
                .hasMessageContaining("no default tax region is configured");

        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.DRAFT);
        verify(billingConfigurationRepository, never()).save(any());
    }

    @Test
    void submitForApproval_defaultTaxRegionInactive_isRefusedNamingIt() {
        BillingConfiguration configuration = configurationOfType("Recurring", ApprovalStatus.DRAFT);
        configuration.setTaxRegion(null);
        service.setDefaultTaxRegionCode("IN-TS");
        com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster inactive =
                com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster.builder()
                        .taxRegionId(UUID.randomUUID()).taxRegionCode("IN-TS").isActive(false).build();
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(true);
        when(taxRegionRepository.findByTaxRegionCodeIgnoreCase("IN-TS")).thenReturn(Optional.of(inactive));

        assertThatThrownBy(() -> service.submitForApproval(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("default tax region IN-TS does not exist or is inactive");
    }

    @Test
    void submitForApproval_keepsAnExplicitlyChosenTaxRegion() {
        BillingConfiguration configuration = configurationOfType("Recurring", ApprovalStatus.DRAFT);
        service.setDefaultTaxRegionCode("IN-29");
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(true);
        when(billingConfigurationRepository.save(any(BillingConfiguration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service.submitForApproval(configurationId);

        assertThat(configuration.getTaxRegion()).isSameAs(TELANGANA);
        verify(taxRegionRepository, never()).findByTaxRegionCodeIgnoreCase(any());
    }

    @Test
    void submitForApproval_recurringWithoutRecurringTerm_isRefusedAndStaysDraft() {
        BillingConfiguration configuration = configurationOfType("Recurring", ApprovalStatus.DRAFT);
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(false);

        assertThatThrownBy(() -> service.submitForApproval(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("cannot be submitted for approval")
                .hasMessageContaining("recurring details");

        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.DRAFT);
        verify(billingConfigurationRepository, never()).save(any());
    }

    @Test
    void submitForApproval_recurringWithTerm_goesPendingAndRecordsTheSubmitterAsMaker() throws Exception {
        BillingConfiguration configuration = configurationOfType("Recurring", ApprovalStatus.DRAFT);
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(true);
        when(billingConfigurationRepository.save(any(BillingConfiguration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        try (AutoCloseable ignored = com.AccountReceivableManagement.security.ActorContextTestSupport.actingAs(7L)) {
            service.submitForApproval(configurationId);
        }

        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.PENDING_APPROVAL);
        assertThat(configuration.getSubmittedByUserId()).isEqualTo(7L);
    }

    @Test
    void submitForApproval_fixedPriceWithoutFixedPriceDetails_isRefused() {
        BillingConfiguration configuration = configurationOfType("Fixed Price", ApprovalStatus.DRAFT);
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingFixedPriceRepository.findByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.submitForApproval(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("fixed price details");

        verify(billingConfigurationRepository, never()).save(any());
    }

    /**
     * An invoice that exists but has not been delivered - GENERATED, awaiting
     * approval, REJECTED, READY_TO_SEND - is not a reason to freeze the
     * configuration: the queries ask for SENT only, so no id comes back and the
     * deactivation goes through as before.
     */
    @Test
    void deactivate_noInvoiceSentToTheClient_stillDeactivates() {
        BillingConfiguration configuration = activeConfiguration();
        when(billingConfigurationRepository.findById(configurationId))
                .thenReturn(Optional.of(configuration));
        when(invoiceRepository.findConfigurationIdsWithInvoiceFromOccurrences(
                any(), any()))
                .thenReturn(List.of());
        when(invoiceRepository.findConfigurationIdsWithInvoiceFromSnapshots(
                any(), any()))
                .thenReturn(List.of());
        when(billingScheduleRepository
                .findByBillingConfigurationAndIsActiveTrueOrderByPeriodNumberAsc(configuration))
                .thenReturn(List.of());

        service.deactivateBillingConfiguration(configurationId);

        assertThat(configuration.getBillingStatus()).isEqualTo(
                com.AccountReceivableManagement.entity_enums
                        .projectbilling_config.BillingConfigurationStatus.INACTIVE);
        assertThat(configuration.getManuallyDeactivated()).isTrue();
        verify(billingConfigurationRepository, times(1)).save(configuration);
    }

    /**
     * The overview marks the rows whose Deactivate action is closed, so the
     * table can disable it instead of offering a call that would be refused.
     */
    @Test
    void overview_marksTheRowsAnInvoiceHasAlreadyBeenSentFrom() {
        UUID invoicedId = UUID.randomUUID();
        UUID untouchedId = UUID.randomUUID();
        var invoicedRow = com.AccountReceivableManagement.dto.projectbilling_config
                .BillingConfigurationSummaryDto.builder()
                .billingConfigurationId(invoicedId)
                .build();
        var untouchedRow = com.AccountReceivableManagement.dto.projectbilling_config
                .BillingConfigurationSummaryDto.builder()
                .billingConfigurationId(untouchedId)
                .build();
        when(billingConfigurationOverviewQueryRepository.findOverviewPage(any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        List.of(invoicedRow, untouchedRow)));
        when(invoiceRepository.findConfigurationIdsWithInvoiceFromOccurrences(any(), any()))
                .thenReturn(List.of(invoicedId));
        when(invoiceRepository.findConfigurationIdsWithInvoiceFromSnapshots(any(), any()))
                .thenReturn(List.of());

        var page = service.getBillingConfigurationOverview(
                com.AccountReceivableManagement.dto.projectbilling_config
                        .BillingConfigurationOverviewFilter.builder().build(), 0, 10);

        assertThat(page.getContent())
                .extracting(com.AccountReceivableManagement.dto.projectbilling_config
                        .BillingConfigurationSummaryDto::getInvoiceSentToClient)
                .containsExactly(true, false);
    }

    @Test
    void submitForApproval_milestonePlanWithoutPaymentEntries_isRefused() {
        BillingConfiguration configuration = configurationOfType("Milestone Plan", ApprovalStatus.DRAFT);
        com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan plan =
                com.AccountReceivableManagement.entity.projectbilling_config.BillingMilestonePlan.builder()
                        .milestonePlanId(UUID.randomUUID()).billingConfiguration(configuration).isActive(true).build();
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingMilestonePlanRepository.findByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(Optional.of(plan));
        when(billingPaymentEntryRepository.findByMilestonePlanAndIsActiveTrueOrderBySequenceAsc(plan))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.submitForApproval(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("at least one payment entry");

        verify(billingConfigurationRepository, never()).save(any());
    }

    @Test
    void approve_recurringWithoutRecurringTerm_isRefusedWithoutGeneratingOrApproving() {
        BillingConfiguration configuration = configurationOfType("Recurring", ApprovalStatus.PENDING_APPROVAL);
        when(financialActionAuthorizer.requirePermission(FinancialAction.BILLING_CONFIGURATION_APPROVAL))
                .thenReturn(FINANCE_MANAGER);
        when(billingConfigurationRepository.findById(configurationId)).thenReturn(Optional.of(configuration));
        when(billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(false);

        assertThatThrownBy(() -> service.approve(configurationId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("cannot be approved")
                .hasMessageContaining("recurring details");

        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.PENDING_APPROVAL);
        verify(billingConfigurationRepository, never()).save(any());
        verifyNoInteractions(billingOccurrenceService);
    }

    @Test
    void approve_recurringWithTerm_isApprovedAndGeneratesOccurrences() {
        BillingConfiguration configuration = configurationOfType("Recurring", ApprovalStatus.PENDING_APPROVAL);
        stubApprovableConfiguration(configuration);
        when(billingRecurringConfigurationRepository.existsByBillingConfigurationAndIsActiveTrue(configuration))
                .thenReturn(true);

        service.approve(configurationId);

        assertThat(configuration.getApprovalStatus()).isEqualTo(ApprovalStatus.APPROVED);
        verify(billingOccurrenceService).reconcileOccurrencesOnConfigurationUpdate(configurationId);
    }
}