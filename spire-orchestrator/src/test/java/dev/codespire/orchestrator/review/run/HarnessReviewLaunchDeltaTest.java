package dev.codespire.orchestrator.review.run;

import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.review.ReviewRunBinding;
import org.junit.jupiter.api.Test;

import java.util.OptionalInt;

import static dev.codespire.orchestrator.review.run.HarnessLaunchFixture.CURRENT_RUN;
import static dev.codespire.orchestrator.review.run.HarnessLaunchFixture.prepared;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The launch writes the delta command only from round 2, reading the round itself (round-aware re-review, slice 2).
 * The fixture overrides both round reads, so a missing one cannot pass as "no round".
 */
class HarnessReviewLaunchDeltaTest {

    private static final String PRIOR = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    private final HarnessLaunchFixture fixture = new HarnessLaunchFixture();

    private String promptWith(OptionalInt posted) {
        fixture.postedReviews = posted;
        HarnessReviewPrepared prepared = prepared(ReviewRunBinding.Kind.REVIEW, CURRENT_RUN).withDeltaFrom(PRIOR);
        fixture.launch().launch(prepared);
        return fixture.dispatched.getFirst().prompt();
    }

    @Test
    void roundTwoUsesTheReportedDelta() {
        String prompt = promptWith(OptionalInt.of(1));
        assertTrue(prompt.contains("  git diff " + PRIOR + " HEAD\n"), prompt);
        assertFalse(prompt.contains(RoundPrompts.SEVERITY), prompt);
    }

    @Test
    void roundOneIgnoresAReportedDelta() {
        String prompt = promptWith(OptionalInt.of(0));
        assertFalse(prompt.contains("git diff " + PRIOR), prompt);
        assertTrue(prompt.contains("The change under review is:\n  git diff $(git merge-base"), prompt);
    }

    @Test
    void noRoundIgnoresAReportedDelta() {
        String prompt = promptWith(OptionalInt.empty());
        assertFalse(prompt.contains("git diff " + PRIOR), prompt);
        assertFalse(prompt.contains(RoundPrompts.SEVERITY), prompt);
    }

    @Test
    void roundThreeAddsTheSeveritySentence() {
        String prompt = promptWith(OptionalInt.of(2));
        assertTrue(prompt.contains(RoundPrompts.SEVERITY), prompt);
        assertTrue(prompt.contains("  git diff " + PRIOR + " HEAD\n"), prompt);
    }

    /** Severity ladder: from the Blocker threshold the agent gets that threshold's sentence, not the Major one. */
    @Test
    void theBlockerThresholdHasItsOwnSentence() {
        fixture.blockersFrom = 4;
        String prompt = promptWith(OptionalInt.of(3));
        assertTrue(prompt.contains(RoundPrompts.BLOCKERS_ONLY), prompt);
        assertFalse(prompt.contains(RoundPrompts.SEVERITY), prompt);
    }
}
