package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.work.WorkGate;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A land fix clones the branch of its pull request, also when it is retried, so it needs no build store. */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandFixRetryStoreIT extends WorkLandFixture {

    private final List<String> asked = new ArrayList<>();

    @AfterEach
    void forgetTheStore() throws Exception {
        new SelectedStores(dataSource).clear();
    }

    @Test
    void aRetryInsideALandFixAsksNoStore() throws Exception {
        String id = approved();
        UUID buildStore = new SelectedStores(dataSource).select("a");
        WorkBuildStoreCase.silentStores(new HashSet<>(Set.of(buildStore)), asked);
        openAt(HEAD, "unstable", "failure");
        land.drain();
        drainFix();
        RunCommand.ExecuteWorkRun fix = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), "f".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withHeldIn(HeldIn.store(buildStore)));
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        WorkGate gate = store.load(id).gate();

        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-retry-" + UUID.randomUUID(), true, null,
                "TEST-land-admin").status());
        drainFix();

        assertNull(heldCommands.getLast().execution().startFromRunId());
        assertEquals(List.of(), asked);
    }
}
