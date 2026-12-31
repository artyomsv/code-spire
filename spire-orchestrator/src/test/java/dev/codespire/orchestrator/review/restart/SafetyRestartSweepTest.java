package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated;
import dev.codespire.contract.event.RunResult.RunFailed;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.review.ReviewRunBinding.Kind;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunResultSaga;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.pipeline.PullRequestAuthors;
import dev.codespire.orchestrator.pipeline.ResultSaga;
import dev.codespire.orchestrator.pipeline.ReviewRerunService;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** From the recorded harness call through the failed review, leased restart, next call and posted answer. */
@QuarkusTest
class SafetyRestartSweepTest {
    private static final AutomaticRestart ON = new AutomaticRestart(true, true, 17, 24, 4);
    private static final Map<String, Long> USAGE = Map.of("INPUT", 10L);

    @Inject DataSource database;
    @Inject ReviewProjection projection;
    @Inject ReviewLifecycleService lifecycle;
    @Inject FactoryRunProjection runs;
    @Inject RunResultSaga results;
    @Inject ResultSaga saga;
    @Inject ReviewRestarts restarts;
    @Inject ReviewRestartStore store;
    @Inject ReviewRestartSweep sweep;
    @Inject FailedReviewRestart restart;
    @Inject ReviewRerunService manual;

    private final List<ActionCommand> commands = new ArrayList<>();
    private final long pr = ReviewFixtures.newPr();
    private final String id = ReviewFixtures.reviewIdFor(pr);
    private final String head = "TESTSHA" + pr;
    private boolean enabled = true;
    private boolean account = true;
    private boolean allowed = true;
    private boolean observe;

