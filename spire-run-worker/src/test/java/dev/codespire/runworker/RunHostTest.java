package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    /** Null for what is absent. */
    private RunHost host(String measured, String setting) {
        RunHost host = new RunHost();
        host.runtime = arm;
        host.runtimes = new WorkerRuntimes() {
            @Override
            Optional<String> hostId(RunRuntime asked) {
                return Optional.ofNullable(measured);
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
        RunHost host = host("TEST-measured", null);

        host.check(null);

        assertEquals("docker:TEST-measured", host.id());
    }

    @Test
    void refusesToStartWithoutAnId() {
        for (String setting : new String[] {null, "", " "}) {
            String refusal = refusal(host(null, setting));
            assertTrue(refusal.contains("SPIRE_RUN_HOST_ID") && refusal.contains("DOCKER"), refusal);
            // A new name for a host whose daemon was only away would part it from its builds.
            assertTrue(refusal.contains("start the worker again when it answers"), refusal);
        }
    }

    @Test
    void theSettingReplacesTheMeasuredName() {
        RunHost host = host("TEST-measured", " TEST-set ");

        host.check(null);

        assertEquals("docker:TEST-set", host.id());
        assertEquals("TEST-measured", host.daemon(), "two names can be on one daemon");
    }

    /** Then nothing would show that a second worker with another name is on the same daemon. */
    @Test
    void aDaemonThatDoesNotSayWhoItIsGivesAWarningAndNoRefusal() {
        arm.isUnitKept = false;
        RunHost host = host(null, "TEST-set");

        String said = LoggedText.of(RunHost.class, () -> host.check(null));

        assertNull(host.daemon());
        assertTrue(said.contains("never run a second worker on it with another name"), said);
    }

    /** The name goes into a statement that the log offers to an operator. A wrong value can be a secret, so nobody repeats it. */
    @Test
    void refusesANameWithOtherSignsAndDoesNotRepeatIt() {
        for (String name : List.of("TEST host", "TEST'host", "-TEST", "a".repeat(129), "https://TEST-user:TEST-password@host.invalid")) {
            for (RunHost host : List.of(host(null, name), host(name, null))) {
                String refusal = refusal(host);
                assertTrue(refusal.contains("SPIRE_RUN_HOST_ID"), refusal);
                assertFalse(refusal.contains(name), refusal);
            }
        }
    }

    @Test
    void theNameIsNotGuessedBeforeTheStart() {
        assertThrows(IllegalStateException.class, () -> host("TEST-measured", null).id());
    }

    @Test
    void onlyAnArmThatKeepsNothingAnswersForADroppedBuildOfAnotherHost() {
        arm.isUnitKept = true;
        assertNull(TestHosts.of(arm, "TEST-host").armOfDropped());
        arm.isUnitKept = false;
        assertEquals("DOCKER", TestHosts.of(arm, "TEST-host").armOfDropped());
    }
}
