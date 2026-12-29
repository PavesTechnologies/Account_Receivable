package com.AccountReceivableManagement.dto.billing_data_acquisition;

import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity_enums.invoice_generation.InvoiceStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * What holds a source record (one timesheet or expense line): the live Billing Snapshot that claimed it,
 * and that snapshot's invoice if one has been generated.
 *
 * <p>A record belongs to its snapshot from acquisition onward, so being claimed is not the same as being
 * invoiced: {@code invoiceId} null with a snapshot status of READY_FOR_TAX means the record is spoken for
 * and on its way to tax, not yet billed to anyone. Only cancelling the snapshot releases it.
 *
 * <p>{@code billingConfigurationId} is on purpose: claims are global by source record, so the snapshot
 * holding one can belong to a different - even abandoned - billing configuration of the same project.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BilledSourceClaimDto {

    /** The source system's own id (TMS timesheet id, XMS line item id). */
    private String sourceReferenceId;

    private UUID snapshotId;
    private String snapshotNumber;
    private BillingSnapshotStatus snapshotStatus;
    private Integer batchSequence;

    /** The configuration the claiming snapshot was acquired under; not necessarily the one asking. */
    private UUID billingConfigurationId;

    private LocalDate billingPeriodStart;
    private LocalDate billingPeriodEnd;

    /** Null until an invoice is generated from the claiming snapshot. */
    private UUID invoiceId;
    private String invoiceNumber;

    /** The invoice's own status: only SENT means it reached the client. Null when there is no invoice. */
    private InvoiceStatus invoiceStatus;

    /**
     * What the claiming snapshot actually billed for this record - the frozen quantity, rate and amount of
     * its line, not a recalculation. Lets a claimed day be shown with the same columns as a billable one.
     * Null on a claim read by a query that does not project the line.
     */
    private BigDecimal billedQuantity;
    private BigDecimal billedRate;
    private BigDecimal billedAmount;

    /** Currency of {@link #billedRate} and {@link #billedAmount}, as recorded on the claiming line. */
    private String billedCurrency;

    /**
     * How far the claim has gone, for display: merely held by a snapshot, invoiced, or delivered to the
     * client. Derived - never stored - so it cannot disagree with the statuses it is read from.
     */
    public enum ClaimState {
        /** Held by a live snapshot, no invoice yet: cancelling that snapshot releases the record. */
        CLAIMED,
        /** An invoice has been generated from the claiming snapshot but not delivered. */
        INVOICED,
        /** The claiming snapshot's invoice has been sent to the client. */
        SENT_TO_CLIENT
    }

    /** {@link ClaimState} of this claim, from the snapshot's invoice (if any) and that invoice's status. */
    public ClaimState getClaimState() {
        if (invoiceId == null) {
            return ClaimState.CLAIMED;
        }
        return invoiceStatus == InvoiceStatus.SENT ? ClaimState.SENT_TO_CLIENT : ClaimState.INVOICED;
    }

    /** True once an invoice exists, whatever its status. */
    public boolean isInvoiced() {
        return invoiceId != null;
    }

    /** True only when the invoice has been delivered to the client. */
    public boolean isSentToClient() {
        return invoiceStatus == InvoiceStatus.SENT;
    }

    /**
     * True while the claim can still be released: no invoice has been generated from the snapshot, so
     * cancelling it frees the record for another billing period or configuration.
     */
    public boolean isReleasable() {
        return invoiceId == null;
    }
}
