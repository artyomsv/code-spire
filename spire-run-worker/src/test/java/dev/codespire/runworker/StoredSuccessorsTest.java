package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.harness.codex.CodexAdapter;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The units that follow a build which a build store has: they mount no disk of it. */
class StoredSuccessorsTest {
    private static final Map<String, String> STORE = Map.of("SPIRE_STORE_GET_URL", "https://test-store.example/TEST",
            "SPIRE_STORE_KEY", "TEST-data-key", "SPIRE_STORE_RUN", "TEST-run", "SPIRE_STORE_BUDGET_SECONDS", "30");

    private static FakeStoredReads stored() {
        FakeStoredReads reads = new FakeStoredReads();
        reads.environment = STORE;
        return reads;
    }

    /** Nothing but the place of the bundles and the store's own variables differs from the disk. */
    private static void assertReadsTheStore(ContainerSpec disk, ContainerSpec store) {
        Map<String, String> expected = new HashMap<>(disk.environment());
        expected.putAll(STORE);
        expected.put("SPIRE_HANDOFF_DIR", "/tmp/spire-handoff");
        assertEquals(expected, store.environment());
        assertFalse(store.environment().containsKey("SPIRE_STORE_PUT_URL"));
        assertEquals(disk.image(), store.image());
        assertEquals(disk.argv(), store.argv());
    }

    @Test
    void aCheckIsPreparedFromTheStore() throws Exception {
        RunUnitBuilderVerifyTest units = new RunUnitBuilderVerifyTest();
        ContainerSpec disk = units.successors.verifyUnit(units.held(), units.verify(60, "TEST-check")).prepare();
        units.successors.reads = stored();

        ContainerSpec prepare = units.successors.verifyUnit(units.held(), units.verify(60, "TEST-check")).prepare();

        assertReadsTheStore(disk, prepare);
        assertEquals(List.of(Mount.writable("verify-" + units.attempt, "/workspace")), prepare.mounts());
    }

    @Test
    void aPermitIsPublishedFromTheStore() throws Exception {
        HeldRunUnitBuilderTest units = new HeldRunUnitBuilderTest();
        RunCommand.ExecuteWorkRun build = units.command("TEST-run", null);
        RunUnitSpec held = units.builder.builtHeld(build, new CodexAdapter()).unit();
        RunCommand.PublishWorkRun permit = units.permit("TEST-run", units.binding);
        ContainerSpec disk = units.successors.publication(held, build, permit).publisher();
        assertEquals(held.publisher().mounts(), disk.mounts());
        units.successors.reads = stored();

        ContainerSpec publisher = units.successors.publication(held, build, permit).publisher();

        assertReadsTheStore(disk, publisher);
        assertEquals(List.of(), publisher.mounts());
    }

    /** It can only find a publisher that is there: it has no build to push. */
    @Test
    void aPublicationWithoutItsBuildNamesNoCopyOfIt() throws Exception {
        HeldRunUnitBuilderTest units = new HeldRunUnitBuilderTest();
        RunCommand.ExecuteWorkRun build = units.command("TEST-run", null);
        RunUnitSpec held = units.builder.builtHeld(build, new CodexAdapter()).unit();

        ContainerSpec publisher =
                units.successors.withoutItsBuild(held, build, units.permit("TEST-run", units.binding)).publisher();

        assertEquals(List.of(), publisher.mounts());
        assertTrue(publisher.environment().keySet().stream().noneMatch(name -> name.startsWith("SPIRE_STORE_")));
        assertEquals("TEST-current-secret", publisher.environment().get("SPIRE_GIT_SECRET"));
    }
}
