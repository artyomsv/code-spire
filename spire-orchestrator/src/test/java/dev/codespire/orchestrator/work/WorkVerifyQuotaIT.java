package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A check the runtime had no room for, from the run worker's result to the item's open gate. */
@QuarkusTest
@TestSecurity(user = "TEST-verify-admin", roles = "spire-admin")
class WorkVerifyQuotaIT extends WorkPreparedFixture {

    private static final int ISSUE = 91;

    private static final long WALL_SECONDS = 9;

    @Inject
    RunResultSaga saga;

    /** A prepared item whose build reached its checkpoint and whose verify was sent. */
    private String checking() throws Exception {
        String id = admit("autonomous", ISSUE);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun build = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"),
                Map.of("INPUT", 7L), WALL_SECONDS));
        verifier.drain();
        return id;
    }

    @Test
    void aFullQuotaReachesTheGateByItsName() throws Exception {
        String id = checking();

        verifyResults.apply(unverified(verifies.getLast(), "runtime_quota_full"));

        WorkItemEvent item = store.load(id);
        assertEquals("verify_unverified", item.reason());
        assertEquals("OPEN", item.gate().state());
        assertEquals("runtime_quota_full", item.progress().execution().verification().reason());
    }
}
