package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkProgress;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** An item that waits for a person, the change that lets it go on, and the watch that finds it (artyomsv/code-spire#754). */
abstract class WorkAutomaticRetryFixture extends WorkReviewRecheckFixture {
    static final String MOVED_TIP = "6".repeat(40);
    static final String LATER_TIP = "5".repeat(40);
    /** What every pull request of these tests changes. */
    static final String SHARED_FILE = "TEST-file";
    private static final Set<String> REPAIRS = Set.of("retry_new_conflict", "retry_land_conflict", "retry_land_status");
    @Inject WorkPullRequestWatch watch;
    /** The land gate that the last approval answered. */
    UUID answered;

    static RunResult.RunFailed failure(String runId, String cause) {
        return new RunResult.RunFailed(runId, cause, "TEST-private", false, Map.of("INPUT", 1L), List.of());
    }

    // --- an item that waits, with the hold of its hand-off answered as the run worker answers it ---

    String checksLeft() throws Exception {
        return checksLeft("autonomous-land");
    }

    String checksLeft(String profile) throws Exception {
        return checksLeftOf(delivered(61, profile));
    }

    /** The repair that left the checks was the item's last one. */
    String checksLeftWithNoRepair() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        return checksLeftOf(id);
    }

    private String checksLeftOf(String id) throws Exception {
        saga.on(failure(mixed(id).runId(), "CANCELLED"));
        handedAtReview(id, "review_fix_checks_left", HEAD);
        return id;
    }

    /** The fixer merged {@code TIP} and could not resolve the conflict. */
    String conflictLeft() throws Exception {
        String id = delivered(61);
        waitingOnConflict(id);
        conflicts(HEAD);
        observer.advance(id);
        leftTheFirstTarget(dispatchedFix());
        handedAtReview(id, "review_fix_conflict_left", HEAD);
        return id;
    }

    void leftTheFirstTarget(RunCommand.ExecuteWorkRun fix) {
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of(SHARED_FILE), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of("LEFT T1: TEST-reason"))));
        saga.on(failure(fix.runId(), "CANCELLED"));
    }

    /** The item's open land gate is approved, and the merge meets a conflict. @return the land fix that merges {@code BASE_NOW} */
    RunCommand.ExecuteWorkRun landFix(String id) {
        answered = store.load(id).gate().id();
        approve(id);
        conflictsNow(BASE_NOW);
        land.drain();
        return dispatchedFix();
    }

    String landFixFailed() throws Exception {
        String id = atLandGate();
        saga.on(failure(landFix(id).runId(), "AGENT_FAILED"));
        handedAtLand(id, "land_fix_run_failed");
        return id;
    }

    void handedAtLand(String id, String reason) {
        WorkItemEvent item = store.load(id);
        assertEquals("land", item.phase());
        assertEquals("awaiting_input", item.workflowStatus());
        assertEquals(reason, item.reason());
    }

    void recheck(String id) {
        WorkItemTransitions.Outcome outcome = transitions.resume(id, store.history(id).size(), false);
        assertEquals(200, outcome.status(), outcome.reason());
    }

    void costUsedUp(String id) {
        WorkItemEvent item = store.load(id);
        append(id, WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), item.milestone(), item.gate(),
                item.progress().finish(0, item.policy().limits().maxCostMillicents(), 0)));
    }

    // --- what the forge says now ---

    void conflictsNow(String tip) {
        openAt(HEAD, "dirty", null);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + tip + "\"}}")));
    }

    /** The base moved from {@code merged} to {@code tip} by one file, and the pull request changes {@link #SHARED_FILE}. */
    void baseMoved(String merged, String tip, String file) {
        compared(merged, tip, file);
        nothingDropped(merged, tip);
        compared(tip, HEAD, SHARED_FILE);
    }

    /** The base went on from {@code merged}, so the other direction shows no file. */
    private void nothingDropped(String merged, String tip) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/compare/" + tip + "..." + merged)).willReturn(okJson("{\"files\":[]}")));
    }

    private void compared(String base, String head, String file) {
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/compare/" + base + "..." + head))
                .willReturn(okJson("{\"files\":[{\"filename\":\"" + file + "\",\"sha\":\"TEST-blob-" + head + "\"}]}")));
    }

    int ticketReads() {
        return forge.countRequestsMatching(getRequestedFor(urlEqualTo("/repos/" + scope + "/issues/61")).build()).getCount();
    }

    int fileReads() {
        return forge.countRequestsMatching(getRequestedFor(urlPathMatching("/repos/" + scope + "/compare/.*")).build()).getCount();
    }

    // --- what the watch did ---

    /** Two passes of the watch write no event, start no run and merge nothing. */
    void theWatchStartsNothing(String id) throws Exception {
        int revision = store.history(id).size();
        long runs = runCount(id);
        watch.check();
        watch.check();
        assertEquals(revision, store.history(id).size(), store.load(id).milestone() + " / " + store.load(id).reason());
        assertEquals(runs, runCount(id));
        assertEquals(0, merges());
    }

    List<WorkItemEvent> marks(String id) {
        return WorkItemTransitions.facts(store.history(id)).stream()
                .filter(event -> WorkAutomaticRetry.AUTOMATIC_RETRY.equals(event.milestone())).toList();
    }

    long repairMarks(String id) {
        return marks(id).stream().filter(mark -> REPAIRS.contains(mark.reason())).count();
    }

    /** The one repair of the head builds: it merges {@code tip} into the held head, and nothing else is asked of it. */
    RunCommand.ExecuteWorkRun repairOf(String id, String tip) throws Exception {
        WorkItemEvent item = store.load(id);
        assertEquals("build", item.phase(), item.reason());
        assertEquals("active", item.workflowStatus(), item.reason());
        assertEquals(1, repairMarks(id));
        int round = fixResource.get(id).rounds().size();
        assertEquals("conflict", batchColumn(id, round, "target_kind"));
        assertEquals(tip, batchColumn(id, round, "base_tip"));
        assertEquals("f", batchColumn(id, round, "superseded"));
        long before = runCount(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals(before + 1, runCount(id));
        assertEquals(tip, fix.mergedBaseTip());
        assertEquals(HEAD, fix.execution().baseCommit());
        return fix;
    }

    /** The item asks for the land approval of the held head, and no build was started for it. */
    void asksForLand(String id) {
        WorkItemEvent item = store.load(id);
        assertEquals("land", item.phase(), item.reason());
        assertEquals("waiting_approval", item.workflowStatus(), item.reason());
        assertEquals("GATE_OPENED", item.milestone());
        assertEquals("OPEN", item.gate().state());
        assertEquals(HEAD, item.gate().artifact());
        assertEquals(0, merges(), "a person answers first");
    }

    List<String> lastMilestones(String id, int count) {
        List<String> milestones = WorkItemTransitions.facts(store.history(id)).stream().map(WorkItemEvent::milestone).toList();
        return milestones.subList(milestones.size() - count, milestones.size());
    }
}
