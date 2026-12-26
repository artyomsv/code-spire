package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.factory.LandSettings;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** What lets an item that land handed over after its own fix go on by itself (artyomsv/code-spire#754). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkAutomaticLandRetryIT extends WorkAutomaticRetryFixture {
    /** The base moved by a file of the pull request, and the two still conflict. */
    private void baseMovedOn() {
        conflictsNow(MOVED_TIP);
        baseMoved(BASE_NOW, MOVED_TIP, SHARED_FILE);
    }

    private void readmitRefused(String id) {
        assertEquals(409, transitions.resume(id, store.history(id).size(), true).status());
    }

    @Test void aConflictWithANewBaseIsRepairedAndAsksAgain() throws Exception {
        String id = landFixFailed();
        baseMovedOn();
        watch.check();
        assertEquals("retry_land_conflict", marks(id).getFirst().reason());
        RunCommand.ExecuteWorkRun fix = repairOf(id, MOVED_TIP);
        pushed(id, fix, built(id, fix, FIXED));
        assertEquals("review", store.load(id).phase(), store.load(id).reason());
        reviewedAt(id, FIXED);
        observer.advance(id);
        WorkItemEvent item = store.load(id);
        assertEquals("waiting_approval", item.workflowStatus(), item.reason());
        assertEquals("land", item.gate().phase());
        assertEquals(FIXED, item.gate().artifact());
        assertNotEquals(answered, item.gate().id(), "the earlier approval was for another head");
        assertEquals(0, merges());
    }

    @Test void aHandedRoundOnTheLandedHeadDoesNotBlockTheRepair() throws Exception {
        String id = checksLeft();
        reviewedAt(id, HEAD);
        openAt(HEAD, "clean", "success");
        watch.check();
        asksForLand(id);
        saga.on(failure(landFix(id).runId(), "AGENT_FAILED"));
        handedAtLand(id, "land_fix_run_failed");
        baseMovedOn();
        watch.check();
        repairOf(id, MOVED_TIP);
        assertEquals("t", batchColumn(id, 1, "superseded"));
        assertEquals(2, fixResource.get(id).rounds().size());
    }

    @Test void aFailedRepairFromLandAsksForNothing() throws Exception {
        String id = landFixFailed();
        baseMovedOn();
        watch.check();
        saga.on(failure(repairOf(id, MOVED_TIP).runId(), "AGENT_FAILED"));
        handedAtReview(id, "review_fix_conflict_run_failed", HEAD);
        theWatchStartsNothing(id);
        openAt(HEAD, "clean", "success");
        theWatchStartsNothing(id);
    }

    @Test void theBaseOfTheLastLandFixStartsNothing() throws Exception {
        String id = landFixFailed();
        int tickets = ticketReads();
        theWatchStartsNothing(id);
        assertEquals(0, fileReads());
        assertEquals(tickets, ticketReads());
    }

    @Test void aLandThatIsClearAsksAgain() throws Exception {
        String id = landFixFailed();
        openAt(HEAD, "clean", "success");
        watch.check();
        asksForLand(id);
        assertEquals(List.of("AUTOMATIC_RETRY", "GATE_OPENED"), lastMilestones(id, 2));
        assertEquals("retry_land_cause_gone", marks(id).getFirst().reason());
        assertNotEquals(answered, store.load(id).gate().id());
        assertEquals(2, runCount(id));
        theWatchStartsNothing(id);
        // The new gate can be answered: its evidence is found although no person asked for it.
        approve(id);
    }

    /** Its approval could only fail, and the head's one try would be spent on it. */
    @Test void aForbiddenMergeMethodAsksForNothing() throws Exception {
        String id = landFixFailed();
        openAt(HEAD, "clean", "success");
        mergeCommitsAllowed(false);
        theWatchStartsNothing(id);
        clockAt(Instant.now().plus(WorkAutomaticRetryMemory.ASK_AGAIN_AFTER));
        mergeCommitsAllowed(true);
        watch.check();
        asksForLand(id);
    }

    /** The land sweep refuses an account without a login, so its gate could only fail too. */
    @Test void anAccountThatCannotLandAsksForNothing() throws Exception {
        String id = landFixFailed();
        openAt(HEAD, "clean", "success");
        execute("UPDATE scm_provider SET bot_username=NULL WHERE id=?", account);
        theWatchStartsNothing(id);
        clockAt(Instant.now().plus(WorkAutomaticRetryMemory.ASK_AGAIN_AFTER));
        execute("UPDATE scm_provider SET bot_username='TEST-bot' WHERE id=?", account);
        watch.check();
        asksForLand(id);
    }

    private void mergeCommitsAllowed(boolean allowed) {
        forge.stubFor(get(urlEqualTo("/repos/" + scope)).willReturn(okJson(mapper.createObjectNode().put("id", 10001)
                .put("full_name", scope).put("html_url", forge.baseUrl() + "/" + scope).put("allow_merge_commit", allowed)
                .put("allow_squash_merge", true).put("allow_rebase_merge", true).toString())));
    }

    @ParameterizedTest @CsvSource({"blocked,success", "draft,success", "behind,success", "clean,pending", "clean,failure"})
    void aLandThatIsNotClearWaits(String mergeState, String check) throws Exception {
        String id = landFixFailed();
        openAt(HEAD, mergeState, check);
        theWatchStartsNothing(id);
    }

    @Test void spentFixAttemptsStartNoRepair() throws Exception {
        String id = landFixFailed();
        landSettings.save(repository, new LandSettings.Input(0, "merge", "comment", 1), "TEST-land-admin");
        baseMovedOn();
        theWatchStartsNothing(id);
    }

    @Test void aStoppedLandFixOfAPersonStaysHanded() throws Exception {
        String id = atLandGate();
        RunCommand.ExecuteWorkRun fix = landFix(id);
        UUID attempt = built(id, fix, FIXED);
        delivery.advance(attempt);
        saga.on(new RunResult.RunFinished(fix.runId(), null, List.of(), List.of(), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);
        handedAtLand(id, "land_fix_stopped");
        baseMovedOn();

        execute("UPDATE work_land_effect SET note='gate_rejected' WHERE work_item_id=?", id);
        theWatchStartsNothing(id);
        execute("UPDATE work_land_effect SET note='publication_failed' WHERE work_item_id=?", id);
        executeWith("INSERT INTO run_cancel(run_id,reason) VALUES (?,'TEST-reason')", fix.runId());
        theWatchStartsNothing(id);
        // Without a person's stop the same failed push is tried again.
        executeWith("DELETE FROM run_cancel WHERE run_id=?", fix.runId());
        watch.check();
        repairOf(id, MOVED_TIP);
    }

    enum Repair { PUSHED, FAILED }

    @ParameterizedTest @EnumSource(Repair.class)
    void theRepairCanBeStoppedAndNotReadmitted(Repair repair) throws Exception {
        String id = landFixFailed();
        baseMovedOn();
        watch.check();
        RunCommand.ExecuteWorkRun fix = repairOf(id, MOVED_TIP);
        readmitRefused(id);
        switch (repair) {
            case PUSHED -> pushed(id, fix, built(id, fix, FIXED));
            case FAILED -> saga.on(failure(fix.runId(), "AGENT_FAILED"));
        }
        assertEquals("review", store.load(id).phase(), store.load(id).reason());
        readmitRefused(id);
        assertEquals(200, stop(id).status());
        stoppedByTheOperator(id);
    }
}
