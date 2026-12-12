package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.orchestrator.TestRepositoryProjection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A change of the pull request's target branch starts the round count again (round-aware re-review slice 4), over
 * {@link IntegrationSagaFixture}'s fakes. The event's target branch is {@code main}.
 */
class IntegrationSagaRetargetTest extends IntegrationSagaFixture {

    private static final String REVIEW = "review::acme/web#412";

    private void receive(IntegrationSaga saga) {
        saga.onRepository(pr("acc-1", "alice"), TestRepositoryProjection.REPOSITORY_ID);
    }

    @Test
    void theFirstEventRecordsTheBranchAndNeverResets() {
        receive(sagaWith(policyMode(false), provider(List.of())));

        assertEquals("main", roundTargetBranch);
        assertTrue(roundResets.isEmpty(), roundResets.toString());
        assertEquals("OPENED", request().trigger());
    }

    @Test
    void aChangedTargetResetsWithTheRetargetTrigger() {
        roundTargetBranch = "develop";

        receive(sagaWith(policyMode(false), provider(List.of())));

        assertEquals(RecordCommand.RequestReview.TRIGGER_RETARGET, request().trigger());
        assertEquals(List.of(REVIEW + ":main"), roundResets);
    }

    /** A target change with no push is declined as a known head, and its reset must still make the next push round 1. */
    @Test
    void aDeclinedRetargetStillResets() {
        roundTargetBranch = "develop";

        receive(sagaWith(policyMode(false), provider(List.of()), List.of()));

        assertEquals(List.of(REVIEW + ":main"), roundResets);
    }

    @Test
    void theSameTargetKeepsTheTriggerAndTheCount() {
        roundTargetBranch = "main";

        receive(sagaWith(policyMode(false), provider(List.of())));

        assertEquals("OPENED", request().trigger());
        assertTrue(roundResets.isEmpty(), roundResets.toString());
    }

    /** Observe-only admits no run, so it neither records nor resets. */
    @Test
    void observeOnlyLeavesTheRoundCountAlone() {
        roundTargetBranch = "develop";

        receive(sagaWith(policyMode(true), provider(List.of())));

        assertEquals("develop", roundTargetBranch);
        assertTrue(roundResets.isEmpty(), roundResets.toString());
    }

    private RecordCommand.RequestReview request() {
        return handledCommands.stream().filter(RecordCommand.RequestReview.class::isInstance)
                .map(RecordCommand.RequestReview.class::cast).findFirst()
                .orElseThrow(() -> new AssertionError("no RequestReview: " + handledCommands));
    }
}
