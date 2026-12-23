package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.orchestrator.factory.RunCommandEmitter;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A person waits for a manual run, so it does not wait for a free slot, but it counts as one in use. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryQueueManualRunIT extends FactoryQueueFixture {

    /** The run belongs to no work item, so the shared clean-up does not know it. */
    @Override
    @AfterEach
    void cleanWork() throws Exception {
        try {
            executeWith("DELETE FROM factory_run WHERE repository_id=?", repository);
        } finally {
            super.cleanWork();
        }
    }

    @Test
    void aManualRunIsSentWithNoSlotFreeAndHoldsOne() throws Exception {
        List<RunCommand> sent = new ArrayList<>();
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override
            public void dispatch(RunCommand command) {
                sent.add(command);
            }
        }, RunCommandEmitter.class);
        workerWithSlots(0);

        given().contentType("application/json").body(request()).when().post("/api/runs").then().statusCode(201);

        assertEquals(1, sent.size());
        assertEquals(1, slotsInUse());
    }

    private String request() {
        String[] coordinates = scope.split("/");
        return mapper.createObjectNode().put("repositoryId", repository.toString()).put("workspace", coordinates[0])
                .put("slug", coordinates[1]).put("providerType", "github").put("baseCommit", BASE)
                .put("prompt", "TEST-task").put("harness", "codex").put("model", model).toString();
    }
}
