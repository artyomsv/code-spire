package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.caps.CapReachedException;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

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
        return funding(SpendGate.Decision.of(gate));
    }

    private RunFunding funding(SpendGate.Decision decision) {
        RunFunding funding = RunFundingFixtures.funding(reached, pool());
        funding.spend = new SpendGate() {
            @Override
            public Decision decide() {
                reached.add("spend");
                return decision;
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
                .fund(new RunFunding.Choice("codex", "TEST-model", null, true), "TEST-work");

        assertFalse(reached.contains("spend"), "a seat is never limited by the deployment caps");
        assertEquals("TEST-image", funded.image());
    }

    @Test
    void aKeyRunOverTheCallCapIsRefusedAsTheCallCap() {
        CapReachedException refused = assertThrows(CapReachedException.class, () -> funding(
                CapRefusal.callCapReached(41, 40)).fund(new RunFunding.Choice("codex", "TEST-model", null, false), "TEST-work"));

        assertEquals("deployment_call_cap_reached", refused.getMessage());
        assertEquals(CapRefusal.Reason.CALL_CAP_REACHED, refused.refusal().reason());
    }

    @Test
    void aKeyRunOverTheSpendCapIsRefusedAsTheSpendCap() {
        CapReachedException refused = assertThrows(CapReachedException.class, () -> funding(
                CapRefusal.spendCapReached(4_000_000L, 4_000_000L))
                .fund(new RunFunding.Choice("codex", "TEST-model", null, false), "TEST-work"));

        assertEquals("deployment_spend_cap_reached", refused.getMessage());
    }

    /** The run goes on, and the line names it: with several runs a minute an anonymous line helps nobody. */
    @Test
    void anUnreadableLedgerLetsTheRunGoOnAndNamesItInTheLog() {
        List<String> logged = new ArrayList<>();
        Handler capture = capturing(logged);
        Logger logger = Logger.getLogger(RunFunding.class.getName());
        logger.addHandler(capture);
        try {
            assertEquals("TEST-image", funding(SpendGate.Decision.degraded())
                    .fund(new RunFunding.Choice("codex", "TEST-model", null, false), "TEST-work").image());
        } finally {
            logger.removeHandler(capture);
        }
        assertEquals(List.of("WARN The spend cap did not bind the run for TEST-work: the usage ledger could not be read"), logged);
    }

    private static Handler capturing(List<String> logged) {
        return new Handler() {
            @Override
            public void publish(LogRecord line) {
                String text = line instanceof ExtLogRecord formatted ? formatted.getFormattedMessage() : line.getMessage();
                logged.add(line.getLevel() + " " + text);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
    }
}
