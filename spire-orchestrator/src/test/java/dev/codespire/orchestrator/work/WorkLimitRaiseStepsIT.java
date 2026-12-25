package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Raise limits on an item that stopped inside its plan, at verify or at deliver (artyomsv/code-spire#755). */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkLimitRaiseStepsIT extends WorkStepsFixture {
    private static final String STEP_ONE = "2".repeat(40);
    private static final String TWO_RUNS = "TEST-two-runs";
    private static final long WALL = 7200;
    private static final long MORE_WALL = 14400;
    /** No item: these requests are refused before one is read. */
    private static final String NO_ITEM = "/api/work-items/TEST-no-item/limit-raise";

    private static WorkLimitRaise.Numbers runs(long value) {
        return new WorkLimitRaise.Numbers(3600, value, 20, WALL, 2_000_000, 40);
    }

    private static WorkPolicyLimits limits(long runs, long wall) {
        return new WorkPolicyLimits(3600, runs, 20, wall, 2_000_000, 40, Set.of("TEST-sensitive/**"));
    }

    /** Step 1 needed both runs of the item, so step 2 was refused at the limit. */
    private String stoppedBeforeStepTwo(int number) throws Exception {
        String id = building("two-runs", number, 2);
        failVerify(id, "1".repeat(40), "TEST-decision-1-first-try");
        assertEquals(200, retry(id).status());
        dispatcher.drain();
        passStep(id, STEP_ONE, "TEST-decision-1");
        assertState(store.load(id), "build", "stopped", "policy_cap_reached");
        return id;
    }

    /** A plan of one step whose build ends when the item has used {@code wall} seconds. */
    private String builtWithin(int number, long wall) throws Exception {
        String id = building("autonomous", number, 1);
        RunCommand.ExecuteWorkRun build = last();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), STEP_ONE, List.of("TEST-task.txt"), Map.of("INPUT", 1L),
                wall - store.load(id).progress().wallSeconds()).withStepSummary(new StepSummary(List.of("TEST-decision-1"), List.of(), List.of())));
        return id;
    }

    private void refused(String id, long extraRuns, WorkLimitRaise.Numbers numbers, String reason) {
        int before = store.history(id).size();
        WorkItemEvent item = store.load(id);
        LimitRaiseCalls.post(id, before, false, extraRuns, numbers).statusCode(409).body("reason", equalTo(reason));
        assertEquals(before, store.history(id).size());
        assertEquals(item, store.load(id));
    }

    @Test
    void aPlanGoesOnAtTheNextStep() throws Exception {
        String id = stoppedBeforeStepTwo(301);
        long generation = store.load(id).generation();
        LimitRaiseCalls.preview(id).statusCode(200).body("stepsLeft", equalTo(1)).body("limit", equalTo("maxRunsPerItem"));

        LimitRaiseCalls.post(id, store.history(id).size(), false, 1, runs(3)).statusCode(200);
        dispatcher.drain();

        assertEquals(3, heldCommands.size());
        assertEquals(STEP_ONE, last().execution().startFromHead());
        assertTrue(last().execution().prompt().contains("TEST-instruction-2"), last().execution().prompt());
        WorkItemEvent item = store.load(id);
        assertState(item, "build", "active", "phase_started");
        assertEquals(generation, item.generation());
        assertEquals(1, item.steps().index());
        assertEquals(3, item.progress().runs());
        assertEquals(3, item.policy().limits().maxRunsPerItem());
    }

    @Test
    void adoptedLimitsContinueTheItem() throws Exception {
        String id = stoppedBeforeStepTwo(302);
        LimitRaiseCalls.mapProfile(policies, repository, TWO_RUNS, limits(5, WALL));

        LimitRaiseCalls.post(id, store.history(id).size(), true, 0, runs(5)).statusCode(200);
        dispatcher.drain();

        assertEquals(3, heldCommands.size());
        WorkItemEvent item = store.load(id);
        assertEquals(5, item.admittedLimits().maxRunsPerItem());
        assertEquals(5, item.policy().limits().maxRunsPerItem());
        assertEquals(0, item.extraRuns());
    }

    /** The ceiling allows fewer builds for a while; adopting more time must not make that lower number the item's own. */
    @Test
    void adoptNeverLowersThePin() throws Exception {
        String id = builtWithin(303, WALL);
        assertState(store.load(id), "verify", "stopped", "policy_cap_reached");
        LimitRaiseCalls.mapProfile(policies, repository, "TEST-autonomous", limits(5, MORE_WALL));
        extraProfiles.add(LimitRaiseCalls.newCeiling(policies, repository, limits(3, MORE_WALL)).id());

        LimitRaiseCalls.post(id, store.history(id).size(), true, 0, new WorkLimitRaise.Numbers(3600, 3, 20, MORE_WALL, 2_000_000, 40))
                .statusCode(200);

        assertEquals("active", store.load(id).workflowStatus(), store.load(id).reason());
        assertEquals(5, store.load(id).admittedLimits().maxRunsPerItem());
        extraProfiles.add(LimitRaiseCalls.newCeiling(policies, repository, limits(5, MORE_WALL)).id());
        WorkItemEvent item = store.load(id);
        assertEquals(5, transitions.select(transitions.observe(item), item).limits().maxRunsPerItem());
    }

    @Test
    void modesAndProtectedPathsStay() throws Exception {
        String id = stoppedBeforeStepTwo(304);
        WorkItemEvent before = store.load(id);
        LimitRaiseCalls.mapProfile(policies, repository, TWO_RUNS,
                new WorkPolicyLimits(3600, 5, 20, WALL, 2_000_000, 40, Set.of("TEST-other/**")), Map.entry(WorkPolicy.Phase.DELIVER, "draft_pr"));

        LimitRaiseCalls.post(id, store.history(id).size(), true, 0, runs(5)).statusCode(200);

        WorkItemEvent after = store.load(id);
        assertEquals(5, after.admittedLimits().maxRunsPerItem());
        assertEquals(before.admittedModes(), after.admittedModes());
        assertEquals(before.admittedProfile(), after.admittedProfile());
        assertEquals(before.admittedLimits().protectedPaths(), after.admittedLimits().protectedPaths());
        assertFalse(after.admittedLimits().protectedPaths().contains("TEST-other/**"));
    }

    @Test
    void aLimitThatIsStillReachedRecordsNothing() throws Exception {
        String id = stoppedBeforeStepTwo(305);
        int before = store.history(id).size();

        LimitRaiseCalls.post(id, before, true, 0, runs(2)).statusCode(409)
                .body("reason", equalTo("limit_still_reached")).body("detail", equalTo("maxRunsPerItem"));

        assertEquals(before, store.history(id).size());
    }

    @Test
    void changedNumbersAreRefused() throws Exception {
        refused(stoppedBeforeStepTwo(306), 1, runs(4), "limits_changed");
    }

    /** The profile stopped building meanwhile: the limits allow the build and its mode does not. */
    @Test
    void aRefusedContinuationRollsTheDecisionBack() throws Exception {
        String id = stoppedBeforeStepTwo(307);
        LimitRaiseCalls.mapProfile(policies, repository, TWO_RUNS, limits(2, WALL), Map.entry(WorkPolicy.Phase.BUILD, "off"));

        refused(id, 1, runs(3), "build_off");
    }

    @Test
    void aBuildThatWasEndedCannotBeRaised() throws Exception {
        String id = builtWithin(308, WALL - 1);
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        assertState(store.load(id), "deliver", "stopped", "policy_cap_reached");
        Instant stoppedAt = store.history(id).getLast().occurredAt();
        assertEquals(stoppedAt.plusSeconds(3600), resource.get(id).limitStop().buildKeptUntil());
        LimitRaiseCalls.preview(id).statusCode(200);
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) { WorkRunHoldOutbox.holdRunsOf(c, id); }
            catch (SQLException failure) { throw new IllegalStateException(failure); }
        });

        LimitRaiseCalls.preview(id).statusCode(409).body("reason", equalTo("limit_build_ended"));
        refused(id, 1, runs(6), "limit_build_ended");
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void aViewerIsForbidden() {
        LimitRaiseCalls.preview("TEST-no-item").statusCode(403);
        LimitRaiseCalls.post("TEST-no-item", 1, false, 1, runs(3)).statusCode(403);
    }

    @Test
    void aNoteIsRequired() {
        badRequest(body(" ", 1, false));
        badRequest(body("T".repeat(1001), 1, false));
        badRequest(body(LimitRaiseCalls.NOTE, 0, false));
        badRequest(body(LimitRaiseCalls.NOTE, 51, false));
        badRequest(body(LimitRaiseCalls.NOTE, -1, true));
        Map<String, Object> unconfirmed = body(LimitRaiseCalls.NOTE, 1, false);
        unconfirmed.remove("newLimits");
        badRequest(unconfirmed);
        given().contentType("application/json").body(body(LimitRaiseCalls.NOTE, 1, false)).post(NO_ITEM).then().statusCode(404);
    }

    private static Map<String, Object> body(String note, long extraRuns, boolean adopt) {
        return new HashMap<>(Map.of("expectedRevision", 1, "adoptLimits", adopt, "extraRuns", extraRuns, "note", note, "newLimits", runs(3)));
    }

    private static void badRequest(Map<String, Object> body) {
        given().contentType("application/json").body(body).post(NO_ITEM).then().statusCode(400);
    }

    @Test
    void thePreviewNamesTheProfilesAndTheCeiling() throws Exception {
        String id = stoppedBeforeStepTwo(309);
        WorkPolicy.Profile raised = LimitRaiseCalls.mapProfile(policies, repository, TWO_RUNS, limits(5, WALL));
        int before = store.history(id).size();

        LimitRaiseCalls.preview(id).statusCode(200)
                .body("revision", equalTo(before)).body("phase", equalTo("build")).body("extraRuns", equalTo(0))
                .body("profiles", hasSize(1)).body("profiles[0].name", equalTo(raised.name())).body("profiles[0].version", equalTo(2))
                .body("ceiling.name", equalTo(profiles.get("autonomous").name())).body("ceiling.version", equalTo(1))
                .body("admitted.name", equalTo(raised.name())).body("admitted.version", equalTo(1))
                .body("used.runs", equalTo(2)).body("used.steps", equalTo(1))
                .body("now.maxRunsPerItem", equalTo(2)).body("adopted.maxRunsPerItem", equalTo(5));

        assertEquals(before, store.history(id).size());
    }

    @Test
    @TestSecurity(user = "TEST-raise-admin", roles = "spire-admin")
    void theHistoryNamesTheOperatorAndBothNumbers() throws Exception {
        String id = stoppedBeforeStepTwo(310);
        assertEquals("maxRunsPerItem", resource.get(id).limitStop().limit());

        LimitRaiseCalls.post(id, store.history(id).size(), false, 1, runs(3)).statusCode(200);

        WorkItemResource.View view = resource.get(id);
        assertNull(view.limitStop());
        List<WorkItemResource.Milestone> told = view.events().stream().filter(entry -> entry.raise() != null).toList();
        assertEquals(1, told.size(), "later events carry the raise and do not tell of it");
        WorkItemResource.Milestone entry = told.getFirst();
        assertEquals("LIMITS_RAISED", entry.type());
        assertEquals("TEST-raise-admin", entry.operator());
        assertEquals(LimitRaiseCalls.NOTE, entry.note());
        assertEquals(runs(2), entry.raise().from());
        assertEquals(runs(3), entry.raise().to());
        assertFalse(entry.raise().adopted());
        assertEquals(1, entry.raise().extraRuns());
        assertEquals(policies.get(repository).mappings().get(TWO_RUNS).name(), entry.raise().profile().name());
        assertEquals(profiles.get("autonomous").name(), entry.raise().ceiling().name());
        assertTrue(WorkItemMilestones.operatorSubjects(store.history(id)).contains("TEST-raise-admin"));
    }
}
