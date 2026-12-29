package com.AccountReceivableManagement.service_interface.projectbilling_config;

import com.AccountReceivableManagement.dto.projectbilling_config.*;

import java.util.List;
import java.util.UUID;

public interface BillingConfigurationService {


    BillingConfigurationResponseDto create(BillingConfigurationRequestDto requestDto);

    BillingConfigurationResponseDto getApprovedByProjectId(Long projectId);

    BillingConfigurationResponseDto approve(UUID billingConfigurationId);

    List<ClientResponseDto> getClients();

    List<ProjectResponseDto> getProjects(UUID clientId);

    BillingConfigurationResponseDto getBillingConfiguration(UUID id);

    List<BillingConfigurationResponseDto> getAllBillingConfigurations();

    /**
     * One page of the Project Billing Setup overview list, filtered and sorted
     * server-side. Rows are the lightweight {@link BillingConfigurationSummaryDto},
     * not the full configuration.
     */
    com.AccountReceivableManagement.dto.centralizeddto.PagedResponse<BillingConfigurationSummaryDto>
    getBillingConfigurationOverview(
            BillingConfigurationOverviewFilter filter,
            int page,
            int size);

    /** The overview's KPI counts and filter options, across every configuration. */
    BillingConfigurationOverviewStatsDto getBillingConfigurationOverviewStats();

    BillingConfigurationResponseDto updateBillingConfiguration(
            UUID billingConfigurationId,
            BillingConfigurationRequestDto request);

    void deactivateBillingConfiguration(
            UUID billingConfigurationId);

    BillingConfigurationResponseDto reject(UUID billingConfigurationId, BillingConfigurationRejectRequestDto request);


    void deleteBillingConfiguration(UUID billingConfigurationId);

    BillingConfigurationDraftResponseDto createDraft(
            BillingConfigurationDraftRequestDto request);

    BillingConfigurationDraftResponseDto saveDraft(
            UUID billingConfigurationId,
            BillingConfigurationDraftRequestDto request);

    BillingConfigurationResponseDto submitForApproval(UUID id);

    List<BillingConfigurationResponseDto> getPendingApprovals();

    List<ProjectResponseDto> getAvailableProjectsForNewConfiguration(UUID clientId);

    List<BillingPeriodDto> previewSchedule(BillingSchedulePreviewRequest request);

}
