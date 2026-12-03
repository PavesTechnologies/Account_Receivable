package com.AccountReceivableManagement.dto.billing_data_acquisition;

import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * What a refresh of a not-yet-taxed Billing Snapshot would change, as shown to the user for confirmation
 * before anything is written. Produced by
 * {@code GET /api/v1/billing-snapshots/{id}/refresh-preview}; strictly read-only - the snapshot, its items
 * and the source records' claims are untouched while this is computed.
 *
 * <p>{@link #confirmationToken} identifies exactly the outcome described here. Passing it back to
 * {@code POST /api/v1/billing-snapshots/{id}/refresh} applies this outcome and nothing else: if the source
 * data (or the snapshot) moved in between, the token no longer matches and the refresh is refused instead of
 * silently applying something the user never saw.</p>
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SnapshotRefreshPreviewDto {

    private UUID snapshotId;

    private String snapshotNumber;

    private Integer batchSequence;

    private BillingSnapshotStatus status;

    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd")
    private LocalDate billingPeriodStart;

    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd")
    private LocalDate billingPeriodEnd;

    /**
     * {@code true} when the snapshot may be refreshed at all (not yet taxed, not invoiced). When
     * {@code false}, {@link #blockingReason} says why and every other field below is left at its default.
     */
    private boolean refreshAllowed;

    /** Why a refresh is not possible; {@code null} when {@link #refreshAllowed} is {@code true}. */
    private String blockingReason;

    /** {@code true} when re-reading the source systems produced anything different from what is stored. */
    private boolean changed;

    /** Lines the refresh would add (newly approved timesheets, newly eligible expenses). */
    private int addedLineCount;

    /** Lines the refresh would remove (withdrawn or no longer billable at source). */
    private int removedLineCount;

    /** Lines the refresh would keep but re-price (rate, discount, hours or inclusion changed). */
    private int repricedLineCount;

    private BigDecimal currentSubtotal;

    private BigDecimal currentExpenseAmount;

    private BigDecimal currentTotalAmount;

    private BigDecimal revisedSubtotal;

    private BigDecimal revisedExpenseAmount;

    private BigDecimal revisedTotalAmount;

    /**
     * Line-by-line description of the changes, oldest-to-newest as acquired and bounded in size (a trailing
     * "... and N more change(s)" entry stands for anything beyond the cap). Empty when nothing changed.
     */
    @Builder.Default
    private List<String> changes = new ArrayList<>();

    /** One-line summary of the counts and the subtotal/total movement, suitable for a confirmation dialog. */
    private String summary;

    /**
     * Opaque fingerprint of the outcome above. Required by the confirm call; see the class comment.
     * {@code null} when {@link #refreshAllowed} is {@code false}.
     */
    private String confirmationToken;
}
