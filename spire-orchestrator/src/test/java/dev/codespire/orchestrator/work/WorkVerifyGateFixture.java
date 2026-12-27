package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** A prepared build parked at its verify result gate, for the gate evidence and replacement tests. */
abstract class WorkVerifyGateFixture extends WorkPreparedFixture {
    @Inject RunResultSaga saga;

    WorkItemEvent openUnverified() throws Exception {
        WorkItemEvent item = open(command -> unverified(command, "tool_missing"));
        assertEquals("verify_unverified", item.reason());
        return item;
    }

    WorkItemEvent openFailed() throws Exception {
        WorkItemEvent item = open(this::failed);
        assertEquals("verify_failed", item.reason());
        return item;
    }

    private WorkItemEvent open(Function<RunCommand.VerifyWork, RunVerification.RunWorkVerified> result) throws Exception {
        String id = admit("autonomous", 91);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40),
                List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        verifier.drain();
        verifyResults.apply(result.apply(verifies.getLast()));
        WorkItemEvent item = store.load(id);
        assertEquals("waiting_approval", item.workflowStatus());
        return item;
    }

    void append(WorkItemEvent item) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                store.appendDecision(c, store.history(item.workItemId()), item, "TEST-observation");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    WorkItemTransitions.Outcome rejectGate(WorkGate gate) {
        return transitions.answer(gate.id(), gate.version(), "TEST-stop", false, "TEST-finished", "TEST-admin");
    }

    ValidatableResponse accept(WorkGate gate) {
        return given().contentType("application/json")
                .body(new WorkGateResource.Acceptance(gate.version(), "TEST-accept", "TEST-reviewed"))
                .post("/api/approvals/" + gate.id() + "/accept-unverified").then();
    }
}