    @BeforeEach
    void reviewing() {
        QuarkusMock.installMockForType(new AutomaticRestartSettings() {
            @Override public Optional<AutomaticRestart> current() {
                return Optional.of(enabled ? ON : new AutomaticRestart(true, false, 17, 24, 4));
            }
        }, AutomaticRestartSettings.class);
        QuarkusMock.installMockForType(new WorkerCredentials() {
            @Override public Optional<String> packForReview(String reviewId) {
                return account ? Optional.of("TEST-scm") : Optional.empty();
            }
        }, WorkerCredentials.class);
        QuarkusMock.installMockForType(new ReviewPolicy() {
            @Override public boolean observeOnly() {
                return observe;
            }

            @Override public int maxAttempts() {
                return 3;
            }
        }, ReviewPolicy.class);
        QuarkusMock.installMockForType(new PullRequestAuthors() {
            @Override public boolean admitsStoredAuthor(String reviewId) {
                return allowed;
            }
        }, PullRequestAuthors.class);
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override public void emit(ActionCommand command) {
                commands.add(command);
            }
        }, CommandsEmitter.class);
        ReviewFixtures.seedReviewingReview(projection, pr);
        assertTrue(lifecycle.request(id, new RequestReview(head, "OPENED", false)).accepted());
        projection.markRerunStarted(id, 1);
    }

    @AfterEach
    void removeRestart() throws SQLException {
        restarts.forget(id);
        update("DELETE FROM review_safety_restart WHERE review_id = ?");
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"REVIEW", "RECONCILE"})
    void firstDueSweepStartsOneNewPaidRound(Kind kind) throws SQLException {
        RunFailed refusal = refuse(kind, 1);
        ReviewRestart scheduled = row();
        assertEquals(new ReviewRestart.Failure(id, head, 1), scheduled.failure());
        assertEquals(ON.interval(), Duration.between(scheduled.since(), scheduled.dueAt()));
        assertEquals("scheduled", store.viewOf(id, ON.maximum()).orElseThrow().state());
        results.on(refusal);
        sweep.sweep();
        assertEquals(scheduled, row());
        assertTrue(commands.isEmpty());
        assertCharges(kind);

        Duration lastMinute = Duration.ofMinutes(1);
        advance(ON.interval().minus(lastMinute));
        sweep.sweep();
        assertTrue(commands.isEmpty());
        assertEquals(State.SCHEDULED, row().state());
        advance(lastMinute);
        sweep.sweep();
        assertStarted();
        results.on(refusal);
        sweep.sweep();
        assertStarted();
        assertCharges(kind);
        succeed(kind, 2);
        assertCharges(kind, kind);
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"REVIEW", "RECONCILE"})
    void secondRefusalLeavesManualRecoveryAvailable(Kind first) throws SQLException {
        refuse(first, 1);
        advance(ON.interval());
        sweep.sweep();
        assertStarted();
        Kind other = first == Kind.REVIEW ? Kind.RECONCILE : Kind.REVIEW;
        RunFailed second = refuse(other, 2);
        results.on(second);
        assertTrue(store.viewOf(id, ON.maximum()).isEmpty());
        assertEquals(State.STARTED, row().state());
        sweep.sweep();
        assertEquals(1, commands.size());
        assertEquals(ReviewState.Status.FAILED, state().status());
        assertTrue(manual.rerun(ReviewFixtures.WS, ReviewFixtures.REPO, pr));
        assertEquals(2, commands.size());
        assertEquals(3, assertInstanceOf(FetchDiff.class, commands.getLast()).run());
        results.on(second);
        succeed(other, 3);
        assertCharges(first, other, other);
    }

    enum LostAfter { CLAIM, ADMISSION }

    @ParameterizedTest
    @EnumSource(LostAfter.class)
    void expiredLeaseResumesOnceEvenIfTheOldClaimantReturns(LostAfter lost) throws SQLException {
        RunFailed refusal = refuse(Kind.REVIEW, 1);
        advance(ON.interval());
        ReviewRestart stale = store.claimDue(20).stream().filter(r -> id.equals(r.reviewId())).findFirst().orElseThrow();
        if (lost == LostAfter.ADMISSION) {
            store.recordStartMode(stale, false);
            assertTrue(lifecycle.request(id, new RestartReview(head, 1)).accepted());
        }
        sweep.sweep();
        assertTrue(commands.isEmpty());
        advance(ReviewRestartStore.CLAIM_LEASE);
        sweep.sweep();
        restart.resume(stale, ON);
        results.on(refusal);
        sweep.sweep();
        assertStarted();
        succeed(Kind.REVIEW, 2);
        assertCharges(Kind.REVIEW, Kind.REVIEW);
    }

    enum Block { CANCEL, OFF, SAME_HEAD, NEW_HEAD, ARCHIVED, CLOSED, NO_ACCOUNT, AUTHOR, OBSERVE }

    @ParameterizedTest
    @EnumSource(Block.class)
    void blockedRestartCannotDispatch(Block block) throws SQLException {
        refuse(Kind.REVIEW, 1);
        switch (block) {
            case CANCEL -> assertTrue(restarts.cancel(id));
            case OFF -> enabled = false;
            case SAME_HEAD -> assertTrue(lifecycle.request(id, new RequestReview(head, "rerun", true)).accepted());
            case NEW_HEAD -> assertTrue(lifecycle.request(id, new RequestReview("TEST-next", "UPDATED", false)).accepted());
            case ARCHIVED -> update("UPDATE review_status SET archived_at = now() WHERE review_id = ?");
            case CLOSED -> projection.setPrState(id, "CLOSED");
            case OBSERVE -> observe = true;
            case NO_ACCOUNT -> account = false;
            case AUTHOR -> allowed = false;
        }
        ReviewState before = state();
        advance(ON.interval());
        sweep.sweep();
        sweep.sweep();
        assertEquals(before.round(), state().round());
        assertEquals(before.currentCommit(), state().currentCommit());
        assertTrue(commands.isEmpty());
        assertCharges(Kind.REVIEW);
        if (block == Block.NO_ACCOUNT || block == Block.AUTHOR || block == Block.OBSERVE) {
            assertEquals(State.SCHEDULED, row().state());
            assertEquals(1, row().number());
            account = true;
            allowed = true;
            observe = false;
            advance(ON.interval());
            sweep.sweep();
            assertStarted();
        } else {
            assertEquals(State.ENDED, row().state());
        }
    }

    private void assertStarted() {
        assertEquals(State.STARTED, row().state());
        ReviewState current = state();
        assertTrue(current.isReviewing());
        assertEquals(2, current.round());
        assertEquals(head, current.currentCommit());
        assertEquals("auto-restart", current.runTrigger());
        assertEquals(1, commands.size());
        FetchDiff fetch = assertInstanceOf(FetchDiff.class, commands.getFirst());
        assertEquals(id, fetch.reviewId());
        assertEquals(head, fetch.commit());
        assertEquals(2, fetch.run());
    }

    private RunFailed refuse(Kind kind, int round) throws SQLException {
        RunFailed failed = new RunFailed(queue(binding(kind, round)), "PROMPT_SAFETY_REFUSED", "TEST-detail",
                false, USAGE, List.of());
        results.on(failed);
        assertEquals(ReviewState.Status.FAILED, state().status());
        assertEquals("harness-review", state().failurePhase());
        assertEquals(round, state().round());
        try (var connection = database.getConnection();
             var query = connection.prepareStatement("SELECT retry_at IS NULL FROM review_status WHERE review_id = ?")) {
            query.setString(1, id);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next() && rows.getBoolean(1), "no quick retry");
            }
        }
        return failed;
    }

    private void succeed(Kind kind, int round) {
        ReviewRunBinding binding = binding(kind, round);
        results.on(new RunReviewArtifact(queue(binding), binding, "TEST-answer", false, USAGE, 4, List.of()));
        FinishHarnessReview finish = assertInstanceOf(FinishHarnessReview.class, commands.getLast());
        assertEquals(round, finish.round());
        assertEquals(kind, finish.kind());
        saga.on(new HarnessReviewGenerated(id, pr, head, round,
                new ReviewResult(List.of(), "TEST-summary", finish.usage()), List.of()));
        PostComments post = assertInstanceOf(PostComments.class, commands.getLast());
        saga.on(new CommentsPosted(id, pr, head, "TEST-thread", List.of(), List.of(), post.verdict(),
                null, null, null, post.runToken(), post.dispatchRevision()));
        sweep.sweep();
        assertEquals(ReviewState.Status.COMPLETED, state().status());
        assertEquals(round, state().round());
        assertEquals(round - 1, commands.stream().filter(FetchDiff.class::isInstance).count());
    }

    private ReviewRunBinding binding(Kind kind, int round) {
        return new ReviewRunBinding(id, kind, pr, head, CallRefs.reviewSlot(head, round), round);
    }

    private String queue(ReviewRunBinding binding) {
        String run = "run::github:TEST-WS/TEST-REPO:review-" + UUID.randomUUID() + ":1";
        assertTrue(runs.queued(new FactoryRunProjection.QueuedRun(run, "TEST-harness", "TEST-model", "TEST-source",
                head, "TEST-source", "TEST-bot", null).asReviewFor(binding), null, null));
        return run;
    }

    /** Each paid call reported one input token bucket. A replay must add no line to any round. */
    private void assertCharges(Kind... kinds) throws SQLException {
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < kinds.length; i++) {
            expected.add(CallRefs.of(id, CallRefs.reviewSlot(head, i + 1), ChargeKind.valueOf(kinds[i].name())));
        }
        List<String> actual = new ArrayList<>();
        try (var connection = database.getConnection();
             var query = connection.prepareStatement("""
                     SELECT call_ref, tokens FROM llm_charge WHERE subject_id = ?
                        OR subject_id IN (SELECT run_id FROM factory_run WHERE review_id = ?)
                     """)) {
            query.setString(1, id);
            query.setString(2, id);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    actual.add(rows.getString(1));
                    assertEquals(10, rows.getInt(2));
                }
            }
        }
        assertEquals(expected.stream().sorted().toList(), actual.stream().sorted().toList());
    }

    private ReviewState state() {
        return lifecycle.currentState(id);
    }

    private ReviewRestart row() {
        return store.find(id).orElseThrow();
    }

    /** Move this review's persisted deadline relative to the database clock, including a claimed row's lease. */
    private void advance(Duration elapsed) throws SQLException {
        update("UPDATE review_restart SET due_at = due_at - make_interval(secs => " + elapsed.toSeconds()
                + ") WHERE review_id = ?");
    }

    private void update(String sql) throws SQLException {
        try (var connection = database.getConnection(); var statement = connection.prepareStatement(sql)) {
            statement.setString(1, id);
            assertEquals(1, statement.executeUpdate());
        }
    }
}
