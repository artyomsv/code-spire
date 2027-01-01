package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A land fix clones the branch of its pull request, so any host will do. */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandFixHostIT extends WorkLandFixture {

    @Inject WorkStarts starts;
    @Inject FactoryQueueRows queueRows;

    @Test
    void aLandFixMayGoToAnyHost() throws Exception {
        String id = approved();
        executeWith("UPDATE factory_run SET held_in='DISK',held_host=? WHERE work_item_id=?", HeldIn.disk(null).at("docker:TEST-a").host(), id);
        openAt(HEAD, "unstable", "failure");
        land.drain();
        UUID fix = store.load(id).progress().attemptId();

        starts.fill();

        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE attempt_id=? AND start_known AND start_run_id IS NULL", fix));
        assertNull(queueRows.pending().stream().filter(row -> fix.equals(row.attemptId())).findFirst().orElseThrow().needs().place());
    }
}
