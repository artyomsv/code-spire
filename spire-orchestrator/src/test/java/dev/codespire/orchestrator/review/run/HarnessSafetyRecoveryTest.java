package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.orchestrator.review.restart.FailureOutlook;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.orchestrator.review.run.HarnessResultsFixture.RECONCILE_ONE;
import static dev.codespire.orchestrator.review.run.HarnessResultsFixture.ROUND_ONE;
import static dev.codespire.orchestrator.review.run.HarnessResultsFixture.failed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class HarnessSafetyRecoveryTest {

    private final HarnessResultsFixture fixture = new HarnessResultsFixture();

    @Test
    void aSafetyRefusalExplainsManualRecoveryForBothReviewKinds() {
        for (ReviewRunBinding binding : List.of(ROUND_ONE, RECONCILE_ONE)) {
            HarnessResultsFixture round = new HarnessResultsFixture();
            round.results().accept(failed("PROMPT_SAFETY_REFUSED", "TEST-[redacted]"), binding);

            assertEquals(List.of(FailureOutlook.PROMPT_SAFETY_REFUSED), round.outlooks);
            ReviewFailed failure = assertInstanceOf(ReviewFailed.class, round.outcomes.getFirst());
            assertEquals("harness-review", failure.phase());
            assertEquals("Harness review run failed: The vendor's safety filter rejected the review prompt"
                    + " [PROMPT_SAFETY_REFUSED]. Comment /review or select Re-run to try again."
                    + " (TEST-[redacted])", failure.error());
            assertFalse(failure.retryable());
            assertEquals(1, failure.attempt());
            assertFalse(failure.credentialRejected());
        }
    }

    @Test
    void quotingTheSafetyCauseInDetailDoesNotOfferRecovery() {
        fixture.results().accept(failed("AGENT_FAILED", "TEST-quoted PROMPT_SAFETY_REFUSED"), ROUND_ONE);

        ReviewFailed failure = assertInstanceOf(ReviewFailed.class, fixture.outcomes.getFirst());
        assertFalse(failure.error().contains("/review"));
        assertFalse(failure.error().contains("Re-run"));
    }
}
