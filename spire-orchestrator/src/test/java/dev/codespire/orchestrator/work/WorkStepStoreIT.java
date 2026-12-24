package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A plan step that starts from a build in one store while another store is selected. */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkStepStoreIT extends WorkStepsFixture {

    @Inject EncryptionService encryption;

    @AfterEach
    void forgetTheStores() throws Exception {
        new SelectedStores(dataSource).clear();
    }

    /** There is no build, so the run page names no place and no reason. */
    @Test
    void aStepThatCommittedNothingIsKeptNowhere() throws Exception {
        new SelectedStores(dataSource).select("a");
        building("autonomous", 202, 2);
        RunCommand.ExecuteWorkRun first = last();

        saga.on(new RunResult.RunWorkReady(first.runId(), first.work(), first.execution().baseCommit(), List.of(),
                Map.of("INPUT", 1L), 9).withEmpty(true));

        var publication = runs.find(first.runId()).orElseThrow().publication();
        assertNotNull(publication.readyAt());
        assertNull(publication.heldIn());
        assertNull(publication.heldWhy());
    }

    @Test
    void theNextStepReadsTheOldStoreAndWritesTheSelectedOne() throws Exception {
        // The step waits while the store of the build before it is silent, and nothing listens at the address of this one.
        WorkBuildStoreCase.silentStores(Set.of(), new ArrayList<>());
        SelectedStores stores = new SelectedStores(dataSource);
        UUID old = stores.select("a");
        String id = building("autonomous", 201, 2);
        RunCommand.ExecuteWorkRun first = last();
        assertNull(first.startStore());
        UUID selected = stores.select("b");

        saga.on(ready(first, "1".repeat(40), "TEST-decision-1").withHeldIn(HeldIn.store(old)));
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        dispatcher.drain();

        RunCommand.ExecuteWorkRun second = last();
        assertEquals(first.runId(), second.execution().startFromRunId());
        assertEquals("build", store.load(id).phase());
        assertEquals(selected, second.store().id());
        assertEquals(old, second.startStore().id());
        assertEquals("a", mapper.readValue(encryption.decryptString(second.startStore().connection(),
                SealedBuildStore.aadForRun(second.runId())), BuildStoreConnection.class).pathPrefix());
    }
}
