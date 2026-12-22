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
import dev.codespire.orchestrator.llm.WorkerLlmCredentials;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.review.run.HarnessReviewStart;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.COMMIT;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.PR;
import static dev.codespire.orchestrator.pipeline.HarnessSagaFakes.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One key for each round, through {@link ResultSaga}: each paid call asks for its round's key and its charge names it;
 * a provider with no key left ends the review {@code refused} at the review call, and posts it unverified at verify; and
 * a failure to generate has the round's key checked. The round is 2, so a slot without its run cannot pass.
 */
class ResultSagaRoundKeyTest {

    private static final UUID ROUND_KEY = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
    private static final UUID REPLY_KEY = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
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
    private ResultSaga saga;

    @BeforeEach
    void saga() {
        saga = new ResultSaga();
        saga.findings = HarnessSagaFakes.SILENT_FINDINGS;
        saga.preferenceFilter = HarnessSagaFakes.NO_PREFERENCES;
        saga.lifecycle = HarnessSagaFakes.lifecycle(recorded);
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
        saga.runs = secondRun();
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

    private static NoRoundRuns secondRun() {
        return new NoRoundRuns() {
            @Override
            public int currentRun(String reviewId) {
                return 2;
            }

            // Read when a review is posted; the real one opens a database.
            @Override
            public int roundOrUnknown(String reviewId) {
                return 2;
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
