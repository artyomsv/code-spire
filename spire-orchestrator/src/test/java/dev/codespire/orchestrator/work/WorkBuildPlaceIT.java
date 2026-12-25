package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

/** The hosts that can read a finished build, as the run worker said them. */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkBuildPlaceIT extends WorkBuildStoreCase {

    private long rows(RunCommand.ExecuteWorkRun build, String condition) throws Exception {
        return count("SELECT count(*) FROM factory_run WHERE run_id = ? AND " + condition, build.runId());
    }

    @Test
    void theHostOfABuildOnADiskIsKept() throws Exception {
        RunCommand.ExecuteWorkRun build = dispatch(55);

        ready(build, HeldIn.disk(null).at("docker:TEST-a"));

        assertEquals(1, rows(build, "held_in = 'DISK' AND held_host = 'docker:TEST-a'"));
    }

    /** No worker could ever read a build that is there, so nobody would use it again. */
    @Test
    void aNameThatNoHostCanHaveIsNotKept() throws Exception {
        RunCommand.ExecuteWorkRun build = dispatch(55);

        ready(build, HeldIn.disk(null).at("docker:TEST a"));

        assertEquals(1, rows(build, "held_in = 'DISK' AND held_host IS NULL"));
    }
}
