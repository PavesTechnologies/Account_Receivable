package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.dto.tax_compliance.TaxComplianceDtos;
import com.AccountReceivableManagement.entity.tax_compliance.CompanyGstRegistration;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import com.AccountReceivableManagement.entity.tax_compliance.GstRateConfiguration;
import com.AccountReceivableManagement.entity.tax_compliance.LutRegistration;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstRegistrationType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstSupplyCategory;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstTreatment;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * GST determination (Level 3): place of supply, treatment, SAC and effective-dated rates of a supply to a customer.
 * <p>
 * Rules (IGST Act s.12(2) for services, and s.16 for zero-rated supplies):
 * <ul>
 *   <li>Supplier = the company's APPROVED default GST registration in force; recipient = the customer's APPROVED tax
 *       profile in force. When either is missing the determination is <em>not available</em> (empty) and callers keep
 *       their existing behaviour - nothing is assumed.</li>
 *   <li>Overseas customer: export of services, place of supply "96 - Other Countries". SEZ customer: always an
 *       inter-state supply, place of supply = SEZ state. Either is zero-rated without IGST only under an LUT that is
 *       approved, verified and valid on the date (EXPORT/SEZ_UNDER_LUT); otherwise IGST is charged
 *       (EXPORT/SEZ_WITH_IGST). An LUT is never applied to a domestic supply.</li>
 *   <li>Domestic: place of supply = customer state; same state as the supplier registration -> INTRA_STATE
 *       (CGST + SGST), different -> INTER_STATE (IGST).</li>
 *   <li>The profile says GST does not apply -> NON_TAXABLE (all rates zero, reported as nil/exempt).</li>
 *   <li>SAC: request, else customer profile default, else registration default. Its APPROVED rate in force on the
 *       date is required; rates are never hardcoded.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GstDeterminationService {

    static final String FOREIGN_PLACE_OF_SUPPLY = "96";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final TaxComplianceConfigurationService configuration;
    private final TaxComplianceProperties properties;

    /**
     * Determination for a customer on a date, or empty when GST context (approved supplier registration and customer
     * profile) is not configured. Throws when the context exists but is incomplete (no SAC, no rate).
     */
    @Transactional(readOnly = true)
    public Optional<GstDetermination> determine(UUID clientId, LocalDate date, String sacCode,
                                                BigDecimal invoiceValueForClassification) {
        Optional<CompanyGstRegistration> registration = configuration.defaultRegistrationOn(date);
        Optional<CustomerTaxProfile> profile = configuration.profileOn(clientId, date);
        if (registration.isEmpty() || profile.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(determine(registration.get(), profile.get(), date, sacCode, invoiceValueForClassification));
    }

    /**
     * Determination for a GST supply, which must not be taxed without it: the approved default company registration
     * and the customer's approved tax profile must both be in force on the supply date. Never empty - a missing or
     * out-of-date record is refused with a message that names it, so no intra/inter-state split is ever guessed.
     */
    @Transactional(readOnly = true)
    public GstDetermination determineForSupply(UUID clientId, LocalDate supplyDate, String sacCode,
                                               BigDecimal invoiceValueForClassification) {
        if (supplyDate == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "GST cannot be determined: the supply date of this billing is not known.");
        }
        CompanyGstRegistration registration = configuration.defaultRegistrationOn(supplyDate)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException(missingRegistration(supplyDate)));
        if (clientId == null) {
            throw new GlobalExceptionHandler.ValidationException(
                    "GST cannot be determined: this billing has no client, so its place of supply is unknown.");
        }
        CustomerTaxProfile profile = configuration.profileOn(clientId, supplyDate)
                .orElseThrow(() -> new GlobalExceptionHandler.ValidationException(missingProfile(clientId, supplyDate)));
        return determine(registration, profile, supplyDate, sacCode, invoiceValueForClassification);
    }

    private String missingRegistration(LocalDate supplyDate) {
        String prefix = "GST cannot be determined: no approved, active default company GST registration is in force on "
                + "the supply date " + supplyDate + ". ";
        List<CompanyGstRegistration> defaults = configuration.defaultRegistrations();
        if (defaults.isEmpty()) {
            return prefix + "No registration is marked as the default registration for invoicing - mark the company's "
                    + "registration as the default in Tax > GST Configuration and have it approved.";
        }
        CompanyGstRegistration r = defaults.get(0);
        return prefix + "The default registration " + r.getGstin() + " is " + r.getApprovalStatus()
                + (Boolean.TRUE.equals(r.getIsActive()) ? "" : ", inactive") + " and effective " + period(
                r.getEffectiveFrom(), r.getEffectiveTo()) + ".";
    }

    private String missingProfile(UUID clientId, LocalDate supplyDate) {
        String prefix = "GST cannot be determined: the customer has no approved, active tax profile in force on the "
                + "supply date " + supplyDate + ", so the place of supply is unknown. ";
        List<CustomerTaxProfile> profiles = configuration.profilesOf(clientId);
        if (profiles.isEmpty()) {
            return prefix + "Create the customer's tax profile in Tax > Customer Tax Profiles and have it approved.";
        }
        CustomerTaxProfile p = profiles.get(0);
        return prefix + "Its latest profile (" + (p.getClientName() != null ? p.getClientName() : clientId) + ") is "
                + p.getApprovalStatus() + (Boolean.TRUE.equals(p.getIsActive()) ? "" : ", inactive") + " and effective "
                + period(p.getEffectiveFrom(), p.getEffectiveTo()) + " - revise its effective dates to cover "
                + supplyDate + " and have it approved.";
    }

    private static String period(LocalDate from, LocalDate to) {
        return "from " + from + (to == null ? " (open-ended)" : " to " + to);
    }

    GstDetermination determine(CompanyGstRegistration registration, CustomerTaxProfile profile, LocalDate date,
                               String sacOverride, BigDecimal invoiceValue) {
        List<String> notes = new ArrayList<>();
        String sac = firstNonBlank(sacOverride, profile.getDefaultSacCode(), registration.getDefaultSacCode());
        GstRegistrationType type = profile.getRegistrationType();

        if (!Boolean.TRUE.equals(profile.getGstApplicable())) {
            notes.add("GST does not apply to this customer (approved tax profile).");
            String pos = type == GstRegistrationType.OVERSEAS ? FOREIGN_PLACE_OF_SUPPLY : profile.getStateCode();
            return new GstDetermination(date, registration, profile, GstTreatment.NON_TAXABLE,
                    GstSupplyCategory.NIL_EXEMPT, pos, placeName(profile, pos), sac, null, null, zero(), zero(), zero(),
                    zero(), notes);
        }
        if (sac == null) {
            throw new GlobalExceptionHandler.ValidationException("No SAC is selected for this supply: set a default SAC "
                    + "on the customer's tax profile or on the company GST registration.");
        }
        GstRateConfiguration rate = configuration.gstRateOn(sac, date).orElseThrow(() ->
                new GlobalExceptionHandler.ValidationException("SAC " + sac + " has no approved GST rate in force on "
                        + date + "."));

        GstTreatment treatment;
        GstSupplyCategory category;
        String pos;
        LutRegistration lut = null;
        if (type == GstRegistrationType.OVERSEAS || type.isSez()) {
            boolean export = type == GstRegistrationType.OVERSEAS;
            pos = export ? FOREIGN_PLACE_OF_SUPPLY : profile.getStateCode();
            lut = configuration.validLutOn(registration.getGstRegistrationId(), date).orElse(null);
            if (lut != null) {
                treatment = export ? GstTreatment.EXPORT_UNDER_LUT : GstTreatment.SEZ_UNDER_LUT;
                category = export ? GstSupplyCategory.EXPWOP : GstSupplyCategory.SEZWOP;
                notes.add("Zero-rated without payment of IGST under LUT " + lut.getLutReferenceNumber() + " (valid "
                        + lut.getValidFrom() + " to " + lut.getValidTo() + ").");
            } else {
                treatment = export ? GstTreatment.EXPORT_WITH_IGST : GstTreatment.SEZ_WITH_IGST;
                category = export ? GstSupplyCategory.EXPWP : GstSupplyCategory.SEZWP;
                notes.add("No approved, verified LUT is valid on " + date + ": IGST is charged on this zero-rated supply.");
            }
        } else {
            pos = profile.getStateCode();
            boolean intra = registration.getStateCode().equals(pos);
            treatment = intra ? GstTreatment.INTRA_STATE : GstTreatment.INTER_STATE;
            if (profile.getGstin() != null) {
                category = GstSupplyCategory.B2B;
            } else {
                BigDecimal value = invoiceValue == null ? BigDecimal.ZERO : invoiceValue;
                category = !intra && value.compareTo(properties.getB2clInvoiceValueThreshold()) > 0
                        ? GstSupplyCategory.B2CL : GstSupplyCategory.B2CS;
            }
        }

        BigDecimal cgst = zero();
        BigDecimal sgst = zero();
        BigDecimal igst = zero();
        BigDecimal cess = zero();
        if (treatment == GstTreatment.INTRA_STATE) {
            cgst = rate.getCgstRate();
            sgst = rate.getSgstRate();
            cess = rate.getCessRate();
        } else if (!treatment.underLut()) {
            igst = rate.getIgstRate();
            cess = rate.getCessRate();
        }
        return new GstDetermination(date, registration, profile, treatment, category, pos, placeName(profile, pos), sac,
                rate, lut, cgst, sgst, igst, cess, notes);
    }

    /** Full breakdown of a supply of {@code taxableAmount} under a determination. */
    public TaxComplianceDtos.GstBreakdown breakdown(GstDetermination d, BigDecimal taxableAmount) {
        BigDecimal taxable = taxableAmount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal cgst = pct(taxable, d.cgstRate());
        BigDecimal sgst = pct(taxable, d.sgstRate());
        BigDecimal igst = pct(taxable, d.igstRate());
        BigDecimal cess = pct(taxable, d.cessRate());
        BigDecimal total = cgst.add(sgst).add(igst).add(cess);
        GstRateConfiguration rate = d.rateConfiguration();
        return new TaxComplianceDtos.GstBreakdown(d.treatment(), d.category(), d.registration().getGstin(),
                d.registration().getStateCode(), d.profile().getGstin(), d.profile().getStateCode(),
                d.placeOfSupplyStateCode(), d.placeOfSupply(), d.sacCode(), rate != null ? rate.getGstRateId() : null,
                rate != null ? rate.getGstRate() : BigDecimal.ZERO, d.cgstRate(), d.sgstRate(), d.igstRate(),
                d.cessRate(), taxable, cgst, sgst, igst, cess, total, taxable.add(total),
                d.lut() != null ? d.lut().getLutId() : null, d.lut() != null ? d.lut().getLutReferenceNumber() : null,
                d.notes());
    }

    static BigDecimal pct(BigDecimal amount, BigDecimal rate) {
        return amount.multiply(rate).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }

    private static String placeName(CustomerTaxProfile p, String pos) {
        if (FOREIGN_PLACE_OF_SUPPLY.equals(pos)) {
            return "Other Countries" + (p.getCountryCode() != null ? " (" + p.getCountryCode() + ")" : "");
        }
        return p.getStateName();
    }

    private static BigDecimal zero() {
        return BigDecimal.ZERO;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }
}
