package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ContextAssembled;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import dev.codespire.orchestrator.review.run.HarnessReviewStart;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * The GenerateReview a ContextAssembled sends carries Max repository agents per review (Settings → General) and the
 * review's current run and the repository's depth (review agents increment 2b). A plain
 * unit test with the hand-written fakes of {@link HarnessSagaFakes}.
 */
class ResultSagaAgentsPackTest {

    private static final ContextAssembled CONTEXT =
            new ContextAssembled(REVIEW_ID, PR, COMMIT, "TEST-context-ref", Set.of(), Set.of());

    private final HarnessSagaProjection projection = new HarnessSagaProjection();
    private final List<ActionCommand> emitted = new ArrayList<>();
    private final List<RecordCommand> recorded = new ArrayList<>();
    private final List<String> timelineLines = new ArrayList<>();

    @Test
    void generateReviewCarriesTheSetting() {
        saga(1, 2).on(CONTEXT);

        ActionCommand.GenerateReview generate = assertInstanceOf(ActionCommand.GenerateReview.class, emitted.getLast());
        assertEquals(new ReviewAgents(1, ReviewDepth.ECONOMY, 2).withSeparateRuns(), generate.agents(),
                "this orchestrator holds separate runs, so it says so (review of PR #502, H-3)");
    }

    @Test
    void generateReviewCarriesTheCurrentRun() {
        saga(3, 2).on(CONTEXT);

        ActionCommand.GenerateReview generate = assertInstanceOf(ActionCommand.GenerateReview.class, emitted.getLast());
        assertEquals(new ReviewAgents(3, ReviewDepth.ECONOMY, 2).withSeparateRuns(), generate.agents());
    }

    /** The worker calls the model under the claims of the round that started afresh (artyomsv/code-spire#783). */
    @Test
    void generateReviewNamesItsClaimRound() {
        ResultSaga saga = saga(5, 2);
        saga.lifecycle = ClaimRoundFakes.startedAfresh(saga.lifecycle);
        saga.on(CONTEXT);

        assertEquals(ClaimRoundFakes.CLAIM_ROUND,
                assertInstanceOf(ActionCommand.GenerateReview.class, emitted.getLast()).claimRound());
    }

    /** Review agents 2b: the repository's "Review depth" (V130) rides on the GenerateReview. */
    @Test
    void depthComesFromTheRepository() {
        ResultSaga saga = saga(1, 4);
        saga.agentSettings = SagaRepositoryFakes.agentSettings(ReviewDepth.THOROUGH, AgentFailurePolicy.FAIL_REVIEW);

        saga.on(CONTEXT);

        ActionCommand.GenerateReview generate = assertInstanceOf(ActionCommand.GenerateReview.class, emitted.getLast());
        assertEquals(ReviewDepth.THOROUGH, generate.agents().depth());
    }

    /** The reviews already posted, as the runs fake reports them; unknown unless a test sets it. */
    private java.util.OptionalInt posted = java.util.OptionalInt.empty();

    /** Round-aware re-review: one review already posted makes this round 2, at the repository's threshold 3. */
    @Test
    void generateReviewCarriesTheReviewRound() {
        posted = java.util.OptionalInt.of(1);

        saga(2, 2).on(CONTEXT);

        ActionCommand.GenerateReview generate = assertInstanceOf(ActionCommand.GenerateReview.class, emitted.getLast());
        assertEquals(new dev.codespire.contract.review.ReviewRound(2, 3, dev.codespire.contract.review.ReviewRound.NEVER), generate.reviewRound());
    }

    /** An unreadable round sends none, and the worker keeps today's rule (Review Focus 3). */
    @Test
    void anUnreadableRoundSendsNone() {
        saga(2, 2).on(CONTEXT);

        ActionCommand.GenerateReview generate = assertInstanceOf(ActionCommand.GenerateReview.class, emitted.getLast());
        assertEquals(null, generate.reviewRound());
    }

    private ResultSaga saga(int run, int maxAgents) {
        ResultSaga saga = new ResultSaga();
        saga.harnessStart = new HarnessReviewStart() {
            @Override
            public Decision start(ContextAssembled event) {
                return new NotHarness();
            }
        };
        saga.findings = HarnessSagaFakes.SILENT_FINDINGS;
        saga.preferenceFilter = HarnessSagaFakes.NO_PREFERENCES;
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded);
        saga.commands = HarnessSagaFakes.commands(emitted);
        saga.timeline = HarnessSagaFakes.timeline(timelineLines);
        saga.threads = HarnessSagaFakes.silentThreads();
        saga.projection = projection;
        HarnessSagaFakes.wireRepository(saga);
        HarnessSagaFakes.wireCalls(saga);
        saga.maxAgents = SagaRepositoryFakes.maxAgents(maxAgents);
        saga.runs = new ReviewRuns() {
            // Round-aware re-review: the posted reviews this test sets; none by default, so today's rule.
            @Override
            public java.util.OptionalInt postedReviews(String reviewId) {
                return posted;
            }

            @Override
            public int currentRun(String reviewId) {
                return run;
            }

            // Overridden too: the real one opens a connection (the saga test fake gotcha).
            @Override
            public int roundOrUnknown(String reviewId) {
                return run;
            }
        };
        return saga;
    }
}
