package com.AccountReceivableManagement.service_Imple.tax_calculation;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.tax_calculation.TaxCalculationResponseDto;
import com.AccountReceivableManagement.entity.billing_data_acquisition.BillingSnapshot;
import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.CurrencyMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxConfigurationComponent;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxRegionMaster;
import com.AccountReceivableManagement.entity.projectbilling_config.TaxTypeMaster;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import com.AccountReceivableManagement.entity.tax_compliance.CompanyGstRegistration;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxApplicabilityType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstSupplyCategory;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstTreatment;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.TaxConfigurationRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.TaxRegionMasterRepository;
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import com.AccountReceivableManagement.repo.tax_calculation.TaxPipelineQueryRepository;
import com.AccountReceivableManagement.service_Imple.projectbilling_config.BillingOccurrenceServiceImpl;
import com.AccountReceivableManagement.service_Imple.tax_compliance.GstDetermination;
import com.AccountReceivableManagement.service_Imple.tax_compliance.GstDeterminationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The tax engine's GST hook on the snapshot (T&M) path: a GST configuration is always taxed from the GST
 * determination (state-level place of supply, SAC rates, LUT) on the supply date; without GST context it is refused,
 * never taxed from the country-level jurisdiction comparison.
 */
class TaxCalculationGstDeterminationTest {

    private final UUID snapshotId = UUID.randomUUID();
    private final UUID clientId = UUID.randomUUID();
    private final UUID taxRegionId = UUID.randomUUID();
    private final LocalDate periodStart = LocalDate.of(2026, 7, 1);

    private TaxCalculationServiceImpl service;
    private GstDeterminationService determination;
    private TaxCalculationRepository calculations;

    @BeforeEach
    void setUp() {
        calculations = mock(TaxCalculationRepository.class);
        BillingSnapshotRepository snapshots = mock(BillingSnapshotRepository.class);
        TaxConfigurationRepository configurations = mock(TaxConfigurationRepository.class);
        BillingConfigurationRepository billingConfigurations = mock(BillingConfigurationRepository.class);
        service = new TaxCalculationServiceImpl(calculations, snapshots, mock(BillingScheduleRepository.class),
                configurations, mock(TaxRegionMasterRepository.class), billingConfigurations,
                mock(BillingOccurrenceServiceImpl.class), mock(TaxPipelineQueryRepository.class),
                new TaxPipelineAssembler());
        determination = mock(GstDeterminationService.class);
        service.setGstDeterminationService(determination, new TaxComplianceProperties());

        BillingSnapshot snapshot = BillingSnapshot.builder().id(snapshotId).snapshotNumber("BS-1").clientId(clientId)
                .taxRegionId(taxRegionId).taxRegionCode("IN").sourceTaxJurisdictionCode("IN")
                .destinationTaxJurisdictionCode("IN").billingPeriodStart(periodStart)
                .billingPeriodEnd(periodStart.plusMonths(1).minusDays(1)).status(BillingSnapshotStatus.READY_FOR_TAX)
                .subtotal(new BigDecimal("100000")).expenseAmount(BigDecimal.ZERO).totalAmount(new BigDecimal("100000"))
                .build();
        TaxConfiguration configuration = TaxConfiguration.builder().taxConfigurationId(UUID.randomUUID())
                .taxRegime("GST").effectiveFrom(LocalDate.of(2026, 4, 1)).isActive(true).components(new ArrayList<>())
                .build();
        configuration.getComponents().add(component(configuration, "CGST", "9", TaxApplicabilityType.SAME_JURISDICTION));
        configuration.getComponents().add(component(configuration, "SGST", "9", TaxApplicabilityType.SAME_JURISDICTION));
        configuration.getComponents().add(component(configuration, "IGST", "18", TaxApplicabilityType.DIFFERENT_JURISDICTION));

        when(snapshots.findById(snapshotId)).thenReturn(Optional.of(snapshot));
        when(snapshots.save(any(BillingSnapshot.class))).thenAnswer(i -> i.getArgument(0));
        when(calculations.existsByBillingSnapshotId(snapshotId)).thenReturn(false);
        when(calculations.save(any(TaxCalculation.class))).thenAnswer(i -> i.getArgument(0));
        when(configurations.findApplicableConfigurations(taxRegionId, periodStart)).thenReturn(List.of(configuration));
        when(billingConfigurations.findById(any())).thenReturn(Optional.of(BillingConfiguration.builder()
                .billingConfigurationId(UUID.randomUUID())
                .project(ProjectMasterReference.builder().projectName("P").build())
                .client(Client.builder().clientName("C").build())
                .currency(CurrencyMaster.builder().currencyCode("INR").build())
                .taxRegion(TaxRegionMaster.builder().taxRegionName("India").taxRegionCode("IN").build())
                .build()));
    }

