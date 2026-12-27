package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ContextAssembled;
import dev.codespire.contract.event.IntegrationEvent.FindingsVerified;
import dev.codespire.contract.event.IntegrationEvent.FollowUpGenerated;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.DefaultLlm;
import dev.codespire.orchestrator.llm.InMemoryKeyUse;
import dev.codespire.orchestrator.llm.NoRoundRuns;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.review.run.HarnessReviewStart;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One key for each round, through {@link ResultSaga}: each paid call asks for its round's key, its charge names the key
 * its answer names (the round's for an older worker), and no key is recorded for a round that cannot be read;
 * a provider with no key left ends the review {@code refused} at the review call, and posts it unverified at verify; and
 * a failure to generate has the round's key checked. The round is 2, so a slot without its run cannot pass.
 */
class ResultSagaRoundKeyTest {

    private static final UUID ROUND_KEY = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
    private static final UUID REPLY_KEY = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
    private static final UUID FIRST_PAYER = UUID.fromString("00000000-0000-4000-8000-0000000000b3");
    private static final String ROUND = CallRefs.reviewSlot(COMMIT, 2);
    private static final ModelUsage USAGE = ModelUsage.of("TEST-model", 10, 5);

    private final HarnessSagaProjection projection = new HarnessSagaProjection();
    private final List<RecordCommand> recorded = new ArrayList<>();
    private final List<ActionCommand> emitted = new ArrayList<>();
    private final List<String> timelineLines = new ArrayList<>();
    private final List<String> resolved = new ArrayList<>();
    private final RecordingKeyFeedback feedback = new RecordingKeyFeedback();
    private final InMemoryKeyUse keyUse = new InMemoryKeyUse();
    private DefaultLlm llm = DefaultLlm.spendable("TEST-packed-llm", "TEST-model");
    /** The ledger's count of the round, {@link ReviewRuns#UNKNOWN_RUN} when it cannot be read. */
    private int round = 2;
    /** The round of the review's loaded history. */
    private int loadedRound = 2;
    private ResultSaga saga;

    @BeforeEach
    void saga() {
        saga = new ResultSaga();
        saga.findings = HarnessSagaFakes.SILENT_FINDINGS;
        saga.preferenceFilter = HarnessSagaFakes.NO_PREFERENCES;
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded, () -> loadedRound);
        saga.commands = HarnessSagaFakes.commands(emitted);
        saga.timeline = HarnessSagaFakes.timeline(timelineLines);
        saga.threads = HarnessSagaFakes.silentThreads();
        saga.projection = projection;
        HarnessSagaFakes.wireRepository(saga);
        HarnessSagaFakes.wireCalls(saga);
        saga.verifyDeadlineSeconds = 1800;
        saga.keyUse = keyUse;
        saga.keyFeedback = feedback;
        saga.workerLlmCredentials = resolving();
        saga.runs = theRound();
        saga.harnessStart = new HarnessReviewStart() {
            // These repositories review on the API; the real one reads the repository from a database.
            @Override
            public Decision start(ContextAssembled event) {
                return new NotHarness();
            }
        };
        saga.reviewPolicy = new ReviewPolicy() {
            // Read on every failure; the real one opens a database.
            @Override
            public int maxAttempts() {
                return 1;
            }
        };
    }

    private WorkerLlmCredentials resolving() {
        return new WorkerLlmCredentials() {
            @Override
            public DefaultLlm resolveForReview(String reviewId, String keySlot) {
                resolved.add(reviewId + "|" + keySlot);
                return llm;
            }
        };
    }

    private NoRoundRuns theRound() {
        return new NoRoundRuns() {
            @Override
            public int currentRun(String reviewId) {
                return round == ReviewRuns.UNKNOWN_RUN ? ReviewRuns.FIRST_RUN : round; // the guess of the real one
            }

            // The real one opens a database.
            @Override
            public int roundOrUnknown(String reviewId) {
                return round;
            }
        };
    }

    // ---- which key --------------------------------------------------------------

    @Test
    void theReviewAndItsVerifyAskForTheRoundsKey() {
        saga.on(contextAssembled());
        saga.on(generated(null));

        assertInstanceOf(ActionCommand.GenerateReview.class, emitted.getFirst());
        assertInstanceOf(ActionCommand.VerifyFindings.class, emitted.getLast());
        assertEquals(List.of(REVIEW_ID + "|" + ROUND, REVIEW_ID + "|" + ROUND), resolved);
    }

    @Test
    void everyChargeOfTheRoundNamesTheRoundsKey() {
        keyUse.record(REVIEW_ID, ROUND, ROUND_KEY);

        saga.on(generated(USAGE));
        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 2, generated(null).result(), List.of(), USAGE));

        assertEquals(Map.of(ChargeKind.REVIEW, ROUND_KEY.toString(), ChargeKind.RECONCILE, ROUND_KEY.toString(),
                ChargeKind.VERIFY, ROUND_KEY.toString()), keysByKind());
    }

    /** A reply has a slot of its own, and so may be paid with another key than the round. */
    @Test
    void aReplysChargeNamesTheReplysKey() {
        keyUse.record(REVIEW_ID, ROUND, ROUND_KEY);
        keyUse.record(REVIEW_ID, CallRefs.followUpSlot("TEST-thread", "TEST-comment"), REPLY_KEY);

        saga.on(new FollowUpGenerated(REVIEW_ID, new ThreadRef("TEST-thread"), "TEST-answer", USAGE, "TEST-comment"));

        assertEquals(Map.of(ChargeKind.FOLLOWUP, REPLY_KEY.toString()), keysByKind());
    }

    /**
     * The round moved on to another key while the calls were out, or the worker answered from its store: the key each
     * answer names is the one that paid, and the round's is not.
     */
    @Test
    void aChargeNamesTheKeyItsAnswerNamesAndNotTheRounds() {
        keyUse.record(REVIEW_ID, ROUND, ROUND_KEY);
        keyUse.record(REVIEW_ID, CallRefs.followUpSlot("TEST-thread", "TEST-comment"), REPLY_KEY);
        ModelUsage paid = USAGE.withPaidBy(FIRST_PAYER.toString());
        ReviewResult result = new ReviewResult(List.of(), "TEST-summary", paid);

        saga.on(new ReviewGenerated(REVIEW_ID, PR, COMMIT, result, List.of(), paid));
        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 2, result, List.of(), paid));
        saga.on(new FollowUpGenerated(REVIEW_ID, new ThreadRef("TEST-thread"), "TEST-answer", paid, "TEST-comment"));

        assertEquals(Map.of(ChargeKind.REVIEW, FIRST_PAYER.toString(), ChargeKind.RECONCILE, FIRST_PAYER.toString(),
                ChargeKind.VERIFY, FIRST_PAYER.toString(), ChargeKind.FOLLOWUP, FIRST_PAYER.toString()), keysByKind());
    }

    // ---- which run ---------------------------------------------------------------

    /**
     * Run 1's answer arrives again after run 2 started on the same commit. Under run 2's slot the ledger would accept
     * it as a second call, and the same key would pay twice.
     */
    @Test
    void anEarlierRunsAnswerIsChargedToThatRunAndPostsNothing() {
        ModelUsage paid = USAGE.withPaidBy(FIRST_PAYER.toString()).withRun(1);

        saga.on(new ReviewGenerated(REVIEW_ID, PR, COMMIT, generated(null).result(), List.of(), paid).withRun(1));

        assertEquals(List.of(CallRefs.of(REVIEW_ID, COMMIT, ChargeKind.REVIEW),
                CallRefs.of(REVIEW_ID, COMMIT, ChargeKind.RECONCILE)), chargedRefs());
        assertTrue(emitted.isEmpty(), emitted.toString());
        assertTrue(timelineLines.contains("dropped:ReviewGenerated"), timelineLines.toString());
    }

    /** Run 2 was answered from the worker's store: it is this run's answer to post, and no new call to charge. */
    @Test
    void aStoredCallKeepsItsRunWhenALaterRunIsAnsweredWithIt() {
        ReviewResult stored = new ReviewResult(generated(null).result().findings(), "TEST-summary", USAGE.withRun(1));

        saga.on(new ReviewGenerated(REVIEW_ID, PR, COMMIT, stored, List.of(), USAGE.withRun(2)).withRun(2));
        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 2, stored, List.of(), USAGE.withRun(1)));

        assertEquals(List.of(CallRefs.of(REVIEW_ID, COMMIT, ChargeKind.REVIEW),
                CallRefs.of(REVIEW_ID, ROUND, ChargeKind.RECONCILE),
                CallRefs.of(REVIEW_ID, COMMIT, ChargeKind.VERIFY)), chargedRefs());
        assertInstanceOf(ActionCommand.VerifyFindings.class, emitted.getFirst());
    }

    @Test
    void anAnswerThatNamesNoRunIsChargedToTheCurrentOneAndPosted() {
        saga.on(generated(null));

        assertEquals(List.of(CallRefs.of(REVIEW_ID, ROUND, ChargeKind.REVIEW)), chargedRefs());
        assertInstanceOf(ActionCommand.VerifyFindings.class, emitted.getFirst());
    }

    /**
     * Run 2 is reviewing the same head when run 1's answers come again, and the count of the runs cannot be read. The
     * loaded history knows the round, so run 1 is not taken for run 2.
     */
    @Test
    void anUnreadableCountStillDropsAnEarlierRunsAnswers() {
        round = ReviewRuns.UNKNOWN_RUN;
        saga.verifyPending.hold(generated(null), 1, Instant.now().plusSeconds(1800));

        saga.on(generated(null).withRun(1));
        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, generated(null).result(), List.of(), null));

        assertTrue(emitted.isEmpty(), emitted.toString());
        assertTrue(timelineLines.containsAll(List.of("dropped:ReviewGenerated", "dropped:FindingsVerified")),
                timelineLines.toString());
    }

    /**
     * A forced re-run on the same head is asked for right after the answer passed its check. It waits for the round
     * lock, so run 1's findings are sent for verification under run 1 and never under run 2.
     */
    @Test
    void aReRunWaitsUntilAnAcceptedAnswerIsSentForVerification() {
        reRunAfterEachStateRead();

        saga.on(generated(null).withRun(1));

        assertEquals(1, assertInstanceOf(ActionCommand.VerifyFindings.class, emitted.getFirst()).run());
        assertEquals(List.of(1), roundsAtEmit);
        assertEquals(2, loadedRound, "the re-run starts once the answer's work is done");
    }

    /** The same for the verified answer: a post inside run 2 would carry run 2's token. */
    @Test
    void aReRunWaitsUntilAVerifiedAnswerIsPosted() {
        reRunAfterEachStateRead();
        saga.verifyPending.hold(generated(null), 1, Instant.now().plusSeconds(1800));

        saga.on(new FindingsVerified(REVIEW_ID, PR, COMMIT, 1, generated(null).result(), List.of(), null));

        assertInstanceOf(ActionCommand.PostComments.class, emitted.getFirst());
        assertEquals(List.of(1), roundsAtEmit);
        assertEquals(2, loadedRound, "the re-run starts once the answer's work is done");
    }

    private final List<Integer> roundsAtEmit = new ArrayList<>();
    private boolean roundLockHeld;
    private boolean reRunWaits;

    /** Run 1 is current, and a forced re-run is asked for after every read of the review's state. */
    private void reRunAfterEachStateRead() {
        round = 1;
        loadedRound = 1;
        saga.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                roundsAtEmit.add(loadedRound);
                ResultSagaRoundKeyTest.this.emitted.add(command);
            }
        };
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded, () -> {
            int read = loadedRound;
            askForReRun();
            return read;
        });
        saga.earlierRuns = HarnessSagaFakes.earlierRuns(saga, new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                roundLockHeld = true;
                T done = work.get();
                roundLockHeld = false;
                if (reRunWaits) {
                    askForReRun();
                }
                return done;
            }
        });
    }

    /** As the real one: it takes the round lock before it starts the next round. */
    private void askForReRun() {
        if (roundLockHeld) {
            reRunWaits = true;
            return;
        }
        round = 2;
        loadedRound = 2;
    }

    /** The current run's own answer needs no count to be accepted: a paid review is posted rather than lost. */
    @Test
    void anUnreadableCountDropsNothingOfTheCurrentRun() {
        round = ReviewRuns.UNKNOWN_RUN;

        saga.on(generated(null).withRun(2));

        assertInstanceOf(ActionCommand.PostComments.class, emitted.getFirst());
        assertEquals(List.of(CallRefs.of(REVIEW_ID, ROUND, ChargeKind.REVIEW)), chargedRefs());
    }

    private List<String> chargedRefs() {
        return projection.charges.stream().map(ChargeCall::callRef).toList();
    }

    // ---- a round that cannot be read ---------------------------------------------

    /** Run 1 is only the guess: its slot can hold the key of a call that is still out. */
    @Test
    void anUnreadableRoundAsksForNoKeyAndEndsTheReviewRefused() {
        round = ReviewRuns.UNKNOWN_RUN;

        saga.on(contextAssembled());

        assertTrue(resolved.isEmpty(), resolved.toString());
        assertTrue(emitted.isEmpty(), emitted.toString());
        assertEquals("refused", projection.statuses.getLast());
        assertTrue(projection.notes.getLast().contains("Press Re-run"), projection.notes.toString());
    }

    @Test
    void anUnreadableRoundAtVerifyPostsThePaidReviewUnverified() {
        round = ReviewRuns.UNKNOWN_RUN;

        saga.on(generated(null));

        assertTrue(resolved.isEmpty(), resolved.toString());
        ActionCommand.PostComments post = assertInstanceOf(ActionCommand.PostComments.class, emitted.getFirst());
        assertEquals(List.of("The findings were not verified: the review's run number could not be read."),
                post.findings().inputNotes());
    }

    /** A call sent before the pool paid for reviews has no recorded key; it was paid for all the same. */
    @Test
    void aRoundWithNoRecordedKeyIsChargedWithoutOne() {
        saga.on(generated(null));

        assertEquals(1, projection.charges.size());
        assertNull(projection.charges.getFirst().credentialRef());
    }

    // ---- no key left ------------------------------------------------------------

    @Test
    void noUsableKeyAtTheReviewCallEndsTheReviewRefused() {
        llm = DefaultLlm.noUsableKey("TEST-provider");

        saga.on(contextAssembled());

        assertTrue(emitted.isEmpty(), emitted.toString());
        assertEquals("refused", projection.statuses.getLast());
        assertTrue(projection.notes.getLast().contains("TEST-provider"), projection.notes.toString());
        assertTrue(timelineLines.contains("refused:GenerateReview"), timelineLines.toString());
        assertEquals(List.of(new RecordCommand.RecordFailure(COMMIT, "GenerateReview", false)), recorded,
                "the aggregate leaves REVIEWING");
    }

    /** Refused, never failed: only a terminal failure schedules an automatic restart, and a reset can be weeks away. */
    @Test
    void aSpentKeyBudgetEndsTheReviewRefusedAndSchedulesNoRestart() {
        llm = DefaultLlm.keyBudgetReached("TEST-provider", Instant.parse("2027-01-01T00:00:00Z"));

        saga.on(contextAssembled());

        assertTrue(emitted.isEmpty(), emitted.toString());
        assertEquals("refused", projection.statuses.getLast());
        assertEquals("No API key of LLM provider 'TEST-provider' can be used now, and at least one has reached its budget."
                + " The first budget starts again on 2027-01-01 00:00 UTC. Raise a budget to continue. Budgets are in Settings → AI providers.",
                projection.notes.getLast());
        assertTrue(projection.terminalFailures.isEmpty(), projection.terminalFailures.toString());
        assertEquals(List.of(new RecordCommand.RecordFailure(COMMIT, "GenerateReview", false)), recorded);
    }

    /** The review's own cost can spend the budget, so this is the common case: what was paid for is posted. */
    @Test
    void aSpentKeyBudgetAtVerifyPostsTheReviewUnverified() {
        saga.on(contextAssembled());
        emitted.clear();
        llm = DefaultLlm.keyBudgetReached("TEST-provider", Instant.parse("2027-01-01T00:00:00Z"));

        saga.on(generated(null));

        assertEquals(1, emitted.size(), emitted.toString());
        ActionCommand.PostComments post = assertInstanceOf(ActionCommand.PostComments.class, emitted.getFirst());
        assertEquals(List.of("The findings were not verified: the review's provider has no API key that can pay now."),
                post.findings().inputNotes());
        assertTrue(projection.statuses.isEmpty(), "not refused: " + projection.statuses);
    }

    /** The round's only key was refused between the review call and its verify: the paid review is posted, not lost. */
    @Test
    void noUsableKeyAtVerifyPostsTheReviewUnverifiedAndSaysWhy() {
        saga.on(contextAssembled());
        emitted.clear();
        llm = DefaultLlm.noUsableKey("TEST-provider");

        saga.on(generated(null));

        assertEquals(1, emitted.size(), emitted.toString());
        ActionCommand.PostComments post = assertInstanceOf(ActionCommand.PostComments.class, emitted.getFirst());
        assertEquals(1, post.findings().findings().size(), "nothing is dropped unverified");
        assertEquals(List.of("The findings were not verified: the review's provider has no API key that can pay now."),
                post.findings().inputNotes());
        assertTrue(projection.statuses.isEmpty(), "not refused: " + projection.statuses);
    }

    /** The older causes keep their path: skipped with a note, and the review stays open. */
    @Test
    void anOlderRefusalIsStillSkippedAndNotRefused() {
        llm = DefaultLlm.noDefaultProvider();

        saga.on(contextAssembled());

        assertTrue(timelineLines.contains("skipped:GenerateReview"), timelineLines.toString());
        assertTrue(projection.statuses.isEmpty(), projection.statuses.toString());
        assertTrue(recorded.isEmpty(), recorded.toString());
    }

    // ---- a failed call ------------------------------------------------------------

    @Test
    void aFailureToGenerateHasTheRoundsKeyChecked() {
        saga.on(failed("generate", COMMIT));

        assertEquals(List.of(REVIEW_ID + "|" + ROUND), feedback.asked);
        assertEquals(1, projection.terminalFailures.size(), "and the failure itself is recorded");
    }

    /** The round took another key since: that one did not fail, and to check it leaves the dead one in the pool. */
    @Test
    void aFailureThatNamesItsKeyHasThatKeyChecked() {
        saga.on(failed("generate", COMMIT).withLlmKeyId(FIRST_PAYER.toString()));

        assertEquals(List.of(FIRST_PAYER), feedback.checked);
        assertTrue(feedback.asked.isEmpty(), "not the round's: " + feedback.asked);
    }

    @Test
    void aFailureOfAnUnreadableRoundThatNamesNoKeyChecksNone() {
        round = ReviewRuns.UNKNOWN_RUN;

        saga.on(failed("generate", COMMIT));

        assertTrue(feedback.asked.isEmpty(), feedback.asked.toString());
        assertEquals(1, projection.terminalFailures.size(), "the failure itself is recorded");
    }

    @Test
    void aFailureElsewhereOrOfAnEarlierHeadChecksNoKey() {
        saga.on(failed("fetch-diff", COMMIT));
        saga.on(failed("generate", "TEST-earlier-head"));

        assertTrue(feedback.asked.isEmpty(), feedback.asked.toString());
    }

    // ---- fixture ------------------------------------------------------------------

    private Map<ChargeKind, String> keysByKind() {
        return projection.charges.stream().collect(Collectors.toMap(ChargeCall::kind, ChargeCall::credentialRef));
    }

    private static ContextAssembled contextAssembled() {
        return new ContextAssembled(REVIEW_ID, PR, COMMIT, "TEST-context", Set.of(), Set.of());
    }

    /** A review with one finding worth a verify call, and the reconcile call's usage when there was one. */
    private static ReviewGenerated generated(ModelUsage reconcileUsage) {
        Finding finding = new Finding("src/TEST.java", new LineRange(3, 3), Severity.MAJOR, null, "TEST-finding", null);
        return new ReviewGenerated(REVIEW_ID, PR, COMMIT, new ReviewResult(List.of(finding), "TEST-summary", USAGE),
                List.of(), reconcileUsage);
    }

    private static ReviewFailed failed(String phase, String commit) {
        return new ReviewFailed(REVIEW_ID, commit, phase, "TEST-error", false, 1);
    }
}
