package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Raise limits on an item that stopped inside its plan or at verify (artyomsv/code-spire#755). */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkLimitRaiseStepsIT extends WorkLimitRaiseFixture {
    /** No item: these requests are refused before one is read. */
    private static final String NO_ITEM = "/api/work-items/TEST-no-item/limit-raise";
    private static final int BUILDS_USED = 2;
    private static final int LOWERED_CEILING = 1;
    private static final int LOWERED_CEILING_TICKET = 391;

    @Test
    void aPlanGoesOnAtTheNextStep() throws Exception {
        String id = stoppedBeforeStepTwo(301);
        long generation = store.load(id).generation();
        LimitRaiseCalls.preview(id).statusCode(200).body("stepsLeft", equalTo(1)).body("limit", equalTo("maxRunsPerItem"));

        grantOneBuild(id);

        assertEquals(STEP_ONE, last().execution().startFromHead());
        assertTrue(last().execution().prompt().contains("TEST-instruction-2"), last().execution().prompt());
        WorkItemEvent item = store.load(id);
        assertState(item, "build", "active", "phase_started");
        assertEquals(generation, item.generation());
        assertEquals(1, item.steps().index());
        assertEquals(3, item.progress().runs());
        assertEquals(3, item.policy().limits().maxRunsPerItem());
    }

    /** A row names the limit of a review only; for the other stops the newest event is not enough. */
    @Test
    void theListLeavesTheLimitOfAPhaseToTheItemsPage() throws Exception {
        String id = stoppedBeforeStepTwo(392);
        assertEquals("maxRunsPerItem", resource.get(id).limitStop().limit());
        given().get("/api/work-items?repo=" + repository).then().statusCode(200)
                .body("items.find { it.id == '" + id + "' }.reason", equalTo("policy_cap_reached"))
                .body("items.find { it.id == '" + id + "' }.limitStop", nullValue());
    }

    /** A lowered ceiling allows one build and two are used: one more build is one that is free, so the maximum becomes three. */
    @Test
    void grantsAFreeBuildBelowALoweredCeiling() throws Exception {
        String id = stoppedBeforeStepTwo(LOWERED_CEILING_TICKET);
        extraProfiles.add(LimitRaiseCalls.newCeiling(policies, repository, limits(LOWERED_CEILING, WALL)).id());

        grantOneBuild(id);

        WorkItemEvent item = store.load(id);
        assertEquals(BUILDS_USED - LOWERED_CEILING + 1, item.extraRuns());
        assertEquals(BUILDS_USED + 1, item.policy().limits().maxRunsPerItem());
    }

    /** The item gets one free build after the used ones, and that build is sent. */
    private void grantOneBuild(String id) {
        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreBuilds(1, runs(BUILDS_USED + 1))).statusCode(200);
        dispatcher.drain();
        assertEquals(BUILDS_USED + 1, heldCommands.size());
    }

    @Test
    void adoptedLimitsContinueTheItem() throws Exception {
        String id = stoppedBeforeStepTwo(302);
        new LimitRaiseCalls.MappedLabel(policies, repository, TWO_RUNS).limitedTo(limits(5, WALL));

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.adoptedLimits(runs(5))).statusCode(200);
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
        new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous").limitedTo(limits(5, MORE_WALL));
        extraProfiles.add(LimitRaiseCalls.newCeiling(policies, repository, limits(3, MORE_WALL)).id());

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.adoptedLimits(
                new WorkLimitRaise.Numbers(3600, 3, 20, MORE_WALL, 2_000_000, 40, 15))).statusCode(200);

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
        new LimitRaiseCalls.MappedLabel(policies, repository, TWO_RUNS).limitedTo(
                new WorkPolicyLimits(3600, 5, 20, WALL, 2_000_000, 40, Set.of("TEST-other/**")), Map.entry(WorkPolicy.Phase.DELIVER, "draft_pr"));

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.adoptedLimits(runs(5))).statusCode(200);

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

        LimitRaiseCalls.post(id, before, LimitRaiseCalls.Raise.adoptedLimits(runs(2))).statusCode(409)
                .body("reason", equalTo("limit_still_reached")).body("detail", equalTo("maxRunsPerItem"));
        // The next build is one of the plan, so more repairs free nothing.
        LimitRaiseCalls.post(id, before, LimitRaiseCalls.Raise.moreRepairs(5, runs(2))).statusCode(409)
                .body("reason", equalTo("limit_still_reached")).body("detail", equalTo("maxRunsPerItem"));

        assertEquals(before, store.history(id).size());
    }

    @Test
    void changedNumbersAreRefused() throws Exception {
        refused(stoppedBeforeStepTwo(306), LimitRaiseCalls.Raise.moreBuilds(1, runs(4)), "limits_changed");
    }

    /** The profile stopped building meanwhile: the limits allow the build and its mode does not. */
    @Test
    void aRefusedContinuationRollsTheDecisionBack() throws Exception {
        String id = stoppedBeforeStepTwo(307);
        new LimitRaiseCalls.MappedLabel(policies, repository, TWO_RUNS).limitedTo(limits(2, WALL), Map.entry(WorkPolicy.Phase.BUILD, "off"));

        refused(id, LimitRaiseCalls.Raise.moreBuilds(1, runs(3)), "build_off");
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void aViewerIsForbidden() {
        LimitRaiseCalls.preview("TEST-no-item").statusCode(403);
        LimitRaiseCalls.post("TEST-no-item", 1, LimitRaiseCalls.Raise.moreBuilds(1, runs(3))).statusCode(403);
    }

    @Test
    void aNoteIsRequired() {
        LimitRaiseCalls.Raise oneBuild = LimitRaiseCalls.Raise.moreBuilds(1, runs(3));
        badRequest(body(" ", oneBuild));
        badRequest(body("T".repeat(1001), oneBuild));
        badRequest(body(LimitRaiseCalls.NOTE, LimitRaiseCalls.Raise.moreBuilds(0, runs(3))));
        badRequest(body(LimitRaiseCalls.NOTE, LimitRaiseCalls.Raise.moreBuilds(51, runs(3))));
        badRequest(body(LimitRaiseCalls.NOTE, new LimitRaiseCalls.Raise(true, -1, 0, runs(3))));
        badRequest(body(LimitRaiseCalls.NOTE, new LimitRaiseCalls.Raise(true, 0, -1, runs(3))));
        badRequest(body(LimitRaiseCalls.NOTE, LimitRaiseCalls.Raise.moreRepairs(51, runs(3))));
        Map<String, Object> unconfirmed = body(LimitRaiseCalls.NOTE, oneBuild);
        unconfirmed.remove("newLimits");
        badRequest(unconfirmed);
        given().contentType("application/json").body(body(LimitRaiseCalls.NOTE, oneBuild)).post(NO_ITEM).then().statusCode(404);
        Map<String, Object> withoutRepairs = body(LimitRaiseCalls.NOTE, oneBuild);
        withoutRepairs.remove("extraRepairs");
        given().contentType("application/json").body(withoutRepairs).post(NO_ITEM).then().statusCode(404);
    }

    private static Map<String, Object> body(String note, LimitRaiseCalls.Raise raise) {
        return new HashMap<>(Map.of("expectedRevision", 1, "adoptLimits", raise.adoptLimits(), "extraRuns", raise.extraRuns(),
                "extraRepairs", raise.extraRepairs(), "note", note, "newLimits", raise.numbers()));
    }

    private static void badRequest(Map<String, Object> body) {
        given().contentType("application/json").body(body).post(NO_ITEM).then().statusCode(400);
    }

    @Test
    void thePreviewNamesTheProfilesAndTheCeiling() throws Exception {
        String id = stoppedBeforeStepTwo(309);
        WorkPolicy.Profile raised = new LimitRaiseCalls.MappedLabel(policies, repository, TWO_RUNS).limitedTo(limits(5, WALL));
        int before = store.history(id).size();

        LimitRaiseCalls.preview(id).statusCode(200)
                .body("revision", equalTo(before)).body("phase", equalTo("build")).body("extraRuns", equalTo(0))
                .body("profiles", hasSize(1)).body("profiles[0].name", equalTo(raised.name())).body("profiles[0].version", equalTo(2))
                .body("ceiling.name", equalTo(profiles.get("autonomous").name())).body("ceiling.version", equalTo(1))
                .body("admitted.name", equalTo(raised.name())).body("admitted.version", equalTo(1))
                .body("used.runs", equalTo(2)).body("used.steps", equalTo(1))
                .body("repairs", equalTo(false)).body("extraRepairs", equalTo(0)).body("used.repairs", equalTo(0))
                .body("now.maxRunsPerItem", equalTo(2)).body("adopted.maxRunsPerItem", equalTo(5))
                .body("now.maxRepairsPerItem", equalTo(15)).body("adopted.maxRepairsPerItem", equalTo(15));

        assertEquals(before, store.history(id).size());
    }

    @Test
    @TestSecurity(user = "TEST-raise-admin", roles = "spire-admin")
    void theHistoryNamesTheOperatorAndBothNumbers() throws Exception {
        String id = stoppedBeforeStepTwo(310);
        assertEquals("maxRunsPerItem", resource.get(id).limitStop().limit());

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreBuilds(1, runs(3))).statusCode(200);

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
        assertEquals(0, entry.raise().extraRepairs());
        assertEquals(List.of(WorkLimitRaise.ProfileRef.of(policies.get(repository).mappings().get(TWO_RUNS))), entry.raise().profiles());
        assertEquals(profiles.get("autonomous").name(), entry.raise().ceiling().name());
        assertTrue(WorkItemMilestones.operatorSubjects(store.history(id)).contains("TEST-raise-admin"));
    }

    /** The profile with the higher precedence is the selected one, and the other one has the lower limit. */
    @Test
    void theHistoryNamesEveryProfileThatTookPart() throws Exception {
        String id = stoppedBeforeStepTwo(311);
        labelled(311, List.of("TEST-autonomous", TWO_RUNS));
        LimitRaiseCalls.preview(id).statusCode(200).body("profiles", hasSize(2));

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreBuilds(1, runs(3))).statusCode(200);

        Map<String, WorkPolicy.Profile> mapped = policies.get(repository).mappings();
        WorkItemResource.Milestone entry = resource.get(id).events().stream().filter(event -> event.raise() != null).findFirst().orElseThrow();
        assertEquals(Set.of(WorkLimitRaise.ProfileRef.of(mapped.get("TEST-autonomous")), WorkLimitRaise.ProfileRef.of(mapped.get(TWO_RUNS))),
                Set.copyOf(entry.raise().profiles()));
        assertEquals(2, entry.raise().profiles().size());
    }

    /** The ticket now has these labels, all put on by the allowed actor. */
    private void labelled(int number, List<String> labels) {
        ObjectNode ticket = mapper.createObjectNode().put("id", 50000 + number).put("number", number)
                .put("repository_url", forge.baseUrl() + "/repos/" + scope).put("html_url", forge.baseUrl() + "/" + scope + "/issues/" + number)
                .put("title", "TEST-prepared-task").put("body", "TEST-identical task").put("state", "open");
        ArrayNode names = ticket.putArray("labels");
        ArrayNode timeline = mapper.createArrayNode();
        for (String label : labels) {
            names.add(label);
            ObjectNode event = timeline.addObject().put("id", 1000 + timeline.size()).put("event", "labeled").put("created_at", "2026-09-14T00:00:00Z");
            event.putObject("label").put("name", label);
            event.putObject("actor").put("id", 900123);
        }
        forge.stubFor(get(urlEqualTo(issuePath(number))).willReturn(okJson(ticket.toString())));
        forge.stubFor(get(urlEqualTo(issuePath(number) + "/timeline?per_page=100&page=1")).willReturn(okJson(timeline.toString())));
    }
}
