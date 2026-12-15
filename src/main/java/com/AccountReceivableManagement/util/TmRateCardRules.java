package com.AccountReceivableManagement.util;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingTMRateCard;
import com.AccountReceivableManagement.entity.projectbilling_config.BillingTypeMaster;
import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Role and date rules shared by the rate-card service and the approval gate, so both apply exactly the same
 * conventions as rate resolution ({@code TimeAndMaterialBillingStrategy}): roles match on trimmed,
 * case-insensitive names, and a null effective date is open-ended. Date ranges are inclusive on both ends.
 */
public final class TmRateCardRules {

    private TmRateCardRules() {
    }

    /**
     * Lower-case Time &amp; Material billing type names in use: "Timesheet Based" (the master name the rate
     * card rules require) and the "Time &amp; Material" spellings InvoiceServiceImpl recognises.
     *
     * <p>Canonical: every check of "is this Time &amp; Material?" reads this one set through
     * {@link #isTimeAndMaterial}. Spelling the name out at each call site is what let a configuration
     * count as Time &amp; Material for its billing periods and invoices while being refused rate cards,
     * or carry rate cards that its own read dropped - the kind of split no error reports.
     */
    public static final Set<String> TIME_AND_MATERIAL_BILLING_TYPE_NAMES = Set.of(
            "timesheet based", "time & material", "time and material", "time_material");

    /** Whether a {@code billing_type_master} name is one of the Time &amp; Material spellings. */
    public static boolean isTimeAndMaterial(String billingTypeName) {
        return billingTypeName != null
                && TIME_AND_MATERIAL_BILLING_TYPE_NAMES.contains(
                        billingTypeName.trim().toLowerCase(Locale.ROOT));
    }

    /** Convenience over {@link #isTimeAndMaterial(String)} for a billing type that may be null. */
    public static boolean isTimeAndMaterial(BillingTypeMaster billingType) {
        return billingType != null && isTimeAndMaterial(billingType.getBillingTypeName());
    }

    /** Guards against a supersession chain that loops or runs away; a card is replaced a handful of times at most. */
    public static final int MAX_SUPERSESSION_HOPS = 50;

    /**
     * The card a rate card id means now. Editing a card is a close-and-replace, so the id a client holds
     * stops being the live row the moment an edit is saved - a billing setup wizard whose rate card list
     * predates the edit would otherwise be told its own card does not exist. Following
     * {@code supersededByRateCardId} to the end of the chain returns the row the id became.
     *
     * <p>Returns the last row of the chain whatever its state: a card that was deleted rather than
     * replaced comes back inactive, for the caller to reject. Empty only when the id exists nowhere.
     *
     * @param lookup how to read one card by id (the repository's {@code findById})
     */
    public static java.util.Optional<BillingTMRateCard> current(
            UUID rateCardId,
            java.util.function.Function<UUID, java.util.Optional<BillingTMRateCard>> lookup) {

        if (rateCardId == null) {
            return java.util.Optional.empty();
        }
        UUID currentId = rateCardId;
        for (int hop = 0; hop < MAX_SUPERSESSION_HOPS; hop++) {
            java.util.Optional<BillingTMRateCard> found = lookup.apply(currentId);
            if (found.isEmpty()) {
                return found;
            }
            BillingTMRateCard card = found.get();
            UUID successor = card.getSupersededByRateCardId();
            if (!Boolean.FALSE.equals(card.getIsActive())
                    || successor == null
                    || successor.equals(currentId)) {
                return found;
            }
            currentId = successor;
        }
        return lookup.apply(currentId);
    }

    /** Trimmed role name; blank means "no role" (null), as rate resolution already treats it. */
    public static String normalizeRole(String roleName) {
        if (roleName == null || roleName.isBlank()) {
            return null;
        }
        return roleName.trim();
    }

    public static boolean sameRole(String a, String b) {
        String left = normalizeRole(a);
        String right = normalizeRole(b);
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    /** Inclusive ranges intersect; a null bound is open-ended. Ranges ending/starting on the same day overlap. */
    public static boolean overlaps(LocalDate aFrom, LocalDate aTo, LocalDate bFrom, LocalDate bTo) {
        boolean aStartsBeforeBEnds = aFrom == null || bTo == null || !aFrom.isAfter(bTo);
        boolean bStartsBeforeAEnds = bFrom == null || aTo == null || !bFrom.isAfter(aTo);
        return aStartsBeforeBEnds && bStartsBeforeAEnds;
    }

    /** True when [from, to] lies entirely inside [outerFrom, outerTo]; null outer bounds are open-ended. */
    public static boolean within(LocalDate from, LocalDate to, LocalDate outerFrom, LocalDate outerTo) {
        boolean startOk = outerFrom == null || !from.isBefore(outerFrom);
        boolean endOk = outerTo == null || !to.isAfter(outerTo);
        return startOk && endOk;
    }

    /**
     * Rejects a card when another active card of the same kind (other than {@code excludeCardId}) has an
     * overlapping window. "Same kind" is the same role (trimmed, case-insensitive) or, for a card without a role
     * (a Standard card), any other role-less card: billing resolves exactly one card per work date and fails when
     * two match, so such a schedule could never be billed. Different roles - and role-specific versus role-less
     * cards - may overlap freely.
     */
    public static void assertNoRoleConflict(List<BillingTMRateCard> activeCards, UUID excludeCardId, String role,
                                            LocalDate from, LocalDate to) {
        if (activeCards == null) {
            return;
        }
        if (normalizeRole(role) == null) {
            assertNoRoleLessConflict(activeCards, excludeCardId, from, to);
            return;
        }
        for (BillingTMRateCard other : activeCards) {
            if (excludeCardId != null && excludeCardId.equals(other.getRateCardId())) {
                continue;
            }
            if (sameRole(role, other.getRoleName())
                    && overlaps(from, to, other.getEffectiveFrom(), other.getEffectiveTo())) {
                throw new GlobalExceptionHandler.ValidationException(
                        "A rate card for role '" + normalizeRole(role) + "' already exists for an overlapping period ("
                                + describe(other.getEffectiveFrom(), other.getEffectiveTo())
                                + "). A role can have only one active rate card on any date; change the effective "
                                + "dates or edit the existing card.");
            }
        }
    }

    private static void assertNoRoleLessConflict(List<BillingTMRateCard> activeCards, UUID excludeCardId,
                                                 LocalDate from, LocalDate to) {
        for (BillingTMRateCard other : activeCards) {
            if (excludeCardId != null && excludeCardId.equals(other.getRateCardId())) {
                continue;
            }
            if (normalizeRole(other.getRoleName()) == null
                    && overlaps(from, to, other.getEffectiveFrom(), other.getEffectiveTo())) {
                throw new GlobalExceptionHandler.ValidationException(
                        "A Standard rate card (no role) already exists for an overlapping period ("
                                + describe(other.getEffectiveFrom(), other.getEffectiveTo())
                                + "). Only one Standard rate can apply on any date; change the effective dates "
                                + "(for example end the existing card the day before) or edit the existing card.");
            }
        }
    }

    private static String describe(LocalDate from, LocalDate to) {
        return (from != null ? from.toString() : "no start date") + " to " + (to != null ? to.toString() : "no end date");
    }
}
