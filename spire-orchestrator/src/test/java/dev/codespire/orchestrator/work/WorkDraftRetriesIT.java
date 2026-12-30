package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult.RunFailed;
import dev.codespire.contract.work.WorkDraftLifecycle;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkDraftRetriesIT extends WorkPlanRunFixture {
    @Inject WorkDraftRetries retries;
    @Inject WorkDraftResults results;
    @Inject WorkDraftTransitions draftsUnderLock;
    @Inject FactoryRunProjection runs;
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;
    @Inject dev.codespire.orchestrator.factory.RunCharges charges;

    private volatile Instant time = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @BeforeEach
    void controlledClock() {
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() { return time; }
        }, WorkClock.class);
    }

    private static RunFailed failure(String runId) {
        return new RunFailed(runId, "IMAGE_UNAVAILABLE", "TEST", false, Map.of("INPUT", 10L), List.of());
    }

    private void advance(long seconds) {
        time = time.plusSeconds(seconds);
        draftSweep.sweep();
    }

    private WorkDraftHistory.Phase shown(String id, String phase) {
        return resource.get(id).draftRetries().stream().filter(row -> phase.equals(row.phase())).findFirst().orElseThrow();
    }

    private String running(String phase) throws Exception {
        return "spec".equals(phase) ? started("spec-approve", 151) : planRunning("plan-approve", 152);
    }

    @ParameterizedTest
    @ValueSource(strings = {"spec", "plan"})
    void twoStartsThenManualRecovery(String phase) throws Exception {
        String id = running(phase);
        long generation = store.load(id).generation();
        for (int ordinal = 1; ordinal <= 3; ordinal++) {
            var command = dispatched();
            var attempt = command.draft().attemptId();
            var before = store.load(id).progress();
            var failed = failure(command.runId());
            saga.on(failed);
            saga.on(failed);
            results.recover();
            var run = runs.find(command.runId()).orElseThrow();
            long wall = run.startedAt() == null || run.endedAt() == null ? 0
                    : Math.max(0, Duration.between(run.startedAt(), run.endedAt()).toSeconds());
            var finished = store.load(id).progress();
            assertEquals(before.finish(wall, run.cost().millicents(), 1), finished);
            assertFalse(finished.reserved());
            assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT slot_reserved", id));
            assertEquals(1, count("SELECT count(*) FROM work_phase_attempt WHERE id=? AND state='completed'", attempt));
            var view = shown(id, phase);
            assertEquals(ordinal, view.attempts().size());
            assertEquals(ordinal - 1, view.used());
            assertEquals(2, view.limit());
            assertEquals(new WorkDraftHistory.Attempt(attempt, command.runId(), ordinal == 1 ? "original" : "transient",
                    "failed", "IMAGE_UNAVAILABLE"), view.attempts().getLast());
            assertEquals(ordinal < 3, resource.get(id).preparing());
            if (ordinal == 3) {
                assertNull(view.earliestStart());
                break;
            }
            long delay = ordinal == 1 ? 60 : 300;
            assertEquals(1, count("""
                    SELECT count(*) FROM work_prepare_effect WHERE attempt_id=? AND retry_revision=? AND retry_ordinal=?
                       AND retry_at=? AND result_processed AND state='done'
                    """, attempt, store.history(id).size(), ordinal, java.sql.Timestamp.from(time.plusSeconds(delay))));
            assertEquals(time.plusSeconds(delay), view.earliestStart());
            advance(delay - 1);
            assertEquals(finished, store.load(id).progress());
            assertState(store.load(id), phase, "awaiting_input", "draft_retry_pending");
            advance(1);
            var next = store.load(id);
            assertEquals(generation, next.generation());
            assertEquals(time, next.progress().startedAt());
            assertState(next, phase, "active", "phase_started");
            assertEquals(1, count("""
                    SELECT count(*) FROM work_prepare_effect WHERE transient_of=? AND attempt_id=?
                       AND retry_of IS NULL AND state='pending'
                    """, attempt, next.progress().attemptId()));
            saga.on(failed);
            assertEquals(next.progress(), store.load(id).progress());
        }
        advance(3600);
        prepare.drain();
        assertState(store.load(id), phase, "awaiting_input", "draft_run_failed");
        assertEquals(3, count("""
                SELECT count(DISTINCT run_id) FROM work_prepare_effect WHERE work_item_id=? AND lower(kind)=?
                   AND retry_at IS NULL AND result_processed
                """, id, phase));
        assertEquals(200, draftsUnderLock.regenerate(id, store.history(id).size()).status());
        assertEquals(generation + 1, store.load(id).generation());
        assertNull(resource.get(id).draftRetries());
    }

    @ParameterizedTest
    @ValueSource(strings = {"spec", "plan"})
    void competingReadersStartOneAttemptAndReturnToApproval(String phase) throws Exception {
        String id = running(phase);
        var first = dispatched();
        var failed = failure(first.runId());
        saga.on(failed);
        time = time.plusSeconds(60);
        var due = retries.due(100).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = workers.submit(() -> retries.start(due));
            var two = workers.submit(() -> retries.start(due));
            one.get();
            two.get();
        }
        retries.start(due);
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE transient_of=?", first.draft().attemptId()));
        assertEquals(1, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND state='started'", id));
        var retry = dispatched();
        assertNull(shown(id, phase).earliestStart());
        assertEquals("running", shown(id, phase).attempts().getLast().outcome());
        assertNotEquals(first.runId(), retry.runId());
        assertNotEquals(first.draft().attemptId(), retry.draft().attemptId());
        assertEquals(first.execution().prompt(), retry.execution().prompt());
        saga.on(artifact(retry, "spec".equals(phase) ? SPEC : plan(1)));
        assertState(store.load(id), phase, "waiting_approval", "spec".equals(phase) ? "specification_written" : "plan_written");
        var success = shown(id, phase);
        assertNull(success.earliestStart());
        assertEquals(List.of(first.runId(), retry.runId()), success.attempts().stream().map(WorkDraftHistory.Attempt::runId).toList());
        assertEquals("succeeded", success.attempts().getLast().outcome());
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE run_id=? AND result_processed", retry.runId()));
    }

    @Test
    void revisionAndValidationSurviveBothRetriesAndPlanHasItsOwnBudget() throws Exception {
        String id = started("spec-approve", 153);
        saga.on(failure(dispatched().runId()));
        advance(60);
        saga.on(artifact(dispatched(), SPEC));
        assertEquals(200, revise(id, "TEST-revise-context").getStatus());
        draftSweep.sweep();
        saga.on(artifact(dispatched(), WorkSpecRunIT.WITHOUT_CONTEXT));
        var correcting = dispatched();
        saga.on(failure(correcting.runId()));
        advance(299);
        assertEquals("draft_retry_pending", store.load(id).reason());
        advance(1);
        var retry = dispatched();
        assertTrue(retry.execution().prompt().contains("TEST-revise-context"));
        assertTrue(retry.execution().prompt().contains("missing heading: Context"));
        saga.on(artifact(retry, SPEC));
        assertEquals(200, answer(id, true, null).status());
        draftSweep.sweep();
        saga.on(failure(dispatched().runId()));
        advance(60);
        assertState(store.load(id), "plan", "active", "phase_started");
        assertTrue(store.load(id).draft().specificationApproved());
        assertEquals(3, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND transient_of IS NOT NULL", id));
    }

    @Test
    void aTransientFailureNeitherSpendsNorRestoresValidation() throws Exception {
        String id = started("spec-approve", 154);
        saga.on(failure(dispatched().runId()));
        advance(60);
        saga.on(artifact(dispatched(), WorkSpecRunIT.WITHOUT_CONTEXT));
        saga.on(failure(dispatched().runId()));
        advance(300);
        saga.on(artifact(dispatched(), WorkSpecRunIT.WITHOUT_CONTEXT));
        assertState(store.load(id), "spec", "awaiting_input", "spec_invalid");
        assertEquals(1, milestones(id, "DRAFT_RETRY_REQUESTED"));
        var spec = shown(id, "spec");
        assertEquals(2, spec.used());
        assertEquals(List.of("original", "transient", "validation", "transient"),
                spec.attempts().stream().map(WorkDraftHistory.Attempt::origin).toList());
        assertEquals("invalid", spec.attempts().getLast().outcome());
    }

    @ParameterizedTest
    @ValueSource(strings = {"stop", "suspend", "revision", "setup", "source", "ticket", "policy", "attempt", "regenerate"})
    void anInterveningChangeCancelsTheSchedule(String change) throws Exception {
        String id = started("spec-approve", 155);
        saga.on(failure(dispatched().runId()));
        time = time.plusSeconds(60);
        var stale = retries.due(100).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        switch (change) {
            case "stop" -> assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(id, store.history(id).size(),
                    "TEST-admin", "TEST-stop")).status());
            case "suspend" -> control.suspend(id, "tracker", "TEST-suspend-" + UUID.randomUUID(), "900123", null);
            case "revision" -> executeWith("UPDATE work_prepare_effect SET retry_revision=retry_revision+1 WHERE work_item_id=?", id);
            case "setup" -> executeWith("UPDATE repository_build_defaults SET revision=revision+1 WHERE repository_id=?", repository);
            case "source" -> executeWith("UPDATE work_source SET enabled=false,revision=revision+1 WHERE id=?", source);
            case "ticket" -> stubTicket("spec-approve", 155, "TEST-changed");
            case "policy" -> executeWith("UPDATE work_repository_policy SET revision=revision+1 WHERE repository_id=?", repository);
            case "attempt" -> executeWith("UPDATE work_phase_attempt SET state='superseded' WHERE id=?", stale.attempt());
            case "regenerate" -> assertEquals(200, draftsUnderLock.regenerate(id, store.history(id).size()).status());
            default -> fail(change);
        }
        if (List.of("stop", "suspend", "attempt", "revision").contains(change)) {
            assertNull(shown(id, "spec").earliestStart());
            assertFalse(resource.get(id).preparing());
        }
        retries.start(stale);
        if (!"regenerate".equals(change)) draftSweep.sweep();
        assertNotEquals("draft_retry_pending", store.load(id).reason());
        assertEquals(0, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND retry_at IS NOT NULL", id));
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=?", id));
        if ("regenerate".equals(change)) {
            assertState(store.load(id), "spec", "awaiting_input", "specification_to_write");
            draftSweep.sweep();
            var fresh = dispatched();
            assertEquals(stale.generation() + 1, fresh.draft().generation());
            assertEquals(0, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND transient_of IS NOT NULL", id));
        }
    }

    @Test
    void recoverySchedulesOnceAndKeepsTheOriginalDeadline() throws Exception {
        String id = started("spec-approve", 160);
        var failed = failure(dispatched().runId());
        runs.apply(failed);
        charges.record(failed);
        assertTrue(results.store(failed));
        results.recover();
        var parked = store.load(id);
        assertEquals("draft_retry_pending", parked.reason());
        advance(30);
        results.recover();
        saga.on(failed);
        advance(30);
        assertState(store.load(id), "spec", "active", "phase_started");
        assertEquals(parked.progress().calls(), store.load(id).progress().calls());
        assertEquals(1, milestones(id, "DRAFT_RUN_FAILED"));
        assertNotEquals(failed.runId(), dispatched().runId());
        prepare.drain();
        assertEquals(2, draftRuns.size());
    }

    @Test
    void refusedStartOverCannotReviveASuspendedDraftRetry() throws Exception {
        String id = started("spec-approve", 161);
        saga.on(failure(dispatched().runId()));
        time = time.plusSeconds(60);
        var due = retries.due(100).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        control.suspend(id, "tracker", "TEST-suspend-" + UUID.randomUUID(), "900123", null);
        var preview = previews.preview(id);
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.START_OVER,
                preview.revision(), preview.binding(), "TEST-restart");
        var outcome = control.resume(id, "TEST-admin", request);
        assertEquals(409, outcome.status());
        assertEquals("resume_choice_not_supported", outcome.reason());
        retries.start(due);
        draftSweep.sweep();
        prepare.drain();
        assertState(store.load(id), "spec", "suspended", "human_takeover");
        assertEquals(due.generation(), store.load(id).generation());
        assertEquals(1, draftRuns.size());
        assertEquals(0, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND transient_of IS NOT NULL", id));
    }

    @Test
    void aQueuedRetryCannotBuyAChangedTicket() throws Exception {
        String id = started("spec-approve", 159);
        saga.on(failure(dispatched().runId()));
        advance(60);
        assertState(store.load(id), "spec", "active", "phase_started");
        stubTicket("spec-approve", 159, "TEST-edited-after-sweep");
        prepare.drain();
        assertState(store.load(id), "spec", "stopped", "draft_inputs_changed");
        assertEquals(1, draftRuns.size());
    }

    @Test
    void exhaustedWallLimitFinishesAndChargesOnlyOnce() throws Exception {
        String id = started("spec-approve", 157);
        var command = dispatched();
        var failed = failure(command.runId());
        long wall = store.load(id).policy().limits().maxWallClockSeconds();
        assertTrue(results.store(failed));
        var result = new WorkDraftTransitions.DraftResult(command.draft().attemptId(), command.draft().kind(), failed,
                new WorkDraftLifecycle.RunUsage(wall, 137, 1, true),
                new WorkDraftTransitions.Origin(HEAD, defaults.get(repository).revision(), false));
        draftsUnderLock.apply(id, result);
        draftsUnderLock.apply(id, result);
        advance(3600);
        var stopped = store.load(id);
        assertState(stopped, "spec", "stopped", "policy_cap_reached");
        assertEquals(wall, stopped.progress().wallSeconds());
        assertEquals(137, stopped.progress().costMillicents());
        assertEquals(1, stopped.progress().calls());
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT slot_reserved", id));
    }

    @Test
    void onlyAValidScheduleCountsAsPreparingInTheListAndDetail() throws Exception {
        String id = started("spec-approve", 163);
        var command = dispatched();
        saga.on(failure(command.runId()));
        var params = new WorkItemListParams();
        params.repo = repository.toString();
        params.status = "preparing";
        var row = resource.list(params).items().stream().filter(item -> id.equals(item.id())).findFirst().orElseThrow();
        assertTrue(row.preparing());
        assertNull(row.draftRetries());
        assertNull(resource.get(id).automaticRetry());
        assertNotNull(shown(id, "spec").earliestStart());

        executeWith("UPDATE work_prepare_effect SET retry_ordinal=2 WHERE run_id=?", command.runId());
        assertNull(shown(id, "spec").earliestStart());
        assertFalse(resource.get(id).preparing());
        assertTrue(resource.list(params).items().stream().noneMatch(item -> id.equals(item.id())));
        executeWith("UPDATE work_prepare_effect SET retry_ordinal=1 WHERE run_id=?", command.runId());
        try (NoticeTap tap = NoticeTap.listen()) {
            executeWith("UPDATE work_phase_attempt SET state='superseded' WHERE id=?", command.draft().attemptId());
            assertTrue(tap.drain(Duration.ofMillis(500)).contains(id));
            assertNull(shown(id, "spec").earliestStart());
        }
    }

    @Test
    void legacyFailuresKeepTheirOutcomeAndDispatchChangesNotifyThePage() throws Exception {
        String id = started("spec-approve", 162);
        var command = dispatched();
        saga.on(new RunFailed(command.runId(), "CREDENTIAL_REJECTED", "TEST", false, Map.of("INPUT", 10L), List.of()));
        var terminal = shown(id, "spec");
        assertEquals(0, terminal.used());
        assertNull(terminal.earliestStart());
        assertEquals("CREDENTIAL_REJECTED", terminal.attempts().getFirst().cause());
        executeWith("UPDATE work_prepare_effect SET failure_cause=NULL,failure_transient=NULL WHERE run_id=?", command.runId());
        var legacy = shown(id, "spec").attempts().getFirst();
        assertNull(legacy.cause());
        assertEquals("failed", legacy.outcome());
        try (NoticeTap tap = NoticeTap.listen()) {
            executeWith("UPDATE work_prepare_effect SET run_id='TEST-dispatch' WHERE run_id=?", command.runId());
            assertTrue(tap.drain(Duration.ofMillis(500)).contains(id));
            assertEquals("TEST-dispatch", shown(id, "spec").attempts().getFirst().runId());
        }
    }

    @Test
    void aHistoricalFailureWithNoScheduleStaysParked() throws Exception {
        String id = started("spec-approve", 158);
        var command = dispatched();
        saga.on(new RunFailed(command.runId(), "CREDENTIAL_REJECTED", "TEST", false, Map.of("INPUT", 10L), List.of()));
        executeWith("UPDATE work_prepare_effect SET failure_transient=true,failure_cause='IMAGE_UNAVAILABLE' WHERE run_id=?",
                command.runId());
        results.recover();
        advance(3600);
        assertState(store.load(id), "spec", "awaiting_input", "draft_run_failed");
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=?", id));
    }

    @Test
    void anUnpricedFailureCannotStartAnotherRun() throws Exception {
        String id = started("spec-approve", 156);
        var failed = failure(dispatched().runId());
        runs.apply(failed);
        assertTrue(results.accept(failed));
        advance(3600);
        assertState(store.load(id), "spec", "awaiting_input", "run_usage_unknown");
        assertTrue(store.load(id).progress().usageUnknown());
    }
}
