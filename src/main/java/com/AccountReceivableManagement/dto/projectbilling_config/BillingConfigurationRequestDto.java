package com.AccountReceivableManagement.dto.projectbilling_config;

import com.AccountReceivableManagement.entity_enums.projectbilling_config.BillingContext;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.InvoiceGenerationType;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.PricingModel;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BillingConfigurationRequestDto {
    @NotNull(message = "Client is required.")
    private UUID clientId;

    private Long projectId;

    @NotNull(message = "Billing Type is required.")
    private UUID billingTypeId;

    private BillingContext billingContext;

    private String productName;

    private String productDescription;

//    @NotNull(message = "Currency is required.")
//    private UUID currencyId;

    @NotNull(message = "Currency is required.")
    private String currency;

    @NotNull(message = "Payment Term is required.")
    private UUID paymentTermId;

    private UUID billingFrequencyId;

    /** Optional: when omitted the configuration keeps its region, else gets ar.billing.default-tax-region-code. */
    private UUID taxRegionId;

    /** Optional project-level SAC (4-8 digits) of an approved SAC in the tax master. */
    @jakarta.validation.constraints.Pattern(regexp = "^[0-9]{4,8}$", message = "SAC must be 4 to 8 digits.")
    private String sacCode;

    private PricingModel pricingModel;

    @NotNull(message = "Invoice Generation Type is required.")
    private InvoiceGenerationType invoiceGenerationType;

    private BigDecimal contractValue;

    @NotNull(message = "Expense Billing Eligibility is required.")
    private Boolean expenseBillingEligible;

    @NotNull(message = "Effective From Date is required.")
    private LocalDate effectiveFrom;

    private LocalDate effectiveTo;

    private BigDecimal hourlyRate;

    /**
     * When true, this represents the final save operation from the UI.
     * It does not activate the billing configuration.
     * Activation is determined only after approval and based on
     * effectiveFrom/effectiveTo.
     */
    private Boolean finalize;

}
