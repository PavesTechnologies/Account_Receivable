package com.AccountReceivableManagement.security;

import java.util.List;

/**
 * Financial decisions that require an authorized person.
 *
 * <p>Each action is bound to the AR roles that may take it, in code, next to
 * {@link ArRoles} and the {@code @ManagerOnly} / {@code @ExecutiveOnly}
 * annotations - so a working deployment needs no authorization configuration.
 *
 * <p>{@code ar.security.authorization.*} remains, but only as an
 * <em>override</em>: when a list is set it replaces the default roles for that
 * action (useful to grant a UMS permission, or a different role, per
 * environment). When it is empty the defaults below apply.
 */
public enum FinancialAction {

    /** Approve or reject a billing configuration (incl. renewals). */
    BILLING_CONFIGURATION_APPROVAL("approve or reject billing configurations", ArRoles.FINANCE_MANAGER),

    /** Approve or reject an invoice, and finalize its document. */
    INVOICE_APPROVAL("approve or reject invoices", ArRoles.FINANCE_MANAGER),

    /**
     * Send an approved invoice to the client. Either finance role may send:
     * the API contract assigns this to a "Sender" who is neither AR role
     * specifically (see docs/RBAC_ACCESS_MATRIX.md), so it is not the
     * manager's alone as approval is.
     */
    INVOICE_DELIVERY("send invoices to clients", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /**
     * Operational recovery: re-queue a failed automatic billing run,
     * reconcile a run with its approved invoice, create a sent invoice's
     * missing receivable, resolve an uncertain invoice delivery.
     */
    OPERATIONS_RECOVERY("perform operational recovery of billing runs, deliveries and receivables",
            ArRoles.FINANCE_MANAGER),

    /** Approve a customer issue's resolution before it is sent to the client (maker-checker, like invoices). */
    CUSTOMER_ISSUE_RESOLUTION_APPROVAL("approve customer issue resolutions", ArRoles.FINANCE_MANAGER),

    /** Send an approved resolution response to a client - either finance role, as for invoice delivery. */
    CUSTOMER_COMMUNICATION("send resolution responses to clients", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /**
     * Verify client payment confirmations against the bank, record payments, post and allocate them. Either finance
     * role; whether a Finance Manager approval is also required is {@code ar.payments.approval-required}.
     */
    PAYMENT_RECORDING("verify, record, post and allocate payments", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /** Approve or reject a payment (or its reversal) where approval is configured - maker-checker applies. */
    PAYMENT_APPROVAL("approve or reject payments and payment reversals", ArRoles.FINANCE_MANAGER),

    /** Reverse a posted payment (returned / recorded in error). */
    PAYMENT_REVERSAL("reverse posted payments", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /**
     * Create and edit tax configuration drafts (TDS sections, GST registrations, SAC codes, GST rates, LUTs, customer
     * tax profiles) and upload their documents. Nothing created this way is used until a Finance Manager approves it.
     */
    TAX_CONFIGURATION_MAINTENANCE("maintain tax configuration", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /** Approve or reject tax configuration and verify LUTs - maker-checker applies. */
    TAX_CONFIGURATION_APPROVAL("approve or reject tax configuration", ArRoles.FINANCE_MANAGER),

    /** Record a customer TDS deduction against an invoice (with or without a bank receipt). */
    TDS_SETTLEMENT("record customer TDS deductions", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /**
     * Accept a customer TDS claim (it then settles the invoice) or reject it - maker-checker applies. Used when
     * {@code ar.tax-compliance.tds-acceptance-required=true}.
     */
    TDS_ACCEPTANCE("accept or reject customer TDS claims", ArRoles.FINANCE_MANAGER),

    /** Reverse a recorded customer TDS deduction. */
    TDS_REVERSAL("reverse customer TDS deductions", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /** Link Form 16A certificates, import Form 26AS / AIS and reconcile TDS receivable. */
    TDS_RECONCILIATION("reconcile customer TDS receivable", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /** Prepare and validate GST return data (GSTR-1) from approved invoices. */
    GST_RETURN_PREPARATION("prepare GST returns", ArRoles.FINANCE_MANAGER, ArRoles.FINANCE_EXECUTIVE),

    /** Record that a validated GST return was filed (ARN) - the filing decision belongs to the manager. */
    GST_RETURN_FILING("record GST return filing", ArRoles.FINANCE_MANAGER),

    /** Raise a credit note, debit note or write-off request (effective only once approved). */
    RECEIVABLE_ADJUSTMENT("raise credit notes, debit notes and write-offs", ArRoles.FINANCE_MANAGER,
            ArRoles.FINANCE_EXECUTIVE),

    /** Approve, reject or cancel credit notes, debit notes and write-offs - maker-checker applies. */
    RECEIVABLE_ADJUSTMENT_APPROVAL("approve credit notes, debit notes and write-offs", ArRoles.FINANCE_MANAGER),

    /** Create, edit, submit and reopen exchange rates (reference-data maintenance is Finance Executive work, RBAC D5). */
    EXCHANGE_RATE_MAINTENANCE("maintain exchange rates", ArRoles.FINANCE_EXECUTIVE),

    /** Approve, reject or deactivate exchange rates - maker-checker applies. */
    EXCHANGE_RATE_APPROVAL("approve or reject exchange rates", ArRoles.FINANCE_MANAGER);

    private final String description;
    private final List<String> defaultRoles;

    FinancialAction(String description, String... defaultRoles) {
        this.description = description;
        this.defaultRoles = List.of(defaultRoles);
    }

    public String description() {
        return description;
    }

    /**
     * The roles that may take this action when nothing is configured, as JWT
     * role authorities ({@code ROLE_<role>}).
     */
    List<String> defaultAuthorities() {
        return defaultRoles.stream().map(RoleNames::roleAuthority).toList();
    }

    /** The configured override for this action, empty when none is set. */
    List<String> authorities(FinancialSecurityProperties.Authorization authorization) {
        return switch (this) {
            case BILLING_CONFIGURATION_APPROVAL -> authorization.getConfigurationApprovalAuthorities();
            case INVOICE_APPROVAL -> authorization.getInvoiceApprovalAuthorities();
            case INVOICE_DELIVERY -> authorization.getInvoiceDeliveryAuthorities();
            case OPERATIONS_RECOVERY -> authorization.getOperationsRecoveryAuthorities();
            case CUSTOMER_ISSUE_RESOLUTION_APPROVAL -> authorization.getCustomerIssueResolutionApprovalAuthorities();
            case CUSTOMER_COMMUNICATION -> authorization.getCustomerCommunicationAuthorities();
            case PAYMENT_RECORDING -> authorization.getPaymentRecordingAuthorities();
            case PAYMENT_APPROVAL -> authorization.getPaymentApprovalAuthorities();
            case PAYMENT_REVERSAL -> authorization.getPaymentReversalAuthorities();
            case TAX_CONFIGURATION_MAINTENANCE -> authorization.getTaxConfigurationMaintenanceAuthorities();
            case TAX_CONFIGURATION_APPROVAL -> authorization.getTaxConfigurationApprovalAuthorities();
            case TDS_SETTLEMENT -> authorization.getTdsSettlementAuthorities();
            case TDS_ACCEPTANCE -> authorization.getTdsAcceptanceAuthorities();
            case TDS_REVERSAL -> authorization.getTdsReversalAuthorities();
            case TDS_RECONCILIATION -> authorization.getTdsReconciliationAuthorities();
            case GST_RETURN_PREPARATION -> authorization.getGstReturnPreparationAuthorities();
            case GST_RETURN_FILING -> authorization.getGstReturnFilingAuthorities();
            case RECEIVABLE_ADJUSTMENT -> authorization.getReceivableAdjustmentAuthorities();
            case RECEIVABLE_ADJUSTMENT_APPROVAL -> authorization.getReceivableAdjustmentApprovalAuthorities();
            case EXCHANGE_RATE_MAINTENANCE -> authorization.getExchangeRateMaintenanceAuthorities();
            case EXCHANGE_RATE_APPROVAL -> authorization.getExchangeRateApprovalAuthorities();
        };
    }
}
