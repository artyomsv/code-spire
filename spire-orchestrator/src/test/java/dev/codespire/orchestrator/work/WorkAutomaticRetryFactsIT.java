package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkAutomaticRetry.Change;
import dev.codespire.contract.work.WorkAutomaticRetry.Ended;
import dev.codespire.contract.work.WorkAutomaticRetry.Kind;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.factory.LandSettings;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What the database says about an automatic try (artyomsv/code-spire#754). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkAutomaticRetryFactsIT extends WorkReviewRecheckFixture {
    private static final Set<Kind> BOTH = Set.of(Kind.REPAIR, Kind.CONTINUE);
    @Inject WorkAutomaticRetryFacts retryFacts;
    @Inject WorkReviewStatusReader reviewRows;

    private WorkAutomaticRetryFacts.Facts facts(String id) throws Exception {
        List<WorkItemEvent> history = WorkItemTransitions.facts(store.history(id));
        WorkReviewStatusReader.Observation review = reviewRows.now(history.getLast());
        try (Connection c = dataSource.getConnection()) {
            return retryFacts.of(c, history, review);
        }
    }

    private Ended ended(String id) throws Exception {
        try (Connection c = dataSource.getConnection()) {
            return WorkAutomaticRetryFacts.ended(c, store.load(id));
        }
    }

    private static RunResult.RunFailed failure(String runId, String cause) {
        return new RunResult.RunFailed(runId, cause, "TEST-private", false, Map.of("INPUT", 1L), List.of());
    }

    /** An approved land met a conflict, and the run of its fix failed. */
    private String landFixFailed() throws Exception {
        String id = approved();
        openAt(HEAD, "dirty", null);
        land.drain();
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        saga.on(failure(fix.runId(), "AGENT_FAILED"));
        assertEquals("land_fix_run_failed", store.load(id).reason());
        return id;
    }

    @Test void theHoldOfAHandOffIsNoPersonsCancel() throws Exception {
        String id = delivered(61);
        String run = mixed(id).runId();
        saga.on(failure(run, "CANCELLED"));
        assertEquals("cancelled", runs.find(run).orElseThrow().status());
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", run));
        assertFalse(ended(id).byPerson(), "the hold of the hand-off ended the parked build");

        executeWith("INSERT INTO run_cancel(run_id,reason) VALUES (?,'TEST-reason')", run);
        assertTrue(ended(id).byPerson(), "somebody asked for the cancel");

        executeWith("DELETE FROM run_cancel WHERE run_id=?", run);
        execute("UPDATE factory_run SET work_ready_at=NULL WHERE run_id=?", run);
        assertTrue(ended(id).byPerson(), "it was stopped while it worked");
    }

    @Test void theRoundSaysHowItEnded() throws Exception {
        String id = delivered(61);
        String run = mixed(id).runId();
        assertEquals(new Ended(null, false, false), ended(id));
        execute("UPDATE work_review_fix SET reason='review_fix_stopped',note='publication_failed' WHERE work_item_id=?", id);
        assertEquals(new Ended("publication_failed", false, false), ended(id));
        execute("UPDATE factory_run SET failure_facts='{\"pushed\":true}' WHERE run_id=?", run);
        assertEquals(new Ended("publication_failed", false, true), ended(id));
        execute("UPDATE work_review_fix SET note=NULL WHERE work_item_id=?", id);
        assertTrue(ended(id).byPerson(), "a fix that was cancelled has no note");
    }

    @Test void whatIsAtWorkIsWaitedFor() throws Exception {
        String id = delivered(61);
        String run = mixed(id).runId();
        assertEquals(BOTH, facts(id).kinds());
        assertFalse(facts(id).busy(), "a parked build whose hold is written pushes nothing");
        execute("UPDATE factory_run SET status='running' WHERE run_id=?", run);
        assertTrue(facts(id).busy());
        execute("UPDATE factory_run SET status='failed',failure_cause='AGENT_FAILED',ended_at=now() WHERE run_id=?", run);
        assertFalse(facts(id).busy());
        execute("UPDATE review_status SET status='reviewing' WHERE review_id=?", review);
        assertTrue(facts(id).busy(), "a review of the head");
        execute("UPDATE review_status SET status='skipped' WHERE review_id=?", review);
        saga.on(new RunResult.RunStarted(queueManualFix(), "TEST-unit"));
        assertTrue(facts(id).busy(), "a person's /fix");
    }

    @Test void aMarkUsesUpItsKind() throws Exception {
        String id = delivered(61);
        mixed(id);
        WorkItemEvent handed = store.load(id);
        assertNull(facts(id).repairMark());
        append(id, WorkAutomaticRetry.marked(handed, Change.NEW_CONFLICT));
        append(id, handed);
        assertEquals(Set.of(Kind.CONTINUE), facts(id).kinds());
        assertEquals("retry_new_conflict", facts(id).repairMark().reason());
    }

    @Test void onlyARoundThatRanMergedItsBase() throws Exception {
        String id = delivered(61);
        mixed(id);
        assertEquals(Set.of(), facts(id).mergedBases());
        executeWith("UPDATE work_review_fix SET base_branch='main',base_tip=?,repairs_conflict=true WHERE work_item_id=?", TIP, id);
        assertEquals(Set.of(TIP), facts(id).mergedBases());
        execute("UPDATE work_review_fix SET reason='review_fix_conflict_limit_reached' WHERE work_item_id=?", id);
        assertEquals(Set.of(), facts(id).mergedBases(), "a limit stopped it before it ran");
    }

    @Test void aLandFixGivesItsBaseAndItsAttempts() throws Exception {
        String id = landFixFailed();
        assertEquals(BOTH, facts(id).kinds());
        assertFalse(facts(id).busy());
        assertEquals(Set.of(BASE_NOW), facts(id).mergedBases());
        landSettings.save(repository, new LandSettings.Input(0, "merge", "comment", 1), "TEST-land-admin");
        assertEquals(Set.of(Kind.CONTINUE), facts(id).kinds(), "the one fix is spent");
    }
}
