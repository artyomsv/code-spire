package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.caps.CapReachedException;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The deployment caps bind API-paid runs only (operator decision 2026-12-02), and a cap that fires names its own axis.
 *
 * <p>Seen live on 2026-12-02: a repository paying with a Codex seat had every harness review refused
 * {@code deployment_spend_cap_reached} while the CALL cap had fired, filled partly by the seat's own zero-cost calls.
 * A plain unit test; every collaborator {@link RunFunding#fund} reaches is a fake overriding the method it reaches.
 */
class RunFundingCapsTest {

    private final List<String> reached = new ArrayList<>();

    private RunFunding funding(CapRefusal gate) {
        RunFunding funding = RunFundingFixtures.funding(reached, pool());
        funding.spend = new SpendGate() {
            @Override
            public Decision decide() {
                reached.add("spend");
                return Decision.of(gate);
            }
        };
        return funding;
    }

    private static HarnessCredentialPool pool() {
        return new HarnessCredentialPool() {
            @Override
            public Optional<PoolMember> selectSubscription(String harness) {
                return Optional.of(member("{\"tokens\":{\"refresh_token\":\"TEST-refresh\"}}"));
            }

            @Override
            public Selection select(Optional<String> keyKind) {
                return new Selection.Chosen(member("TEST-PLACEHOLDER"));
            }
        };
    }

    private static HarnessCredentialPool.PoolMember member(String secret) {
        return new HarnessCredentialPool.PoolMember(UUID.randomUUID(), "TEST-pool", "openai", "https://TEST.invalid",
                secret);
    }

    @Test
    void aSeatRunIsNeverAskedAboutTheCaps() {
        RunFunding.Funded funded = funding(CapRefusal.callCapReached(41, 40))
                .fund(new RunFunding.Choice("codex", "TEST-model", null, true));

        assertFalse(reached.contains("spend"), "a seat is never limited by the deployment caps");
        assertEquals("TEST-image", funded.image());
    }

    @Test
    void aKeyRunOverTheCallCapIsRefusedAsTheCallCap() {
        CapReachedException refused = assertThrows(CapReachedException.class, () -> funding(
                CapRefusal.callCapReached(41, 40)).fund(new RunFunding.Choice("codex", "TEST-model", null, false)));

        assertEquals("deployment_call_cap_reached", refused.getMessage());
        assertEquals(CapRefusal.Reason.CALL_CAP_REACHED, refused.refusal().reason());
    }

    @Test
    void aKeyRunOverTheSpendCapIsRefusedAsTheSpendCap() {
        CapReachedException refused = assertThrows(CapReachedException.class, () -> funding(
                CapRefusal.spendCapReached(4_000_000L, 4_000_000L))
                .fund(new RunFunding.Choice("codex", "TEST-model", null, false)));

        assertEquals("deployment_spend_cap_reached", refused.getMessage());
    }
}
