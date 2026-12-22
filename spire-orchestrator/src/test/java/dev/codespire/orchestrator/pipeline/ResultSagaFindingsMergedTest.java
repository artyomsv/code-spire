package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.FindingsMerged;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;
import dev.codespire.orchestrator.review.restart.FailureOutlook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The merged answer of a review's separate agents through the saga (review agents 2b, Task 7): verified once and posted,
 * held from approving when an agent did not finish, failed when nothing finished or the policy says so, dropped when its
 * fan-out is already closed, and the fan-out closed only after the post was sent.
 */
class ResultSagaFindingsMergedTest extends AgentResultsFixture {

    private ResultSaga saga;
    private RuntimeException verifyFailure;
    /** The repository's account was disabled or removed: no SCM credential can be packed. */
    private boolean providerGone;

    @BeforeEach
    void saga() {
        saga = new ResultSaga() {
            // Recorded rather than run: its terminal path is ResultSagaRetryTest's subject.
            @Override
            void onReviewFailed(ReviewFailed e, FailureOutlook outlook) {
                failures.add(e);
                outlooks.add(outlook);
            }
        };
        saga.findings = HarnessSagaFakes.SILENT_FINDINGS;
        saga.preferenceFilter = HarnessSagaFakes.NO_PREFERENCES;
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded);
        saga.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                if (verifyFailure != null && command instanceof ActionCommand.VerifyFindings) {
                    throw verifyFailure;
                }
                // Qualified: CommandsEmitter has a field of the same name.
                ResultSagaFindingsMergedTest.this.commands.add(command);
            }
        };
        saga.timeline = HarnessSagaFakes.timeline(timelineLines);
        saga.threads = HarnessSagaFakes.silentThreads();
        saga.projection = projection;
        HarnessSagaFakes.wireRepository(saga);
        HarnessSagaFakes.wireCalls(saga);
        saga.verifyDeadlineSeconds = 1800;
        saga.agentResults = results;
        results.saga = saga;
        WorkerCredentials toggled = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return providerGone ? Optional.empty() : Optional.of("TEST-packed-scm");
            }
        };
        saga.workerCredentials = toggled;
        results.workerCredentials = toggled;
    }

    /** Review of PR #502, H-2: a post the saga skipped (no account) is no handoff, so the fan-out keeps the review. */
    @Test
    void aSkippedPostKeepsTheFanOutUntilTheProviderIsBack() {
        answerAll(List.of("security"));
        FindingsMerged merged = new FindingsMerged(REVIEW_ID, PR, COMMIT, 1, result(Severity.INFO, List.of()), List.of(),
                List.of("security"));
        providerGone = true;

        saga.on(merged);
        assertTrue(commands.stream().noneMatch(ActionCommand.PostComments.class::isInstance), "nothing was posted");
        assertFalse(fanOut.rows.isEmpty(), "and the fan-out still holds the paid review");
        providerGone = false;
        results.sweep(key(), NOW.plusSeconds(AgentFanOutStore.MERGE_LEASE_SECONDS));
        saga.on(merged);

        assertEquals(2, merges().size(), "the lapsed merge was sent again");
        assertEquals(1, commands.stream().filter(ActionCommand.PostComments.class::isInstance).count());
        assertTrue(fanOut.rows.isEmpty());
    }

    /** The agents were paid for, so a verify refused for want of a key posts their findings and says why. */
    @Test
    void aVerifyWithNoUsableKeyPostsUnverifiedAndClosesTheFanOut() {
        answerAll(List.of("security"));
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                return DefaultLlm.noUsableKey("TEST-provider");
            }
        };

        saga.on(new FindingsMerged(REVIEW_ID, PR, COMMIT, 1, result(Severity.MAJOR, List.of()), List.of(),
                List.of("security")));

        assertEquals(1, commands.stream().filter(ActionCommand.PostComments.class::isInstance).count());
        assertTrue(projection.statuses.isEmpty(), projection.statuses.toString());
        assertTrue(fanOut.rows.isEmpty());
    }

    @Test
    void theMergedResultIsVerifiedOnce() {
        ReviewResult merged = result(Severity.MAJOR, List.of());
        answerAll(List.of("correctness", "security"));

        saga.on(new FindingsMerged(REVIEW_ID, PR, COMMIT, 1, merged, List.of(), List.of("correctness", "security")));

        List<ActionCommand.VerifyFindings> verifies = commands.stream()
                .filter(ActionCommand.VerifyFindings.class::isInstance).map(ActionCommand.VerifyFindings.class::cast).toList();
        assertEquals(1, verifies.size());
        assertEquals(merged.findings(), verifies.getFirst().result().findings());
        assertTrue(fanOut.rows.isEmpty(), "the fan-out closes once the verify was sent");
    }

    /**
     * Review of PR #502, mole: the plan redelivered after the merge was handed to verify (the fan-out closed, the review
     * still reviewing) reopens nothing, sends nothing and fails nothing, with the spend cap reached too.
     */
    @Test
    void aPlanRedeliveredAfterTheHandOffReopensNothing() {
        answerAll(List.of("security"));
        saga.on(new FindingsMerged(REVIEW_ID, PR, COMMIT, 1, result(Severity.MAJOR, List.of()), List.of(),
                List.of("security")));
        int sentBefore = sent.size();
        spendRefused = true;

        results.planned(planned(List.of("security"), false));
        results.sweep(key(), NOW.plusSeconds(3600 + 3 * 900));

        assertTrue(fanOut.rows.isEmpty(), "nothing reopened");
        assertEquals(sentBefore, sent.size(), "nothing dispatched");
        assertTrue(failures.isEmpty(), "the review waits for its verification");
        assertEquals(1, merges().size());
        assertEquals(1, commands.stream().filter(ActionCommand.VerifyFindings.class::isInstance).count());
    }

    @Test
    void postWhatFinishedPostsAndHolds() {
        List<FailedAgent> failedAgents = List.of(new FailedAgent("tests", "no answer before the deadline"));
        answerAll(List.of("security", "tests"));

        saga.on(new FindingsMerged(REVIEW_ID, PR, COMMIT, 1, result(Severity.INFO, failedAgents), List.of(),
                List.of("security")));

        ActionCommand.PostComments post = assertInstanceOf(ActionCommand.PostComments.class, commands.getLast());
        assertEquals(failedAgents, post.findings().failedAgents());
        assertEquals(ReviewVerdict.APPROVE, post.assessment(), "the findings alone would approve");
        assertEquals(ReviewVerdict.COMMENT, post.verdict(), "but an agent did not finish");
        assertEquals(Boolean.FALSE, post.reviewerMayApprove());
    }

    @Test
    void failTheReviewPostsNothing() {
        policy(AgentFailurePolicy.FAIL_REVIEW);
        results.planned(planned(List.of("security", "tests"), false));
        results.answered(answer("security", 1));

        results.answered(failed("tests", 1, false));

        assertEquals(1, failures.size());
        assertEquals("agents", failures.getFirst().phase());
        assertEquals("tests: the call failed", failures.getFirst().error(), "a fixed category, never the worker's text");
        assertTrue(merges().isEmpty() && commands.stream().noneMatch(ActionCommand.PostComments.class::isInstance));
    }

    @Test
    void nothingFinishedFailsTheReview() {
        results.planned(planned(List.of("security", "tests"), false));

        results.answered(failed("security", 1, false));
        results.answered(failed("tests", 1, false));

        assertEquals(1, failures.size(), "an empty merge would read as a clean review");
        assertTrue(merges().isEmpty() && commands.stream().noneMatch(ActionCommand.PostComments.class::isInstance));
        assertTrue(fanOut.rows.isEmpty());
    }

    @Test
    void aMergeWithNothingReadableFailsTheReview() {
        answerAll(List.of("security"));

        saga.on(new FindingsMerged(REVIEW_ID, PR, COMMIT, 1, result(Severity.INFO,
                List.of(new FailedAgent("security", "its stored answer could not be read"))), List.of(), List.of()));

        assertEquals(1, failures.size());
        assertTrue(commands.stream().noneMatch(ActionCommand.PostComments.class::isInstance));
    }

    @Test
    void aClosedRowDropsARedeliveredMerge() {
        answerAll(List.of("security"));
        FindingsMerged merged = new FindingsMerged(REVIEW_ID, PR, COMMIT, 1, result(Severity.INFO, List.of()), List.of(),
                List.of("security"));
        saga.on(merged);
        int posts = commands.size();

        saga.on(merged);

        assertEquals(posts, commands.size(), "the second delivery finds no open fan-out and posts nothing");
        assertTrue(timelineLines.contains("dropped:FindingsMerged"), timelineLines.toString());
    }

    @Test
    void postThenClose() {
        answerAll(List.of("security"));
        verifyFailure = new IllegalStateException("TEST broker down");

        assertThrows(IllegalStateException.class, () -> saga.on(new FindingsMerged(REVIEW_ID, PR, COMMIT, 1,
                result(Severity.MAJOR, List.of()), List.of(), List.of("security"))));

        assertFalse(fanOut.rows.isEmpty(), "the row stays, so a redelivery posts the paid review");
    }

    /** Plans {@code agents} and answers each, so the merge was sent and the fan-out waits for its result. */
    private void answerAll(List<String> agents) {
        results.planned(planned(agents, false));
        agents.forEach(agent -> results.answered(answer(agent, 1)));
        assertEquals(1, merges().size());
    }

    private static ReviewResult result(Severity severity, List<FailedAgent> failedAgents) {
        Finding finding = new Finding("src/TEST.java", new LineRange(3, 3), severity, null, "TEST-" + severity, null)
                .withScenario("TEST a scenario").withAgent("security");
        return new ReviewResult(List.of(finding), "TEST-summary", null).withFailedAgents(failedAgents);
    }
}
