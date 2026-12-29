package com.AccountReceivableManagement.entity.projectbilling_config;

import com.AccountReceivableManagement.entity.client_entity.Client;
import com.AccountReceivableManagement.entity.project_entity.ProjectMasterReference;
import com.AccountReceivableManagement.entity_enums.projectbilling_config.*;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Table(name = "billing_configuration")
@Entity
public class BillingConfiguration {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "billing_configuration_id")
    private UUID billingConfigurationId;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "client_id",
            referencedColumnName = "client_id",
            nullable = false
    )
    private Client client;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "project_id",
            referencedColumnName = "pms_project_id",
            nullable = true
    )
    private ProjectMasterReference project;

    @Enumerated(EnumType.STRING)
    @Column(name = "approval_status", nullable = false)
    @Builder.Default
    private ApprovalStatus approvalStatus = ApprovalStatus.DRAFT;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_status", nullable = false)
    @Builder.Default
    private BillingConfigurationStatus billingStatus =
            BillingConfigurationStatus.INACTIVE;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "billing_type_id", referencedColumnName = "billing_type_id",
            nullable = false
    )
    private BillingTypeMaster billingType;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "currency_id",
            referencedColumnName = "currency_id",
            nullable = true
    )
    private CurrencyMaster currency;

//    @Column(name = "currency")
//    private String currency;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "payment_term_id",
            referencedColumnName = "payment_term_id",
            nullable = true
    )
    private PaymentTermsMaster paymentTerm;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "billing_frequency_id",
            referencedColumnName = "billing_frequency_id",
            nullable = true
    )
    private BillingFrequencyMaster billingFrequency;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "tax_region_id",
            referencedColumnName = "tax_region_id",
            nullable = true
    )
    private TaxRegionMaster taxRegion;

    /**
     * Project-level SAC selected at billing setup (GST/TDS compliance). Optional: when empty, GST determination falls
     * back to the customer tax profile's default SAC, then the company GST registration's default SAC.
     */
    @Column(name = "sac_code", length = 10)
    private String sacCode;

    @Column(name = "contract_value", precision = 19, scale = 2)
    private BigDecimal contractValue;

    @Column(name = "expense_billing_eligible", nullable = false)
    @Builder.Default
    private Boolean expenseBillingEligible = false;


    private LocalDate effectiveFrom;

    private LocalDate effectiveTo;

    /**
     * Set when Effective From / Effective To changed after Billing Snapshots had already been acquired
     * against this configuration: the snapshots the new window leaves stale were cancelled with the edit,
     * and the periods of the new window still have to be acquired. Acquisition only runs against an
     * APPROVED configuration and an edit sends this one back for approval, so the re-acquisition happens
     * on the next approval, which clears the flag.
     */
    @Column(name = "snapshot_resync_pending")
    private Boolean snapshotResyncPending;

    @Column(name = "hourly_rate")
    private BigDecimal hourlyRate;

    @Enumerated(EnumType.STRING)
    @Column(name = "invoice_generation_type", nullable = true)
    private InvoiceGenerationType invoiceGenerationType;


    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "pricing_model")
    private PricingModel pricingModel;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "manually_deactivated", nullable = false)
    @Builder.Default
    private Boolean manuallyDeactivated = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_context", length = 30)
    private BillingContext billingContext;

    @Column(name = "product_name", length = 200)
    private String productName;

    @Column(name = "product_description", length = 500)
    private String productDescription;

    /**
     * Maker: the UMS user who last put this configuration into
     * PENDING_APPROVAL (submission, an edit of an approved configuration, a
     * renewal). Set automatically on that transition from the authenticated
     * identity - never from a request value; null when no user did it.
     */
    @Column(name = "submitted_by_user_id")
    private Long submittedByUserId;

    /** Checker: the UMS user who last approved or rejected it, for audit. */
    @Column(name = "approval_decided_by_user_id")
    private Long approvalDecidedByUserId;

    @Column(name = "approval_decided_by", length = 100)
    private String approvalDecidedBy;

    @Column(name = "approval_decided_at")
    private LocalDateTime approvalDecidedAt;

    /** Approval status as last loaded or saved, to see when it changes to PENDING_APPROVAL. */
    @Transient
    private ApprovalStatus persistedApprovalStatus;

    @PostLoad
    @PostPersist
    @PostUpdate
    void rememberPersistedApprovalStatus() {
        persistedApprovalStatus = approvalStatus;
    }

    @PrePersist
    @PreUpdate
    void recordSubmitter() {
        if (approvalStatus == ApprovalStatus.PENDING_APPROVAL
                && persistedApprovalStatus != ApprovalStatus.PENDING_APPROVAL) {
            submittedByUserId = com.AccountReceivableManagement.security.ActorContext.currentUserId();
        }
    }
}
