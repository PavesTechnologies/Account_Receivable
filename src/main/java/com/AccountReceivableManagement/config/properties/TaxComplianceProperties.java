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

    /**
     * The company's own PAN - the deductee PAN of the customer TDS it receives (ar.tax-compliance.deductee-pan).
     * A Form 168 / 26AS / AIS import reconciles a deduction only when its lines carry this PAN and booking status F
     * (Final). Not configured (or not a valid PAN): an import can still be previewed and confirmed, but no tax credit is
     * verified - the deductions stay pending. Never entered per import and never defaulted.
     */
    private String deducteePan;

    /**
     * Finance policy for customer TDS claims. false (default, the behaviour before this setting existed): the Finance
     * user who records the deduction accepts it, and it settles the invoice at once. true: a recorded deduction is a
     * customer-confirmed claim (PENDING_ACCEPTANCE) that settles nothing until another authorized user
     * ({@code TDS_ACCEPTANCE}, maker-checker) accepts it on sufficient evidence (a supporting document, its reference,
     * or a Form 131 / 16A number), or rejects it. Expected TDS never settles anything, whatever this says.
     */
    private boolean tdsAcceptanceRequired = false;

    /**
     * Finance review of an evidenced customer TDS claim (PENDING_ACCEPTANCE): the internal review task is due this many
     * business days (Monday-Friday; AR has no holiday calendar) after the claim became reviewable, and is escalated
     * once it is overdue. While the claim is under review the customer receives no ordinary payment reminder for the
     * claimed amount.
     */
    private int tdsAcceptanceReviewSlaBusinessDays = 2;

    /** Optional UMS user the review task is assigned to on creation (empty: the Finance queue, unassigned). */
    private Long tdsAcceptanceReviewerUserId;
    private String tdsAcceptanceReviewerName;

    /**
     * The Finance Manager an overdue review task is escalated to. Empty: the escalation assignee of the payment
     * reminder policy (the Finance Manager who receives overdue-invoice escalations); when neither is set the task is
     * still marked ESCALATED (visible in the TDS follow-up list) and keeps its assignee.
     */
    private Long tdsAcceptanceEscalationUserId;
    private String tdsAcceptanceEscalationName;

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
