package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.FindingsVerified;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The verify pass on the API path (review quality increment 7c): a review with a MINOR or higher finding sends
 * {@code VerifyFindings} instead of posting; {@code FindingsVerified} is charged as VERIFY and posts. A verify that may
 * not be paid for posts the review unverified, with a note. A harness outcome is never verified here.
 */
class ResultSagaVerifyTest {

    private final HarnessSagaProjection projection = new HarnessSagaProjection();
    private final List<ActionCommand> emitted = new ArrayList<>();
    private final List<RecordCommand> recorded = new ArrayList<>();
    private final List<String> timelineLines = new ArrayList<>();
    private final InMemoryVerifyPending pending = new InMemoryVerifyPending();

    /** What verifyThenPost holds before it sends the command, for a test that starts at the answer. */
    private void held(ReviewResult result) {
        pending.hold(new ReviewGenerated(REVIEW_ID, PR, COMMIT, result), 1, java.time.Instant.now().plusSeconds(1800));
    }

    private static Finding finding(Severity severity) {
        return new Finding("src/TEST.java", new LineRange(3, 3), severity, null, "TEST-" + severity, null);
    }

    private static ReviewGenerated generated(Finding... findings) {
        return new ReviewGenerated(REVIEW_ID, PR, COMMIT,
                new ReviewResult(List.of(findings), "TEST-summary", ModelUsage.of("TEST-model", 10, 5)));
    }

    @Test
    void aReviewWithAFindingToCheckIsVerifiedBeforeItPosts() {
        ReviewGenerated generated = generated(finding(Severity.MAJOR), finding(Severity.NIT));

        saga().on(generated);

        ActionCommand.VerifyFindings verify = assertInstanceOf(ActionCommand.VerifyFindings.class, emitted.getLast());
        assertEquals(generated.result(), verify.result());
        assertEquals("TEST-packed-llm", verify.llmCredential());
        assertEquals("TEST-packed-scm", verify.scmCredential());
        assertEquals(1, verify.run(), "the run that sent it");
        assertTrue(emitted.stream().noneMatch(ActionCommand.PostComments.class::isInstance), emitted.toString());
        assertEquals(List.of(ChargeKind.REVIEW), projection.charges.stream().map(c -> c.kind()).toList(),
                "the review call is charged at once");
    }

    @Test
    void onlyInfoAndNitsPostAtOnce() {
        saga().on(generated(finding(Severity.INFO), finding(Severity.NIT)));

        assertInstanceOf(ActionCommand.PostComments.class, emitted.getLast());
        assertTrue(emitted.stream().noneMatch(ActionCommand.VerifyFindings.class::isInstance), emitted.toString());
    }

    @Test
    void aRefusedCapPostsTheReviewUnverifiedWithANote() {
        ResultSaga saga = saga();
        saga.spendGate = new SpendGate() {
            @Override
            public Decision decide() {
                return Decision.of(CapRefusal.spendCapReached(5_000, 1_000));
            }
        };

        saga.on(generated(finding(Severity.MAJOR)));

        ActionCommand.PostComments post = assertInstanceOf(ActionCommand.PostComments.class, emitted.getLast());
        assertEquals(List.of("The findings were not verified: a spending cap refused the call."),
                post.findings().inputNotes());
        assertEquals(1, post.findings().findings().size(), "nothing is dropped unverified");
    }

