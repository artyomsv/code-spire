package dev.codespire.orchestrator.work;

import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Raise limits on an item whose review fix loop, or whose review, stopped at a limit (artyomsv/code-spire#755). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkLimitRaiseReviewIT extends WorkReviewChecksFixture {
    private static final String TWO_RUNS = "TEST-autonomous-two-runs";
    private static final long WALL = 7200;
    private static final long MORE_WALL = 14400;

    private static WorkLimitRaise.Numbers numbers(long runs, long wall, long repairs) {
        return new WorkLimitRaise.Numbers(3600, runs, 20, wall, 2_000_000, 40, repairs);
    }

    private static WorkLimitRaise.Numbers repairs(long value) {
        return numbers(2, WALL, value);
    }

    private static WorkPolicyLimits limits(long runs, long wall) {
        return new WorkPolicyLimits(3600, runs, 20, wall, 2_000_000, 40, Set.of("TEST-sensitive/**"));
    }

    /** The item's last repair was pushed and failed its checks too. @return that repair */
    private RunCommand.ExecuteWorkRun checksFailedAtTheRepairLimit(String id) throws Exception {
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        failedChecks(id);
        observer.advance(id);
        RunCommand.ExecuteWorkRun first = dispatchedFix();
        pushed(id, first, built(id, first, FIXED));
        failedChecks(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_item_limit_reached", FIXED);
        return first;
    }

    private long raises(String id) {
        return WorkItemTransitions.facts(store.history(id)).stream().filter(event -> "LIMITS_RAISED".equals(event.milestone())).count();
    }

    /** The profile and the ceiling allow more time, and the admin adopts it. */
    private void moreTimeAdopted(String id) {
        new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous-land").limitedTo(limits(5, MORE_WALL));
        extraProfiles.add(LimitRaiseCalls.newCeiling(policies, repository, limits(5, MORE_WALL)).id());
        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.adoptedLimits(
                numbers(5, MORE_WALL, 15))).statusCode(200);
    }

    @Test void moreRepairsStartThePendingCheckRepairOnTheSameHead() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        RunCommand.ExecuteWorkRun first = checksFailedAtTheRepairLimit(id);
        assertEquals("maxRepairsPerItem", resource.get(id).limitStop().limit());
        assertNull(resource.get(id).limitStop().buildKeptUntil(), "nothing of a delivered build is given up");

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreRepairs(5, repairs(20))).statusCode(200);
        observer.advance(id);
        RunCommand.ExecuteWorkRun next = dispatchedFix();

        assertEquals(FIXED, next.execution().baseCommit());
        assertEquals(first.execution().branch(), next.execution().branch());
        assertTrue(next.execution().prompt().contains("TS9999"), next.execution().prompt());
        WorkItemEvent item = store.load(id);
        assertEquals(901, item.progress().execution().pullRequest().number());
        assertEquals(1, item.progress().runs());
        assertEquals(16, item.progress().repairs());
        assertEquals(2, item.policy().limits().maxRunsPerItem());
        assertEquals(20, item.maxRepairs());
        assertEquals(0, item.extraRuns());
        assertEquals(2, item.admittedLimits().maxRunsPerItem());
        assertEquals(1, policies.get(repository).mappings().get(TWO_RUNS).version());
        assertEquals(2, policies.get(repository).mappings().get(TWO_RUNS).limits().maxRunsPerItem());
        WorkItemResource.View view = resource.get(id);
        assertNull(view.limitStop());
        assertEquals(20, view.maxRepairs());
        WorkItemResource.Raise told = view.events().stream().map(WorkItemResource.Milestone::raise).filter(Objects::nonNull).findFirst().orElseThrow();
        assertEquals(5, told.extraRepairs());
        assertEquals(0, told.extraRuns());
        assertEquals(repairs(15), told.from());
        assertEquals(repairs(20), told.to());
    }

    /** A repair comes next here, so builds of the plan free nothing. */
    @Test void moreBuildsFreeNoRepair() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        checksFailedAtTheRepairLimit(id);
        int before = store.history(id).size();

        LimitRaiseCalls.post(id, before, LimitRaiseCalls.Raise.moreBuilds(5, numbers(7, WALL, 15))).statusCode(409)
                .body("reason", equalTo("limit_still_reached")).body("detail", equalTo("maxRepairsPerItem"));

        assertEquals(before, store.history(id).size());
    }

    /** Both totals are state: a later raise that adopts more time, alone or with builds, keeps the repairs granted before. */
    @ParameterizedTest @ValueSource(longs = {0, 2})
    void aLaterRaiseKeepsBothTotals(long builds) throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        checksFailedAtTheRepairLimit(id);
        LimitRaiseCalls.post(id, store.history(id).size(), new LimitRaiseCalls.Raise(false, 1, 1, numbers(3, WALL, 16))).statusCode(200);
        wallUsed(id, WALL);
        observer.advance(id);
        handedAtReview(id, "review_fix_item_limit_reached", FIXED);
        new LimitRaiseCalls.MappedLabel(policies, repository, TWO_RUNS).limitedTo(limits(5, MORE_WALL));
        extraProfiles.add(LimitRaiseCalls.newCeiling(policies, repository, limits(5, MORE_WALL)).id());
        LimitRaiseCalls.preview(id).statusCode(200).body("limit", equalTo("maxWallClockSeconds"))
                .body("repairs", equalTo(true)).body("extraRuns", equalTo(1)).body("extraRepairs", equalTo(1))
                .body("now.maxRunsPerItem", equalTo(3)).body("now.maxRepairsPerItem", equalTo(16))
                .body("adopted.maxRunsPerItem", equalTo(6)).body("adopted.maxRepairsPerItem", equalTo(16));

        LimitRaiseCalls.post(id, store.history(id).size(), new LimitRaiseCalls.Raise(true, builds, 0, numbers(6 + builds, MORE_WALL, 16)))
                .statusCode(200);

        WorkItemEvent item = store.load(id);
        assertEquals("active", item.workflowStatus(), item.reason());
        assertEquals(1 + builds, item.extraRuns());
        assertEquals(1, item.raise().extraRepairs());
        assertEquals(16, item.maxRepairs());
    }

    @Test void aConflictRepairStarts() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        RunCommand.ExecuteWorkRun first = firstBatch(id);
        pushed(id, first, built(id, first, FIXED));
        waitingOnConflict(id);
        conflicts(FIXED);
        observer.advance(id);
        handedAtReview(id, "review_fix_conflict_limit_reached", FIXED);

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreRepairs(1, repairs(16))).statusCode(200);
        observer.advance(id);
        RunCommand.ExecuteWorkRun next = dispatchedFix();

        assertEquals(FIXED, next.execution().baseCommit());
        assertEquals(TIP, next.mergedBaseTip());
    }

    /** The fix ran until the item's time was used up, so nothing of it was verified or pushed. */
    @Test void aFixStoppedByWallTimeIsMadeAgain() throws Exception {
        String id = delivered(61);
        RunCommand.ExecuteWorkRun fix = firstBatch(id);
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), WALL)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of())));
        handedAtReview(id, "review_fix_stopped", HEAD);
        assertEquals("maxWallClockSeconds", resource.get(id).limitStop().limit());

        moreTimeAdopted(id);
        observer.advance(id);

        RunCommand.ExecuteWorkRun again = dispatchedFix();
        assertNotEquals(fix.runId(), again.runId());
        assertEquals(HEAD, again.execution().baseCommit());
    }

    /** The repairs are used up too, so only the cancel itself keeps the raise away. */
    @Test void aCancelledFixIsNotOffered() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        failedChecks(id);
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        saga.on(new RunResult.RunFailed(fix.runId(), "CANCELLED", "TEST cancelled", false, Map.of("INPUT", 1L), List.of()));
        handedAtReview(id, "review_fix_stopped", HEAD);

        LimitRaiseCalls.preview(id).statusCode(409).body("reason", equalTo("limit_raise_unavailable"));
        assertNull(resource.get(id).limitStop());
        int before = store.history(id).size();
        LimitRaiseCalls.post(id, before, LimitRaiseCalls.Raise.moreRepairs(1, repairs(16))).statusCode(409)
                .body("reason", equalTo("limit_raise_unavailable"));
        assertEquals(before, store.history(id).size());
    }

    /** The time ran out between the push and the review, so the item stopped at review with its pull request open. */
    @Test void aReviewStoppedWithItsPullRequestOpenGoesOn() throws Exception {
        String id = admit("autonomous-land", 61);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun build = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), HEAD, List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        UUID attempt = verifyPassed(id);
        delivery.advance(attempt);
        saga.on(new RunResult.RunFinished(build.runId(), "refs/heads/" + build.execution().branch(), List.of("TEST-file"), List.of(),
                Map.of("INPUT", 7L), false, List.of()));
        wallUsed(id, WALL);
        delivery.advance(attempt);
        WorkItemEvent stopped = store.load(id);
        assertEquals("review", stopped.phase());
        assertEquals("stopped", stopped.workflowStatus());
        assertEquals("policy_cap_reached", stopped.reason());

        moreTimeAdopted(id);

        assertEquals("active", store.load(id).workflowStatus(), store.load(id).reason());
        assertEquals(901, store.load(id).progress().execution().pullRequest().number());
        reviewedAt(id, HEAD);
        observer.advance(id);
        assertEquals("land", store.load(id).phase(), store.load(id).reason());
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        assertEquals(1, heldCommands.size(), "nothing is built again");
    }

    @Test void twoClicksGrantOnceAndStartOneRepair() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        checksFailedAtTheRepairLimit(id);
        int revision = store.history(id).size();

        try (ExecutorService clicks = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Integer> one = clicks.submit(() -> click(id, revision));
            Future<Integer> two = clicks.submit(() -> click(id, revision));
            assertEquals(List.of(200, 409), List.of(one.get(60, TimeUnit.SECONDS), two.get(60, TimeUnit.SECONDS)).stream().sorted().toList());
        }

        assertEquals(1, raises(id));
        assertEquals(1, store.load(id).raise().extraRepairs());
        observer.advance(id);
        dispatchedFix();
        assertEquals(3, heldCommands.size());
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(16, store.load(id).progress().repairs());
    }

    private static int click(String id, int revision) {
        return LimitRaiseCalls.post(id, revision, LimitRaiseCalls.Raise.moreRepairs(1, repairs(16))).extract().statusCode();
    }

    /** The admission pins the limits; only the admin's act takes the raised profile over. */
    @Test void aRaisedProfileAloneChangesNothing() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        checksFailedAtTheRepairLimit(id);
        new LimitRaiseCalls.MappedLabel(policies, repository, TWO_RUNS).limitedTo(limits(5, WALL));
        observedAgain(id);
        observer.advance(id);
        dispatcher.drain();

        WorkItemEvent item = store.load(id);
        assertEquals("awaiting_input", item.workflowStatus());
        assertEquals("review_fix_item_limit_reached", item.reason());
        assertEquals(2, item.policy().limits().maxRunsPerItem());
        assertEquals(2, heldCommands.size());
        assertEquals(0, raises(id));
        LimitRaiseCalls.preview(id).statusCode(200).body("limit", equalTo("maxRepairsPerItem"))
                .body("repairs", equalTo(true)).body("extraRepairs", equalTo(0)).body("used.runs", equalTo(1)).body("used.repairs", equalTo(15))
                .body("now.maxRunsPerItem", equalTo(2)).body("adopted.maxRunsPerItem", equalTo(5))
                .body("now.maxRepairsPerItem", equalTo(15)).body("adopted.maxRepairsPerItem", equalTo(15));
    }
}
