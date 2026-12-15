package com.AccountReceivableManagement.config.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

/**
 * {@code ar.tax-compliance.*}: deployment settings of the GST / TDS / LUT functionality. Tax rates, thresholds and
 * rules are never configured here - they are maker-checker data (TDS sections, GST rates, customer tax profiles).
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ar.tax-compliance")
public class TaxComplianceProperties {

    /** Currency in which customer TDS is deducted and receivable (Indian TDS is always in INR). */
    private String tdsCurrency = "INR";

    /**
     * Absolute difference between the TDS the customer deducted and base x expected rate above which the deduction
     * must carry a remark explaining it (rounding by the customer is normal and below this).
     */
    private BigDecimal tdsVarianceTolerance = new BigDecimal("1.00");

    /** Tax type codes of the existing tax engine that carry each GST component. */
    private String cgstTaxTypeCode = "CGST";
    private String sgstTaxTypeCode = "SGST";
    private String igstTaxTypeCode = "IGST";
    private String cessTaxTypeCode = "CESS";

    /** Inter-state supply to an unregistered person above this invoice value is reported as B2CL in GSTR-1. */
    private BigDecimal b2clInvoiceValueThreshold = new BigDecimal("100000.00");

    /** Day of the following month on which GSTR-1 of a monthly period is due. */
    private int gstr1DueDayOfMonth = 11;

    /** LUTs expiring within this many days are reported as expiring soon. */
    private int lutExpiryWarningDays = 30;
}
