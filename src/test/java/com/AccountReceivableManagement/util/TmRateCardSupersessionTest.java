package com.AccountReceivableManagement.util;

import com.AccountReceivableManagement.entity.projectbilling_config.BillingTMRateCard;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Editing a T&amp;M rate card replaces its row, so the id a client holds stops being the live one. A billing
 * setup wizard that has not refreshed its list since the edit must still be able to act on the card it is
 * showing - that was the "Rate Card not found." on a DELETE straight after a successful PUT.
 */
class TmRateCardSupersessionTest {

    private final Map<UUID, BillingTMRateCard> rows = new HashMap<>();

    private Optional<BillingTMRateCard> lookup(UUID id) {
        return Optional.ofNullable(rows.get(id));
    }

    private BillingTMRateCard row(boolean active, UUID supersededBy) {
        BillingTMRateCard card = BillingTMRateCard.builder()
                .rateCardId(UUID.randomUUID())
                .isActive(active)
                .supersededByRateCardId(supersededBy)
                .build();
        rows.put(card.getRateCardId(), card);
        return card;
    }

    @Test
    void anActiveCardIsItsOwnCurrentRow() {
        BillingTMRateCard card = row(true, null);

        assertThat(TmRateCardRules.current(card.getRateCardId(), this::lookup)).contains(card);
    }

    @Test
    void aReplacedCardResolvesToItsReplacement() {
        BillingTMRateCard replacement = row(true, null);
        BillingTMRateCard superseded = row(false, replacement.getRateCardId());

        assertThat(TmRateCardRules.current(superseded.getRateCardId(), this::lookup)).contains(replacement);
    }

    @Test
    void aCardReplacedTwiceResolvesToTheLiveOne() {
        BillingTMRateCard third = row(true, null);
        BillingTMRateCard second = row(false, third.getRateCardId());
        BillingTMRateCard first = row(false, second.getRateCardId());

        assertThat(TmRateCardRules.current(first.getRateCardId(), this::lookup)).contains(third);
    }

    @Test
    void aDeletedCardResolvesToItself_soTheCallerCanRefuseIt() {
        BillingTMRateCard deleted = row(false, null);

        Optional<BillingTMRateCard> current = TmRateCardRules.current(deleted.getRateCardId(), this::lookup);

        assertThat(current).contains(deleted);
        assertThat(current.get().getIsActive()).isFalse();
    }

    @Test
    void aChainEndingInADeletedCardResolvesToThatDeletedCard() {
        BillingTMRateCard deletedReplacement = row(false, null);
        BillingTMRateCard superseded = row(false, deletedReplacement.getRateCardId());

        assertThat(TmRateCardRules.current(superseded.getRateCardId(), this::lookup))
                .contains(deletedReplacement);
    }

    @Test
    void anUnknownIdResolvesToNothing() {
        assertThat(TmRateCardRules.current(UUID.randomUUID(), this::lookup)).isEmpty();
        assertThat(TmRateCardRules.current(null, this::lookup)).isEmpty();
    }

    @Test
    void aCardPointingAtItselfDoesNotLoop() {
        BillingTMRateCard card = BillingTMRateCard.builder()
                .rateCardId(UUID.randomUUID())
                .isActive(false)
                .build();
        card.setSupersededByRateCardId(card.getRateCardId());
        rows.put(card.getRateCardId(), card);

        assertThat(TmRateCardRules.current(card.getRateCardId(), this::lookup)).contains(card);
    }

    @Test
    void aChainThatPointsBackDoesNotLoopForever() {
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        rows.put(firstId, BillingTMRateCard.builder()
                .rateCardId(firstId).isActive(false).supersededByRateCardId(secondId).build());
        rows.put(secondId, BillingTMRateCard.builder()
                .rateCardId(secondId).isActive(false).supersededByRateCardId(firstId).build());

        // Bounded by MAX_SUPERSESSION_HOPS: it returns one of the two rows rather than spinning.
        assertThat(TmRateCardRules.current(firstId, this::lookup)).isPresent();
    }

    @Test
    void aLegacyRowWithNoActiveFlagIsTreatedAsLive() {
        BillingTMRateCard legacy = BillingTMRateCard.builder()
                .rateCardId(UUID.randomUUID())
                .isActive(null)
                .build();
        rows.put(legacy.getRateCardId(), legacy);

        assertThat(TmRateCardRules.current(legacy.getRateCardId(), this::lookup)).contains(legacy);
    }
}
