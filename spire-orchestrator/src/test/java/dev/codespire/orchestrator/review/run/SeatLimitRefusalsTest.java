package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.HarnessCredentialPool;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which failed runs are a seat's usage limit, and what is said of them. Fakes override every method the path reaches. */
class SeatLimitRefusalsTest {

    private static final String RUN_ID = "run::github:TEST-WS/TEST-REPO:review-7-aaaaaaaaaaaa-0123abcd:1";
    private static final UUID SEAT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private Optional<UUID> member = Optional.of(SEAT);
    private boolean readFails;
    private Optional<HarnessCredentialPool.SeatRest> rest = Optional.of(new HarnessCredentialPool.SeatRest(
            "TEST-seat-1", "codex", Instant.parse("2030-01-01T10:00:00Z")));

    private static RunResult.RunFailed failed(String cause) {
        return new RunResult.RunFailed(RUN_ID, cause, "TEST-detail", false, null, List.of());
    }

    private SeatLimitRefusals refusals() {
        SeatLimitRefusals refusals = new SeatLimitRefusals();
        refusals.runRows = new FactoryRunProjection() {
            @Override public Optional<String> harnessOf(String runId) { return Optional.of("codex"); }
            @Override public Optional<UUID> harnessCredentialOf(String runId) { return member; }
            @Override protected void push(String runId) { /* nothing: no live feed from a unit test */ }
        };
        refusals.pool = new HarnessCredentialPool() {
            @Override
            public Optional<SeatRest> seatRest(UUID id) {
                if (readFails) {
                    throw new IllegalStateException("TEST-read-fault");
                }
                return rest;
            }
        };
        return refusals;
    }

    @Test
    void onlyASeatRateLimitHasAReason() {
        String reason = refusals().reasonFor(failed("CREDENTIAL_RATE_LIMITED")).orElseThrow();

        assertTrue(reason.contains("TEST-seat-1"), reason);
        assertTrue(reason.contains("2030-01-01"), reason);
        assertEquals(Optional.empty(), refusals().reasonFor(failed("CREDENTIAL_REJECTED")));
        assertEquals(Optional.empty(), refusals().reasonFor(failed("AGENT_FAILED")));
    }

    /** Design §3.5's review-note row, word for word, without the "Harness review refused: " prefix the saga adds. */
    @Test
    void theWholeSentenceIsTheDesignsReviewNote() {
        assertEquals("the Codex seat TEST-seat-1 reached its usage limit. It rests until 2030-01-01 10:00 UTC."
                + " Re-run the review then, or sign in another seat.",
                refusals().reasonFor(failed("CREDENTIAL_RATE_LIMITED")).orElseThrow());
    }

    @Test
    void anApiKeyHasNoReason() {
        rest = Optional.empty();

        assertEquals(Optional.empty(), refusals().reasonFor(failed("CREDENTIAL_RATE_LIMITED")));
    }

    @Test
    void aRunWithNoMemberHasNoReason() {
        member = Optional.empty();

        assertEquals(Optional.empty(), refusals().reasonFor(failed("CREDENTIAL_RATE_LIMITED")));
    }

    @Test
    void aReadFaultGivesNoReason() {
        readFails = true;

        assertEquals(Optional.empty(), refusals().reasonFor(failed("CREDENTIAL_RATE_LIMITED")));
    }
}
