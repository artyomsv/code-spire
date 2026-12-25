package dev.codespire.orchestrator.factory;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A run whose keys have all reached their budget is refused with the date, and neither a seat nor another vendor's key
 * pays in their place. A plain unit test; the pool is a fake overriding every method {@link RunFunding#fund} reaches.
 */
class RunFundingBudgetTest {

    private static final Instant RESETS = Instant.parse("2027-01-01T00:00:00Z");

    private final List<Optional<String>> kindsAsked = new ArrayList<>();

    private RunFunding funding(HarnessCredentialPool.Selection selection) {
        return RunFundingFixtures.funding(new ArrayList<>(), new HarnessCredentialPool() {
            @Override
            public Selection select(Optional<String> keyKind) {
                kindsAsked.add(keyKind);
                return selection;
            }

            @Override
            public Optional<PoolMember> selectSubscription(String harness) {
                throw new AssertionError("a run on a key never asks for a seat");
            }
        });
    }

    private static RunFunding.Choice keyChoice() {
        return new RunFunding.Choice("codex", "TEST-model", null, false);
    }

    @Test
    void aSpentBudgetRefusesWithTheDate() {
        KeyBudgetReachedException refused = assertThrows(KeyBudgetReachedException.class,
                () -> funding(new HarnessCredentialPool.Selection.OverBudget(RESETS)).fund(keyChoice(), "TEST-work"));

        assertEquals("key_budget_reached", refused.getMessage());
        assertEquals("No openai key can be used now, and at least one has reached its budget."
                + " The first budget starts again on 2027-01-01 00:00 UTC."
                + " Raise a budget to continue.", refused.runRefusal());
        assertEquals("2027-01-01", refused.resetDay().toString());
        assertEquals(List.of(Optional.of("openai")), kindsAsked, "asked once, for its own vendor only");
    }

    @Test
    void aKeyThatWaitsForACheckRefusesWithWhatToPress() {
        KeyAddressChangedException refused = assertThrows(KeyAddressChangedException.class,
                () -> funding(new HarnessCredentialPool.Selection.AddressChanged(1)).fund(keyChoice(), "TEST-work"));

        assertEquals("key_address_changed", refused.getMessage());
        assertEquals("No openai key can be used now: the address of its provider changed, and a key is not sent to a new"
                + " address before you check it. Press Check on the key in Settings → AI providers.", refused.runRefusal());
    }

    @Test
    void theOtherReasonsKeepTheirToken() {
        for (HarnessCredentialPool.Selection other : List.of(new HarnessCredentialPool.Selection.Empty(),
                new HarnessCredentialPool.Selection.Resting(RESETS, 0),
                new HarnessCredentialPool.Selection.AllRejected(1))) {
            IllegalStateException refused = assertThrows(IllegalStateException.class,
                    () -> funding(other).fund(keyChoice(), "TEST-work"));
            assertEquals("harness_credential_unavailable", refused.getMessage(), other.toString());
        }
    }
}
