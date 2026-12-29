package com.AccountReceivableManagement.service_Imple.tax_calculation;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.recovery.RecoveryResultDto;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingConfiguration;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingSchedule;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculation;
import com.AccountReceivableManagement.entity.tax_calculation.TaxCalculationComponent;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingPeriodStatus;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.repo.invoice_generation.InvoiceRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingScheduleRepository;
import com.AccountReceivableManagement.repo.tax_calculation.TaxCalculationRepository;
import com.AccountReceivableManagement.security.Actor;
import com.AccountReceivableManagement.security.FinancialAction;
import com.AccountReceivableManagement.security.FinancialActionAuthorizer;
import com.AccountReceivableManagement.service_Imple.tax_compliance.GstDetermination;
import com.AccountReceivableManagement.service_Imple.tax_compliance.GstDeterminationService;
import com.AccountReceivableManagement.service_interface.tax_calculation.TaxCalculationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * BD-07 recovery: an occurrence whose tax calculation no longer matches its
 * context is refused at invoicing or taxed wrongly, and this lets an
 * authorized operator recalculate its tax - and only in these situations:
 * <ul>
 *   <li>the configuration's currency or tax region changed after the
 *       calculation (a re-approved edit, G-12);</li>
 *   <li>the calculation's GST treatment (CGST + SGST versus IGST) differs
 *       from the treatment the GST place of supply now requires on the
 *       occurrence's supply date - e.g. a calculation saved as IGST before
 *       the company GST registration or customer tax profile was corrected.</li>
 * </ul>
 * Never for an invoiced occurrence, never for a calculation that still
 * matches (nothing to correct). The old calculation is superseded, not
 * deleted - with who, when and why - and the new one goes through the normal
 * tax path with every existing check (approval, billing-type rules, GST
 * determination). Everything happens in one transaction under a row lock on
 * the occurrence, so a failure changes nothing and a repeated or concurrent
 * request finds the corrected calculation and is refused. Requires
 * OPERATIONS_RECOVERY and a reason.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaxRecalculationRecoveryService {

    static final String RECORD_TYPE = "BILLING_OCCURRENCE";

    private final BillingScheduleRepository billingScheduleRepository;
    private final TaxCalculationRepository taxCalculationRepository;
    private final InvoiceRepository invoiceRepository;
    private final TaxCalculationService taxCalculationService;
    private final FinancialActionAuthorizer authorizer;
    private final PlatformTransactionManager transactionManager;
    private final GstDeterminationService gstDeterminationService;
    private final TaxComplianceProperties taxComplianceProperties;

    public RecoveryResultDto recalculateStaleTax(UUID occurrenceId, String reason) {
        Actor actor = authorizer.requirePermission(FinancialAction.OPERATIONS_RECOVERY);
        if (reason == null || reason.isBlank()) {
            throw new GlobalExceptionHandler.ValidationException("A reason is required for a recovery action.");
        }
        String why = reason.trim().length() > 500 ? reason.trim().substring(0, 500) : reason.trim();

        return new TransactionTemplate(transactionManager).execute(status -> {
            // Row lock: concurrent recoveries of one occurrence are serialized; the second sees the first's result.
            BillingSchedule occurrence = billingScheduleRepository.findByIdForUpdate(occurrenceId)
                    .orElseThrow(() -> new GlobalExceptionHandler.ResourceNotFoundException(
                            "Billing occurrence could not be found."));
            if (invoiceRepository.existsByBillingScheduleId(occurrenceId)) {
                return rejected(occurrenceId, occurrence, "The occurrence is already invoiced; its tax is final. "
                        + "Use the invoice correction process instead.");
            }
            TaxCalculation current = taxCalculationRepository.findByBillingScheduleId(occurrenceId).orElse(null);
            if (current == null || occurrence.getPeriodStatus() != BillingPeriodStatus.TAX_CALCULATED) {
                return rejected(occurrenceId, occurrence, "The occurrence has no completed tax calculation to correct.");
            }
            String mismatch = contextMismatch(current, occurrence.getBillingConfiguration());
            if (mismatch == null) {
                // Throws (rolling back, changing nothing) when the GST context itself is missing or not in force.
                mismatch = gstTreatmentMismatch(current, occurrence);
            }
            if (mismatch == null) {
                return rejected(occurrenceId, occurrence, "The tax calculation matches the configuration's currency "
                        + "and tax region, and its GST treatment matches the place of supply; nothing to recalculate.");
            }

            current.setSupersededAt(LocalDateTime.now());
            current.setSupersededBillingScheduleId(occurrenceId);
            current.setBillingScheduleId(null);
            current.setSupersededBy(actor.label());
            current.setSupersededByUserId(actor.userId());
            current.setSupersededReason(why);
            taxCalculationRepository.saveAndFlush(current);

            occurrence.setPeriodStatus(BillingPeriodStatus.TAX_PENDING);
            occurrence.setTaxStatus(BillingPeriodStatus.TAX_PENDING);
            billingScheduleRepository.saveAndFlush(occurrence);

            // The normal path with all its checks; a failure rolls everything back.
            var recalculated = taxCalculationService.calculateTaxForSchedule(occurrenceId);
            log.warn("[TaxRecalculated] occurrence={} superseded={} new={} cause={} reason={} by={}", occurrenceId,
                    current.getTaxCalculationId(), recalculated.getTaxCalculationId(), mismatch, why, actor.label());
            return RecoveryResultDto.builder()
                    .recordId(occurrenceId)
                    .recordType(RECORD_TYPE)
                    .accepted(true)
                    .state(BillingPeriodStatus.TAX_CALCULATED.name())
                    .message("Tax recalculated (" + mismatch + "); previous calculation "
                            + current.getTaxCalculationId() + " kept as superseded. New calculation "
                            + recalculated.getTaxCalculationId() + ".")
                    .build();
        });
    }

    /** What changed since the calculation, or null if it still matches. */
    static String contextMismatch(TaxCalculation calculation, BillingConfiguration configuration) {
        if (configuration == null) {
            return null;
        }
        UUID regionNow = configuration.getTaxRegion() != null ? configuration.getTaxRegion().getTaxRegionId() : null;
        if (calculation.getTaxRegionId() != null && regionNow != null
                && !Objects.equals(calculation.getTaxRegionId(), regionNow)) {
            return "tax region changed";
        }
        String currencyNow = configuration.getCurrency() != null ? configuration.getCurrency().getCurrencyCode() : null;
        if (calculation.getCurrencyCode() != null && currencyNow != null
                && !calculation.getCurrencyCode().equalsIgnoreCase(currencyNow)) {
            return "currency changed";
        }
        return null;
    }

    /**
     * The GST treatment change, or null when the calculation holds no GST component (not a GST calculation) or its
     * GST components are those the place of supply requires on the supply date: CGST + SGST for an intra-state supply,
     * IGST otherwise (inter-state, export, SEZ - zero-rated under an LUT still records IGST at 0%). The determination is
     * the same one the calculation uses, on the same date; it throws when the GST context is missing.
     */
    String gstTreatmentMismatch(TaxCalculation calculation, BillingSchedule occurrence) {
        Set<String> saved = gstTypesOf(calculation.getComponents());
        if (saved.isEmpty()) {
            return null;
        }
        BillingConfiguration configuration = occurrence.getBillingConfiguration();
        UUID clientId = configuration != null && configuration.getClient() != null
                ? configuration.getClient().getClientId() : null;
        GstDetermination determination = gstDeterminationService.determineForSupply(clientId,
                TaxCalculationServiceImpl.supplyDate(occurrence),
                configuration != null ? configuration.getSacCode() : null, null);
        Set<String> required = requiredGstTypes(determination);
        if (saved.equals(required)) {
            return null;
        }
        return "GST treatment changed: the calculation has " + String.join(" + ", saved)
                + " but the place of supply requires " + String.join(" + ", required) + " ("
                + determination.treatment() + ", supplier state " + determination.registration().getStateCode()
                + ", place of supply " + determination.placeOfSupplyStateCode() + ", supply date "
                + determination.date() + ")";
    }

    private Set<String> requiredGstTypes(GstDetermination determination) {
        return determination.treatment().intraState()
                ? new TreeSet<>(List.of(code(taxComplianceProperties.getCgstTaxTypeCode()),
                code(taxComplianceProperties.getSgstTaxTypeCode())))
                : new TreeSet<>(List.of(code(taxComplianceProperties.getIgstTaxTypeCode())));
    }

    /** The CGST / SGST / IGST tax types among the calculated components (cess is not a treatment marker). */
    private Set<String> gstTypesOf(List<TaxCalculationComponent> components) {
        Set<String> gst = Set.of(code(taxComplianceProperties.getCgstTaxTypeCode()),
                code(taxComplianceProperties.getSgstTaxTypeCode()),
                code(taxComplianceProperties.getIgstTaxTypeCode()));
        return components == null ? new TreeSet<>() : components.stream()
                .map(TaxCalculationComponent::getTaxTypeCode)
                .filter(Objects::nonNull)
                .map(TaxRecalculationRecoveryService::code)
                .filter(gst::contains)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static String code(String value) {
        return value.trim().toUpperCase();
    }

    private static RecoveryResultDto rejected(UUID occurrenceId, BillingSchedule occurrence, String message) {
        return RecoveryResultDto.builder()
                .recordId(occurrenceId)
                .recordType(RECORD_TYPE)
                .accepted(false)
                .state(occurrence.getPeriodStatus() != null ? occurrence.getPeriodStatus().name() : null)
                .message(message)
                .build();
    }
}
