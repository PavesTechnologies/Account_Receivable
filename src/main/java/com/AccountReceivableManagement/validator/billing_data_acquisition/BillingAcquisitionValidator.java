package com.AccountReceivableManagement.validator.billing_data_acquisition;

import com.AccountReceivableManagement.dto.billing_data_acquisition.BillingAcquisitionResultDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.ExpenseLineDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.TimesheetDto;
import com.AccountReceivableManagement.dto.billing_data_acquisition.ValidationResultDto;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingItemType;
import com.AccountReceivableManagement.entity_enums.billing_data_acquisition.BillingSnapshotStatus;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTMRateCard;
import com.AccountReceivableManagement.repo.billing_data_acquisition.BillingSnapshotItemRepository;
import com.AccountReceivableManagement.repo.projectbilling_config.BillingTMRateCardRepository;
import com.AccountReceivableManagement.util.TmRateCardRules;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Validates acquired Time &amp; Material data before it reaches the Builder.
 * Fail-fast: any rule violation immediately fails the whole acquisition —
 * invalid data is never silently dropped or cleaned up.
 */
@Component
@RequiredArgsConstructor
public class BillingAcquisitionValidator {

    private final BillingSnapshotItemRepository billingSnapshotItemRepository;

    /**
     * Only to tell one unpriced timesheet from another when reporting why: a configuration that carries no
     * rate card at all needs a different answer from one whose cards simply do not cover a work date.
     * Optional, and field-injected, so the single-argument construction used by existing callers and tests
     * keeps working; without it the message falls back to the date-based wording.
     */
    @Autowired(required = false)
    private BillingTMRateCardRepository billingTMRateCardRepository;

    /** First-time acquisition: no snapshot owns these timesheets yet. */
    public ValidationResultDto validate(BillingAcquisitionResultDto acquisitionResult) {
        return validate(acquisitionResult, null);
    }

    /**
     * @param owningSnapshotId the snapshot being rebuilt (financial
     *        correction), whose own items must not count as already billed;
     *        {@code null} for first-time acquisition
     */
    public ValidationResultDto validate(BillingAcquisitionResultDto acquisitionResult, UUID owningSnapshotId) {
        if (acquisitionResult == null) {
            return ValidationResultDto.failure("Billing acquisition result is missing.");
        }

        List<TimesheetDto> timesheets = acquisitionResult.getTimesheets();
        List<ExpenseLineDto> expenses = acquisitionResult.getExpenses();
        boolean hasExpenses = expenses != null && !expenses.isEmpty();
        if ((timesheets == null || timesheets.isEmpty()) && !hasExpenses) {
            return ValidationResultDto.failure(acquisitionResult.isExpensesChecked()
                    ? "No expense eligible for this project duration, and no timesheets were acquired "
                    + "for the requested billing period."
                    : "No timesheets were acquired for the requested billing period.");
        }
        if (timesheets == null) {
            timesheets = List.of();
        }

        if (hasExpenses) {
            // Defence in depth: the XMS integration already validates each line.
            Set<String> seenLineItemIds = new LinkedHashSet<>();
            for (ExpenseLineDto expense : expenses) {
                if (expense.getLineItemId() == null || expense.getLineItemId().isBlank()) {
                    return ValidationResultDto.failure("An expense line has no lineItemId.");
                }
                if (expense.getCostBasis() == null || expense.getCostBasis().signum() < 0) {
                    return ValidationResultDto.failure(
                            "Expense [" + expense.getLineItemId() + "] has an invalid costBasis.");
                }
                if (!seenLineItemIds.add(expense.getLineItemId())) {
                    return ValidationResultDto.failure(
                            "Expense [" + expense.getLineItemId() + "] is a duplicate lineItemId.");
                }
            }
        }

        Set<String> seenSourceReferenceIds = new LinkedHashSet<>();
        for (TimesheetDto timesheet : timesheets) {
            if (timesheet.getSourceReferenceId() == null || timesheet.getSourceReferenceId().isBlank()) {
                return ValidationResultDto.failure(
                        "Timesheet of " + timesheet.getResourceName() + " on " + timesheet.getWorkDate()
                                + " has no TMS timesheet id, so it cannot be tracked against double billing.");
            }
            if (!timesheet.isApproved()) {
                return ValidationResultDto.failure(
                        "Timesheet [" + timesheet.getSourceReferenceId() + "] is not approved.");
            }
            if (!timesheet.isBillable()) {
                return ValidationResultDto.failure(
                        "Timesheet [" + timesheet.getSourceReferenceId() + "] is not billable.");
            }
            if (timesheet.getHours() == null || timesheet.getHours().compareTo(BigDecimal.ZERO) <= 0) {
                return ValidationResultDto.failure(
                        "Timesheet [" + timesheet.getSourceReferenceId() + "] has invalid hours.");
            }
            if (timesheet.getHourlyRate() == null || timesheet.getHourlyRate().compareTo(BigDecimal.ZERO) <= 0) {
                return ValidationResultDto.failure(describeMissingRate(acquisitionResult, timesheet));
            }
            if (!seenSourceReferenceIds.add(timesheet.getSourceReferenceId())) {
                return ValidationResultDto.failure(
                        "Timesheet [" + timesheet.getSourceReferenceId() + "] is a duplicate source reference.");
            }
        }

        // Lines excluded from invoicing (by the rate card's base-rate setting or by a discount period's setting)
        // stay on the snapshot for audit, but a snapshot with nothing payable at all (no included timesheet,
        // no expense) would become a zero-value invoice.
        boolean anyPayableTimesheet = timesheets.stream()
                .anyMatch(t -> com.AccountReceivableManagement.util.TmRateCalculator.isIncluded(t.getIncludeInInvoice()));
        if (!timesheets.isEmpty() && !anyPayableTimesheet && !hasExpenses) {
            return ValidationResultDto.failure(
                    "Every acquired timesheet is excluded from invoicing, either because its rate card excludes "
                            + "base-rate work or because it falls in a discount period that is excluded; "
                            + "there is nothing payable to bill for the requested billing period.");
        }

        // Source-level idempotency: one TMS timesheet is billed by at most one
        // Billing Snapshot, whatever period, trigger or retry produced it.
        //
        // This check deliberately ignores the owning configuration's status. The
        // database guard it mirrors (uk_billing_snapshot_item_billed_source) is keyed
        // on (item_type, billed_source_reference_id) alone, so a claim survives its
        // configuration being deactivated. Narrowing this to ACTIVE configurations
        // only moves the rejection into that constraint, where it surfaces as a
        // misleading "at the same time" concurrency message.
        List<String> alreadyBilled = billingSnapshotItemRepository.findClaimedSourceReferenceIds(
                BillingItemType.TIME_ENTRY,
                seenSourceReferenceIds,
                BillingSnapshotStatus.CANCELLED,
                owningSnapshotId);
        if (alreadyBilled != null && !alreadyBilled.isEmpty()) {
            return ValidationResultDto.failure(
                    "Timesheet(s) " + alreadyBilled + " are already included in another Billing Snapshot "
                            + "and cannot be billed again.");
        }

        return ValidationResultDto.success(acquisitionResult);
    }

