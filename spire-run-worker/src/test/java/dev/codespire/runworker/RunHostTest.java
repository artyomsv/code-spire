package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunRuntime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class RunHostTest {
    private final HeldBuildArm arm = new HeldBuildArm(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>());

    private RunHost host(Optional<String> measured, String setting) {
        RunHost host = new RunHost();
        host.runtime = arm;
        host.runtimes = new WorkerRuntimes() {
            @Override
            Optional<String> hostId(RunRuntime asked) {
                return measured;
            }
        };
        host.buildLane = BuildLaneTest.lane("on");
        host.setting = Optional.ofNullable(setting);
        return host;
    }

    private static String refusal(RunHost host) {
        return assertThrows(IllegalStateException.class, () -> host.check(null)).getMessage();
    }

    @Test
    void theHostIsNamedByItsArmAndWhatWasMeasured() {
        RunHost host = host(Optional.of("TEST-measured"), null);

        host.check(null);

        assertEquals("docker:TEST-measured", host.id());
    }

    @Test
    void refusesToStartWithoutAnId() {
        for (String setting : new String[] {null, "", " "}) {
            String refusal = refusal(host(Optional.empty(), setting));
            assertTrue(refusal.contains("SPIRE_RUN_HOST_ID") && refusal.contains("DOCKER"), refusal);
            // A new name for a host whose daemon was only away would part it from its builds.
            assertTrue(refusal.contains("start the worker again when it answers"), refusal);
        }
    }

    @Test
    void theSettingReplacesTheMeasuredName() {
        RunHost host = host(Optional.of("TEST-measured"), " TEST-set ");

        host.check(null);

        assertEquals("docker:TEST-set", host.id());
    }

    /** The name goes into a statement that the log offers to an operator. */
    @Test
    void refusesANameWithOtherSigns() {
        for (String name : List.of("TEST host", "TEST'host", "-TEST", "a".repeat(129))) {
            assertTrue(refusal(host(Optional.empty(), name)).contains("SPIRE_RUN_HOST_ID"), name);
        }
    }

    @Test
    void theNameIsNotGuessedBeforeTheStart() {
        assertThrows(IllegalStateException.class, () -> host(Optional.of("TEST-measured"), null).id());
    }

    @Test
    void aWorkerWithItsLaneOffAnswersForNoRowWithoutAHost() {
        assertEquals("DOCKER", TestHosts.of(arm, "TEST-host").armOfUnnamed());
        assertNull(TestHosts.of(arm, "TEST-host", "off").armOfUnnamed());
    }

    @Test
    void onlyAnArmThatKeepsNothingAnswersForADroppedBuildOfAnotherHost() {
        arm.isUnitKept = true;
        assertNull(TestHosts.of(arm, "TEST-host").armOfDropped());
        arm.isUnitKept = false;
        assertEquals("DOCKER", TestHosts.of(arm, "TEST-host").armOfDropped());
    }
}
