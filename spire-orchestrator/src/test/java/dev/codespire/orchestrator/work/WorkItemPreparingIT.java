package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.BuildDefaults;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.path.json.JsonPath;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

/**
 * An item the factory takes on by itself is not counted as one that needs a person (artyomsv/code-spire#613): not in the
 * filter, not in the counts and not in the bell. When the factory's own step fails, or a gate opens although the profile
 * says auto, it is counted.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkItemPreparingIT extends WorkPlanRunFixture {
    private static final String NEEDS_PERSON = "waiting_approval,awaiting_input,suspended";

    @Inject WorkPreparationSweep copySweep;
    @Inject WorkPreparationAttempts attempts;

    private JsonPath list(String statuses) {
        return given().queryParam("repo", repository.toString()).queryParam("status", statuses).get("/api/work-items")
                .then().statusCode(200).extract().jsonPath();
    }

    private boolean approvalInTheBell(int number) {
        List<Map<String, Object>> rows = given().get("/api/attention").then().statusCode(200).extract().jsonPath().getList("$");
        return rows.stream().anyMatch(row -> "WORK_APPROVAL_OPEN".equals(row.get("code")) && Integer.toString(number).equals(row.get("subject")));
    }

    private void assertPreparing(String id, int number) {
        JsonPath needs = list(NEEDS_PERSON);
        assertEquals(List.of(), needs.getList("items.id"));
        assertEquals(0, needs.getInt("total"));
        assertEquals(Map.of("all", 1, "preparing", 1), needs.getMap("counts"));
        JsonPath preparing = list("active,preparing");
        assertEquals(List.of(id), preparing.getList("items.id"));
        assertEquals(List.of(true), preparing.getList("items.preparing"));
        assertTrue(given().get("/api/work-items/" + id).then().statusCode(200).extract().jsonPath().getBoolean("preparing"));
        assertFalse(approvalInTheBell(number));
    }

    private void assertNeedsPerson(String id, String status) {
        JsonPath needs = list(NEEDS_PERSON);
        assertEquals(List.of(id), needs.getList("items.id"));
        assertEquals(List.of(false), needs.getList("items.preparing"));
        assertEquals(Map.of("all", 1, status, 1), needs.getMap("counts"));
        assertEquals(List.of(), list("active,preparing").getList("items.id"));
    }

    private void copiesTickets() {
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                List.of(), null, BuildDefaults.COMPOSED), "TEST-spec-admin");
    }

    @Test
    void aSpecificationTheProfileApprovesNeverNeedsAPerson() throws Exception {
        String id = started("autonomous", 171);

        saga.on(artifact(dispatched(), SPEC));

        assertState(store.load(id), "plan", "awaiting_input", "plan_to_write");
        assertEquals(0, milestones(id, "GATE_OPENED"));
        assertPreparing(id, 171);
    }

    @Test
    void aTicketWhoseSpecificationIsStillToBeWrittenNeedsNobody() throws Exception {
        String id = admit("autonomous", 172);

        assertState(store.load(id), "spec", "awaiting_input", "specification_to_write");
        assertPreparing(id, 172);
    }

    @Test
    void aTicketThatIsStillToBeCopiedNeedsNobodyUntilTheCopyIsRefused() throws Exception {
        copiesTickets();
        String id = admit("autonomous", 173);
        assertState(store.load(id), "spec", "awaiting_input", "specification_required");
        assertPreparing(id, 173);

        execute("DELETE FROM repository_build_defaults WHERE repository_id=?", repository);
        copySweep.sweep();

        assertNeedsPerson(id, "awaiting_input");
    }

    @Test
    void anItemWhoseSpecificationRunIsRefusedNeedsAPerson() throws Exception {
        String id = admit("autonomous", 174);
        executeWith("UPDATE work_source SET enabled=false,revision=revision+1 WHERE id=?", source);

        draftSweep.sweep();

        assertNeedsPerson(id, "awaiting_input");
    }

    /** The factory goes on by itself after the reset. Only a limit that outlasts the waits needs somebody (artyomsv/code-spire#638). */
    @Test
    void anItemThatWaitsForARateLimitNeedsNobodyUntilTheWaitsAreUsedUp() throws Exception {
        String id = admit("autonomous", 180);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/180")).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "600")));
        for (int wait = 0; wait < WorkRateWait.MAX_WAITS; wait++) {
            draftSweep.sweep();
            assertEquals(WorkRateWait.REASON, resource.get(id).preparationHealth().reason());
            assertPreparing(id, 180);
            execute("UPDATE work_item_preparation_attempt SET retry_after=now()-interval '1 second' WHERE work_item_id=?", id);
        }

        draftSweep.sweep();

        assertNeedsPerson(id, "awaiting_input");
    }

    /** A fault leaves no refusal of its own, so without a record the item would be called prepared for ever. */
    @Test
    void anItemWhoseSpecificationRunBreaksNeedsAPerson() throws Exception {
        String id = admit("autonomous", 175);
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() { throw new IllegalStateException("TEST-clock"); }
        }, WorkClock.class);

        draftSweep.sweep();

        assertState(store.load(id), "spec", "awaiting_input", "specification_to_write");
        assertEquals("preparation_failed", resource.get(id).preparationHealth().reason());
        assertNeedsPerson(id, "awaiting_input");
    }

    /** A reason that could not be written stays the reason of the next try; it does not turn into an unknown fault. */
    @Test
    void aReasonThatCannotBeWrittenIsNotReplacedByAnother() throws Exception {
        String id = admit("autonomous", 177);
        List<String> written = new ArrayList<>();
        WorkDraftSweep sweep = new WorkDraftSweep();
        sweep.store = store;
        sweep.defaults = defaults;
        sweep.checks = new BuildSetupChecks() {
            @Override String draftRefusal(BuildDefaults.Defaults setup) { return "build_defaults_missing"; }
        };
        sweep.attempts = new WorkPreparationAttempts() {
            @Override String recordUnanswered(String item, Unanswered read) {
                written.add(read.reason());
                throw new IllegalStateException("TEST-connection lost");
            }
        };

        assertThrows(IllegalStateException.class, () -> sweep.start(id));

        assertEquals(List.of("build_defaults_missing"), written);
    }

    /** A try that fails between two reads of one answer is in both of them or in neither. */
    @Test
    void anAnswerNeverCallsAnItemPreparedAndNamesItsFailure() throws Exception {
        String id = admit("autonomous", 178);
        int revision = store.history(id).size();
        QuarkusMock.installMockForType(new WorkItemListQuery() {
            @Override Set<String> preparing(Connection connection, List<String> ids) throws SQLException {
                Set<String> preparing = super.preparing(connection, ids);
                attempts.record(id, 1, revision, "source_unavailable");
                return preparing;
            }
        }, WorkItemListQuery.class);

        JsonPath before = list("active,preparing");
        assertEquals(List.of(true), before.getList("items.preparing"));
        assertNull(before.get("items[0].preparationHealth"));

        JsonPath after = list(NEEDS_PERSON);
        assertEquals(List.of(false), after.getList("items.preparing"));
        assertEquals("source_unavailable", after.getString("items[0].preparationHealth.reason"));
    }

    /** The failure belongs to the generation it happened in: a new one starts with nobody asked and no reason shown. */
    @Test
    void aFailureOfAnEarlierGenerationAsksNobody() throws Exception {
        String id = admit("autonomous", 179);
        attempts.record(id, 1, store.history(id).size(), "source_unavailable");
        assertNeedsPerson(id, "awaiting_input");

        given().contentType("application/json")
                .body(Map.of("expectedRevision", store.history(id).size(), "readmit", true, "regenerate", true))
                .post("/api/work-items/" + id + "/resume").then().statusCode(200);

        assertState(store.load(id), "spec", "awaiting_input", "specification_to_write");
        assertEquals(2, store.load(id).generation());
        assertEquals(1, count("SELECT count(*) FROM work_item_preparation_attempt WHERE work_item_id=? AND generation=1", id));
        assertPreparing(id, 179);
        assertNull(resource.get(id).preparationHealth());
    }

    /** The plan phase is auto here, and the gate still waits for a person: the mode alone may not hide it. */
    @Test
    void aGateThatOpensUnderAutoNeedsAPerson() throws Exception {
        String id = planRunning("autonomous", 176);

        saga.on(artifact(dispatched(), plan(2).replace("TEST-instruction-2", "Edit `.github/workflows/ci.yml`.")));

        assertState(store.load(id), "plan", "waiting_approval", "plan_written");
        assertNeedsPerson(id, "waiting_approval");
        assertTrue(approvalInTheBell(176));
    }
}