    /**
     * Why this timesheet carries no usable rate, in the terms that lead to the fix.
     *
     * <p>"No rate for this work date" is the right answer only when the configuration actually has a rate
     * schedule that misses the date. A configuration carrying no active rate card at all, and one whose
     * rate resolved to zero through a discount period, are different problems and read as that - naming a
     * work date (and a role that Standard pricing never consults) sends the reader to the wrong screen.</p>
     */
    private String describeMissingRate(BillingAcquisitionResultDto acquisitionResult, TimesheetDto timesheet) {
        UUID configurationId = acquisitionResult.getBillingConfigurationId();
        String configIdStr = configurationId != null ? configurationId.toString() : "N/A";

        // A rate was resolved; a discount period took it to zero (or the card itself carries zero).
        if (timesheet.getHourlyRate() != null) {
            return "The hourly rate for work date " + timesheet.getWorkDate() + " resolves to "
                    + timesheet.getHourlyRate() + " in billing configuration " + configIdStr
                    + (timesheet.getDiscountPeriodName() != null
                            ? ", because discount period '" + timesheet.getDiscountPeriodName()
                                    + "' reduces it to nothing" : "")
                    + ". Nothing can be billed at that rate; correct the rate card or the discount period.";
        }

        List<BillingTMRateCard> activeCards = configurationId == null || billingTMRateCardRepository == null
                ? null
                : billingTMRateCardRepository
                        .findByBillingConfiguration_BillingConfigurationIdAndIsActiveTrue(configurationId);

        if (activeCards != null && activeCards.isEmpty()) {
            return "Billing configuration " + configIdStr + " has no active rate card, and no hourly rate of "
                    + "its own, so no timesheet can be priced. Add a rate card covering "
                    + timesheet.getWorkDate() + " before acquiring this period.";
        }

        String roleSuffix = timesheet.getRole() != null && !timesheet.getRole().isBlank()
                ? ", role " + timesheet.getRole().trim()
                : "";

        if (activeCards != null) {
            // Cards exist, so the gap is in their effective dates (or, under Role-Based pricing, in which
            // roles they cover). Say what is there, so the window that needs widening is obvious.
            String windows = activeCards.stream()
                    .map(card -> (TmRateCardRules.normalizeRole(card.getRoleName()) != null
                                    ? "role " + card.getRoleName().trim() : "Standard")
                            + " " + (card.getEffectiveFrom() != null ? card.getEffectiveFrom() : "no start date")
                            + " to " + (card.getEffectiveTo() != null ? card.getEffectiveTo() : "no end date"))
                    .collect(java.util.stream.Collectors.joining("; "));
            return "No active rate card of billing configuration " + configIdStr + " applies to work date "
                    + timesheet.getWorkDate() + roleSuffix + ". The active rate cards cover: " + windows
                    + ". Extend one of them to cover this date, or add a rate card for it.";
        }

        return "No active hourly rate found for billing configuration " + configIdStr + " and work date "
                + timesheet.getWorkDate() + roleSuffix + ".";
    }
}
