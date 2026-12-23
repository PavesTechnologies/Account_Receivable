package com.AccountReceivableManagement.service_Imple.tax_compliance;

import com.AccountReceivableManagement.config.properties.TaxComplianceProperties;
import com.AccountReceivableManagement.entity.tax_compliance.CompanyGstRegistration;
import com.AccountReceivableManagement.entity.tax_compliance.CustomerTaxProfile;
import com.AccountReceivableManagement.entity.tax_compliance.GstRateConfiguration;
import com.AccountReceivableManagement.entity.tax_compliance.LutRegistration;
import com.AccountReceivableManagement.entity_enums.tax_calculation.TaxApplicabilityType;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstSupplyCategory;
import com.AccountReceivableManagement.entity_enums.tax_compliance.GstTreatment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Result of GST determination for one supply: who supplies whom, the place of supply, the treatment, the SAC and the
 * effective-dated rates to apply. Effective rates are already adjusted for the treatment (only CGST + SGST for an
 * intra-state supply, only IGST otherwise, all zero under LUT or when GST does not apply).
 */
public record GstDetermination(LocalDate date, CompanyGstRegistration registration, CustomerTaxProfile profile,
                               GstTreatment treatment, GstSupplyCategory category, String placeOfSupplyStateCode,
                               String placeOfSupply, String sacCode, GstRateConfiguration rateConfiguration,
                               LutRegistration lut, BigDecimal cgstRate, BigDecimal sgstRate, BigDecimal igstRate,
                               BigDecimal cessRate, List<String> notes) {

    /** How the existing tax engine selects components: CGST/SGST are SAME_, IGST DIFFERENT_JURISDICTION. */
    public TaxApplicabilityType applicability() {
        return treatment.intraState() ? TaxApplicabilityType.SAME_JURISDICTION : TaxApplicabilityType.DIFFERENT_JURISDICTION;
    }

    /** The determined rate for one of the engine's tax types; empty for a type that is not a GST component. */
    public Optional<BigDecimal> rateFor(String taxTypeCode, TaxComplianceProperties p) {
        if (taxTypeCode == null) {
            return Optional.empty();
        }
        if (taxTypeCode.equalsIgnoreCase(p.getCgstTaxTypeCode())) {
            return Optional.of(cgstRate);
        }
        if (taxTypeCode.equalsIgnoreCase(p.getSgstTaxTypeCode())) {
            return Optional.of(sgstRate);
        }
        if (taxTypeCode.equalsIgnoreCase(p.getIgstTaxTypeCode())) {
            return Optional.of(igstRate);
        }
        if (taxTypeCode.equalsIgnoreCase(p.getCessTaxTypeCode())) {
            return Optional.of(cessRate);
        }
        return Optional.empty();
    }

    public BigDecimal totalRate() {
        return cgstRate.add(sgstRate).add(igstRate).add(cessRate);
    }
}
