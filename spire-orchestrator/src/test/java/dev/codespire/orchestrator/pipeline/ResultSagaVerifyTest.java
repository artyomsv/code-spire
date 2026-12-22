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
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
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
        reRun(saga);
        saga.on(answer);

        assertEquals(List.of(REVIEW_ID + "|" + COMMIT + "|VERIFY", REVIEW_ID + "|" + COMMIT + "|VERIFY"),
                projection.charges.stream().map(c -> c.callRef()).toList(),
                "the same key both times, so the ledger keeps one");
    }

    /** A re-run on the same commit never posts the earlier run's answer (H-2). */
    @Test
    void anEarlierRunsAnswerOnTheSameCommitIsNotPosted() {
        ResultSaga saga = saga();
        reRun(saga);

        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, generated(finding(Severity.MAJOR)).result(), List.of(),
                ModelUsage.of("TEST-model", 4, 1)));

        assertTrue(emitted.isEmpty(), emitted.toString());
        assertTrue(timelineLines.contains("dropped:FindingsVerified"), timelineLines.toString());
        assertEquals(1, projection.charges.size(), "still charged: the call was paid for");
    }

    /** A forced re-run on the same commit: the history and the count both say run 2. */
    private void reRun(ResultSaga saga) {
        loadedRound = 2;
        saga.runs = runs(2);
    }

    private static dev.codespire.orchestrator.llm.ReviewRuns runs(int current) {
        return new dev.codespire.orchestrator.llm.NoRoundRuns() {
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

    private static final java.time.Instant LATE = java.time.Instant.now().plusSeconds(100_000);

    private long posts() {
        return emitted.stream().filter(ActionCommand.PostComments.class::isInstance).count();
    }

    private ActionCommand.PostComments lastPost() {
        return emitted.stream().filter(ActionCommand.PostComments.class::isInstance)
                .map(ActionCommand.PostComments.class::cast).reduce((a, b) -> b).orElseThrow();
    }

    /** The real sweeper over this test's store and saga, with a round lock that runs the work on the caller. */
    private VerifyDeadlineSweeper sweeper(ResultSaga saga) {
        VerifyDeadlineSweeper sweeper = new VerifyDeadlineSweeper();
        sweeper.pending = pending;
        sweeper.saga = saga;
        sweeper.rounds = new dev.codespire.orchestrator.review.run.ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, java.util.function.Supplier<T> work) {
                return work.get();
            }
        };
        return sweeper;
    }

    private static FindingsVerified answer(ReviewGenerated generated) {
        return new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, generated.result(), List.of(),
                ModelUsage.of("TEST-model", 4, 1));
    }

    /** The answer before the deadline posts once, and its obligation is gone: a later sweep posts nothing (H-1). */
    @Test
    void anAnswerBeforeTheDeadlineWins() {
        ResultSaga saga = saga();
        ReviewGenerated generated = generated(finding(Severity.MAJOR));

        saga.on(generated);
        saga.on(answer(generated));
        sweeper(saga).sweep(LATE);

        assertEquals(1, posts(), emitted.toString());
        assertEquals(0, pending.size());
    }

    /**
     * A verify that never answers: the sweep posts the review unverified at the deadline, and the late answer is
     * charged but never posted. One post, one VERIFY charge (H-1).
     */
    @Test
    void aLostAnswerPostsUnverifiedAtTheDeadlineAndALateAnswerIsNotPostedAgain() {
        ResultSaga saga = saga();
        ReviewGenerated generated = generated(finding(Severity.MAJOR));
        saga.on(generated);
        assertInstanceOf(ActionCommand.VerifyFindings.class, emitted.getLast());

        sweeper(saga).sweep(LATE);
        saga.on(answer(generated));

        assertEquals(1, posts(), emitted.toString());
        assertEquals(List.of("The findings were not verified: the verify call did not answer in time."),
                lastPost().findings().inputNotes());
        assertEquals(1, projection.charges.stream().filter(c -> c.kind() == ChargeKind.VERIFY).count(),
                "the late call is charged once");
        assertEquals(0, pending.size());
    }

    @Test
    void nothingIsSweptBeforeTheDeadline() {
        ResultSaga saga = saga();
        saga.on(generated(finding(Severity.MAJOR)));

        sweeper(saga).sweep(java.time.Instant.now());

        assertEquals(0, posts(), emitted.toString());
        assertEquals(1, pending.size());
    }

    /**
     * A crash after the deadline claimed the row and before it posted: nothing was sent, the row is still there, and a
     * fresh sweeper posts it once its lease ends (H-1, round 2).
     */
    @Test
    void aCrashBetweenTheDeadlineClaimAndThePostIsPostedByTheNextSweep() {
        ResultSaga saga = saga();
        saga.on(generated(finding(Severity.MAJOR)));

        pending.claimDue(LATE, LATE.plusSeconds(ResultSaga.VERIFY_POST_LEASE_SECONDS)); // the claim, then the crash
        sweeper(saga).sweep(LATE);
        assertEquals(0, posts(), "still leased: " + emitted);

        sweeper(saga).sweep(LATE.plusSeconds(ResultSaga.VERIFY_POST_LEASE_SECONDS + 1));

        assertEquals(1, posts(), emitted.toString());
        assertEquals(List.of("The findings were not verified: the verify call did not answer in time."),
                lastPost().findings().inputNotes());
        assertEquals(0, pending.size());
    }

    /** The answer won, but its post failed to send: the obligation stays, and the sweep posts the verified result. */
    @Test
    void anAnswersFailedSendIsPostedAgainAfterItsLease() {
        ResultSaga saga = saga();
        ReviewGenerated generated = generated(finding(Severity.MAJOR));
        saga.on(generated);
        boolean[] failed = {false};
        saga.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                if (command instanceof ActionCommand.PostComments && !failed[0]) {
                    failed[0] = true;
                    throw new IllegalStateException("TEST-broker-down");
                }
                emitted.add(command);
            }
        };
        ReviewResult verified = generated.result().withVerifyDropped(0);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> saga.on(
                new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, verified, List.of(), null)));
        assertEquals(VerifyPendingStore.Winner.ANSWER, pending.winnerOf(REVIEW_ID, COMMIT, 1), "the obligation stays");

        sweeper(saga).sweep(LATE);

        assertEquals(1, posts(), emitted.toString());
        assertTrue(lastPost().findings().inputNotes().isEmpty(), "the verified result, not an unverified one");
        assertEquals(0, pending.size());
    }

    /** The deadline won, but its post failed to send: the row stays, and the next sweep after the lease posts it. */
    @Test
    void aDeadlinePostThatFailsToSendIsPostedAgain() {
        ResultSaga saga = saga();
        saga.on(generated(finding(Severity.MAJOR)));
        boolean[] failed = {false};
        saga.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                if (command instanceof ActionCommand.PostComments && !failed[0]) {
                    failed[0] = true;
                    throw new IllegalStateException("TEST-broker-down");
                }
                emitted.add(command);
            }
        };

        sweeper(saga).sweep(LATE);
        assertEquals(0, posts(), emitted.toString());
        assertEquals(1, pending.size(), "the obligation stays after a failed send");

        sweeper(saga).sweep(LATE.plusSeconds(ResultSaga.VERIFY_POST_LEASE_SECONDS + 1));

        assertEquals(1, posts(), emitted.toString());
        assertEquals(0, pending.size());
    }

    /** The deadline claimed first; an answer arriving before its post is not posted, and the sweep posts once. */
    @Test
    void anAnswerAfterTheDeadlineClaimedIsNotPosted() {
        ResultSaga saga = saga();
        ReviewGenerated generated = generated(finding(Severity.MAJOR));
        saga.on(generated);
        pending.claimDue(LATE, LATE.plusSeconds(ResultSaga.VERIFY_POST_LEASE_SECONDS));

        saga.on(answer(generated));
        assertEquals(0, posts(), emitted.toString());
        sweeper(saga).sweep(LATE.plusSeconds(ResultSaga.VERIFY_POST_LEASE_SECONDS + 1));

        assertEquals(1, posts(), emitted.toString());
    }

    /** An earlier run's obligation (a Re-run on the same commit) posts nothing and is cleared. */
    @Test
    void anEarlierRunsObligationPostsNothing() {
        ResultSaga saga = saga();
        saga.on(generated(finding(Severity.MAJOR)));
        reRun(saga);

        sweeper(saga).sweep(LATE);

        assertEquals(0, posts(), emitted.toString());
        assertTrue(timelineLines.contains("dropped:VerifyPost"), timelineLines.toString());
        assertEquals(0, pending.size());
    }

    /** A redelivered answer after its post completed posts nothing. */
    @Test
    void aRedeliveredAnswerPostsOnce() {
        ResultSaga saga = saga();
        ReviewGenerated generated = generated(finding(Severity.MAJOR));
        saga.on(generated);

        saga.on(answer(generated));
        saga.on(answer(generated));

        assertEquals(1, posts(), emitted.toString());
    }

    /** A harness review checks its own findings (7b); its outcome is never sent to the verify call. */
    @Test
    void aHarnessOutcomeIsNeverVerifiedHere() {
        saga().acceptHarnessOutcome(generated(finding(Severity.MAJOR)));

        assertInstanceOf(ActionCommand.PostComments.class, emitted.getLast());
        assertTrue(emitted.stream().noneMatch(ActionCommand.VerifyFindings.class::isInstance), emitted.toString());
    }

    /** The round of the review's loaded history. */
    private int loadedRound = 1;

    private ResultSaga saga() {
        ResultSaga saga = new ResultSaga();
        saga.findings = HarnessSagaFakes.SILENT_FINDINGS;
        saga.preferenceFilter = HarnessSagaFakes.NO_PREFERENCES;
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded, () -> loadedRound);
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