    private static TaxConfigurationComponent component(TaxConfiguration c, String code, String rate,
                                                       TaxApplicabilityType type) {
        return TaxConfigurationComponent.builder().taxConfiguration(c).taxConfigurationComponentId(UUID.randomUUID())
                .taxType(TaxTypeMaster.builder().taxTypeId(UUID.randomUUID()).taxTypeCode(code).taxTypeName(code).build())
                .taxRate(new BigDecimal(rate)).applicabilityType(type).isActive(true).build();
    }

    private GstDetermination determined(GstTreatment treatment, String cgst, String sgst, String igst) {
        return new GstDetermination(LocalDate.now(), CompanyGstRegistration.builder().build(),
                CustomerTaxProfile.builder().build(), treatment, GstSupplyCategory.B2B, "27", "Maharashtra", "998314",
                null, null, new BigDecimal(cgst), new BigDecimal(sgst), new BigDecimal(igst), BigDecimal.ZERO, List.of());
    }

    @Test
    void withoutGstContext_isRefused_insteadOfFallingBackToTheCountryLevelComparison() {
        when(determination.determineForSupply(any(), any(), any(), any())).thenThrow(
                new GlobalExceptionHandler.ValidationException("GST cannot be determined: no approved, active default "
                        + "company GST registration is in force on the supply date 2026-07-31."));
        assertThatThrownBy(() -> service.calculateTax(snapshotId))
                .isInstanceOf(GlobalExceptionHandler.ValidationException.class)
                .hasMessageContaining("default company GST registration");
        verify(calculations, never()).save(any());
    }

    @Test
    void theSupplyDateIsTheEndOfTheBillingPeriod_notToday() {
        when(determination.determineForSupply(any(), any(), any(), any()))
                .thenReturn(determined(GstTreatment.INTRA_STATE, "9", "9", "0"));
        TaxCalculationResponseDto r = service.calculateTax(snapshotId);
        assertThat(r.getComponents()).extracting("taxTypeCode").containsExactlyInAnyOrder("CGST", "SGST");
        verify(determination).determineForSupply(eq(clientId), eq(LocalDate.of(2026, 7, 31)), any(), any());
    }

    @Test
    void interStateCustomer_isTaxedIgstThoughBothPartiesAreInIndia() {
        when(determination.determineForSupply(any(), any(), any(), any()))
                .thenReturn((determined(GstTreatment.INTER_STATE, "0", "0", "18")));
        TaxCalculationResponseDto r = service.calculateTax(snapshotId);
        assertThat(r.getComponents()).extracting("taxTypeCode").containsExactly("IGST");
        assertThat(r.getTotalTaxAmount()).isEqualByComparingTo("18000");
        assertThat(r.getGrandTotal()).isEqualByComparingTo("118000");
    }

    @Test
    void exportUnderLut_isZeroRatedWithAnIgstComponentAtZero() {
        when(determination.determineForSupply(any(), any(), any(), any()))
                .thenReturn((determined(GstTreatment.EXPORT_UNDER_LUT, "0", "0", "0")));
        TaxCalculationResponseDto r = service.calculateTax(snapshotId);
        assertThat(r.getComponents()).extracting("taxTypeCode").containsExactly("IGST");
        assertThat(r.getTotalTaxAmount()).isEqualByComparingTo("0");
        assertThat(r.getGrandTotal()).isEqualByComparingTo("100000");
    }
}