    @Test
    void anUnspendableModelPostsTheReviewUnverified() {
        ResultSaga saga = saga();
        saga.workerLlmCredentials = new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId) {
                return DefaultLlm.notPriceable("TEST-model");
            }
        };

        saga.on(generated(finding(Severity.MAJOR)));

        ActionCommand.PostComments post = assertInstanceOf(ActionCommand.PostComments.class, emitted.getLast());
        assertEquals(List.of("The findings were not verified: the review's model may not be paid for now."),
                post.findings().inputNotes());
    }

    /**
     * With no SCM credential the verify call is skipped and the review goes on to its post, which needs the same
     * credential and reports the missing provider as it always has. The verify step never swallows the review.
     */
    @Test
    void noScmCredentialSkipsTheVerifyAndGoesOnToThePost() {
        ResultSaga saga = saga();
        saga.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.empty();
            }
        };

        saga.on(generated(finding(Severity.MAJOR)));

        assertTrue(emitted.stream().noneMatch(ActionCommand.VerifyFindings.class::isInstance), emitted.toString());
        assertTrue(timelineLines.contains("skipped:VerifyFindings"), timelineLines.toString());
        assertTrue(timelineLines.contains("skipped:PostComments"),
                "the post reports the missing provider: " + timelineLines);
    }

    @Test
    void theVerifiedFindingsAreChargedAsVerifyAndPosted() {
        ReviewResult verified = new ReviewResult(List.of(finding(Severity.MAJOR)), "TEST-summary",
                ModelUsage.of("TEST-model", 10, 5)).withVerifyDropped(2);

        held(verified);

        saga().on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, verified, List.of(), ModelUsage.of("TEST-model", 4, 1)));

        assertEquals(List.of(ChargeKind.VERIFY), projection.charges.stream().map(c -> c.kind()).toList());
        assertTrue(projection.charges.getFirst().callRef().endsWith("|VERIFY"), projection.charges.toString());
        ActionCommand.PostComments post = assertInstanceOf(ActionCommand.PostComments.class, emitted.getLast());
        assertEquals(2, post.findings().verifyDropped());
    }

    @Test
    void aVerifyThatPaidNothingIsNotCharged() {
        held(generated(finding(Severity.MAJOR)).result());

        saga().on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, generated(finding(Severity.MAJOR)).result(), List.of(),
                null));

        assertTrue(projection.charges.isEmpty(), projection.charges.toString());
        assertInstanceOf(ActionCommand.PostComments.class, emitted.getLast());
    }

    @Test
    void aStaleVerifyIsChargedButNotPosted() {
        saga().on(new FindingsVerified(REVIEW_ID, PR, "fedcba9876543210fedcba9876543210fedcba98", 1,
                generated(finding(Severity.MAJOR)).result(), List.of(), ModelUsage.of("TEST-model", 4, 1)));

        assertEquals(List.of(ChargeKind.VERIFY), projection.charges.stream().map(c -> c.kind()).toList(),
                "a paid call is charged even when its run was superseded");
        assertTrue(emitted.isEmpty(), emitted.toString());
    }

    /**
     * A replay of run 1's answer after run 2 started keeps run 1's charge key, so the ledger's ON CONFLICT dedupes it:
     * one call, one charge (H-2).
     */
    @Test
    void aReplayedAnswerKeepsItsRunsChargeKey() {
        ResultSaga saga = saga();
        FindingsVerified answer = new FindingsVerified(REVIEW_ID, PR, COMMIT, 1,
                generated(finding(Severity.MAJOR)).result(), List.of(), ModelUsage.of("TEST-model", 4, 1));

        saga.on(answer);
        saga.runs = runs(2);
        saga.on(answer);

        assertEquals(List.of(REVIEW_ID + "|" + COMMIT + "|VERIFY", REVIEW_ID + "|" + COMMIT + "|VERIFY"),
                projection.charges.stream().map(c -> c.callRef()).toList(),
                "the same key both times, so the ledger keeps one");
    }

    /** A re-run on the same commit never posts the earlier run's answer (H-2). */
    @Test
    void anEarlierRunsAnswerOnTheSameCommitIsNotPosted() {
        ResultSaga saga = saga();
        saga.runs = runs(2);

        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, generated(finding(Severity.MAJOR)).result(), List.of(),
                ModelUsage.of("TEST-model", 4, 1)));

        assertTrue(emitted.isEmpty(), emitted.toString());
        assertTrue(timelineLines.contains("dropped:FindingsVerified"), timelineLines.toString());
        assertEquals(1, projection.charges.size(), "still charged: the call was paid for");
    }

    private static dev.codespire.orchestrator.llm.ReviewRuns runs(int current) {
        return new dev.codespire.orchestrator.llm.ReviewRuns() {
            @Override
            public int currentRun(String reviewId) {
                return current;
            }

            @Override
            public int roundOrUnknown(String reviewId) {
                return current;
            }
        };
    }

    /** The answer before the deadline posts once, and the deadline then finds nothing to claim (H-1). */
    @Test
    void anAnswerBeforeTheDeadlineWins() {
        ResultSaga saga = saga();
        ReviewGenerated generated = generated(finding(Severity.MAJOR));

        saga.on(generated);
        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, generated.result(), List.of(), null));

        assertEquals(1, emitted.stream().filter(ActionCommand.PostComments.class::isInstance).count(), emitted.toString());
        assertTrue(pending.claimExpired(java.time.Instant.now().plusSeconds(100_000)).isEmpty(), "nothing left to sweep");
    }

    /**
     * A verify that never answers: the deadline posts the review unverified, and the late answer is charged but never
     * posted. Exactly one PostComments (H-1).
     */
    @Test
    void aLostAnswerPostsUnverifiedAtTheDeadlineAndALateAnswerIsNotPostedAgain() {
        ResultSaga saga = saga();
        ReviewGenerated generated = generated(finding(Severity.MAJOR));
        saga.on(generated);
        assertInstanceOf(ActionCommand.VerifyFindings.class, emitted.getLast());

        for (var expired : pending.claimExpired(java.time.Instant.now().plusSeconds(saga.verifyDeadlineSeconds + 1))) {
            saga.acceptVerifyDeadline(expired.run(), expired.generated());
        }
        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, generated.result(), List.of(),
                ModelUsage.of("TEST-model", 4, 1)));

        List<ActionCommand.PostComments> posts = emitted.stream().filter(ActionCommand.PostComments.class::isInstance)
                .map(ActionCommand.PostComments.class::cast).toList();
        assertEquals(1, posts.size(), emitted.toString());
        assertEquals(List.of("The findings were not verified: the verify call did not answer in time."),
                posts.getFirst().findings().inputNotes());
        assertTrue(projection.charges.stream().anyMatch(c -> c.kind() == ChargeKind.VERIFY), "the late call is charged");
    }

    /** Before the deadline nothing is claimed. */
    @Test
    void nothingIsSweptBeforeTheDeadline() {
        ResultSaga saga = saga();
        saga.on(generated(finding(Severity.MAJOR)));

        assertTrue(pending.claimExpired(java.time.Instant.now()).isEmpty());
        assertEquals(1, pending.size());
    }

    /** A deadline of an earlier run (a Re-run on the same commit) posts nothing. */
    @Test
    void anEarlierRunsDeadlinePostsNothing() {
        ResultSaga saga = saga();
        saga.runs = runs(2);

        saga.acceptVerifyDeadline(1, generated(finding(Severity.MAJOR)));

        assertTrue(emitted.isEmpty(), emitted.toString());
        assertTrue(timelineLines.contains("dropped:VerifyDeadline"), timelineLines.toString());
    }

    /** A redelivered answer posts nothing the second time. */
    @Test
    void aRedeliveredAnswerPostsOnce() {
        ResultSaga saga = saga();
        ReviewResult result = generated(finding(Severity.MAJOR)).result();
        held(result);
        FindingsVerified answer = new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, result, List.of(), null);

        saga.on(answer);
        saga.on(answer);

        assertEquals(1, emitted.stream().filter(ActionCommand.PostComments.class::isInstance).count(), emitted.toString());
    }

    /** A harness review checks its own findings (7b); its outcome is never sent to the verify call. */
    @Test
    void aHarnessOutcomeIsNeverVerifiedHere() {
        saga().acceptHarnessOutcome(generated(finding(Severity.MAJOR)));

        assertInstanceOf(ActionCommand.PostComments.class, emitted.getLast());
        assertTrue(emitted.stream().noneMatch(ActionCommand.VerifyFindings.class::isInstance), emitted.toString());
    }

    private ResultSaga saga() {
        ResultSaga saga = new ResultSaga();
        saga.findings = HarnessSagaFakes.SILENT_FINDINGS;
        saga.preferenceFilter = HarnessSagaFakes.NO_PREFERENCES;
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded);
        saga.commands = HarnessSagaFakes.commands(emitted);
        saga.timeline = HarnessSagaFakes.timeline(timelineLines);
        saga.threads = HarnessSagaFakes.silentThreads();
        saga.projection = projection;
        HarnessSagaFakes.wireRepository(saga);
        HarnessSagaFakes.wireCalls(saga);
        saga.verifyPending = pending;
        saga.verifyDeadlineSeconds = 1800;
        return saga;
    }
}
