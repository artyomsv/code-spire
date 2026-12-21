package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkRunBinding;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkStopFixture extends WorkVerifyGateFixture {
    @Inject WorkItemControl control;

    ValidatableResponse post(String id, Object input) {
        return given().contentType("application/json").body(input).post("/api/work-items/" + id + "/stop-land").then();
    }

    ValidatableResponse stop(String id) {
        return post(id, Map.of("expectedRevision", store.history(id).size(), "note", "TEST-stop"));
    }

    void assertBoundHolds(String id) throws Exception {
        assertFalse(heldCommands.isEmpty());
        assertEquals(heldCommands.size(), count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        for (RunCommand.ExecuteWorkRun command : heldCommands) {
            WorkRunBinding work = command.work();
            assertEquals(1, count("""
                    SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=? AND generation=?
                    AND run_id=? AND build_attempt_id=? AND preparation_binding=?
                    """, id, work.generation(), command.runId(), work.buildAttemptId(), work.preparationBinding()));
        }
    }

}
