package dev.codespire.runworker;

import dev.codespire.runtime.RunRuntime;
import java.util.Optional;

/** Hosts with a name of their own, named as a start names them. */
final class TestHosts {

    /** The one of the test profile. */
    static final String APPLICATION = "TEST-host-a";

    private TestHosts() {
    }

    static RunHost of(RunRuntime arm, String id) {
        return of(arm, id, "on");
    }

    static RunHost of(RunRuntime arm, String id, String lane) {
        return started(arm, id, lane, new WorkerRuntimes());
    }

    /** On a daemon that says who it is. More than one host can be on it. */
    static RunHost onDaemon(RunRuntime arm, String id, String daemon) {
        return started(arm, id, "on", new WorkerRuntimes() {
            @Override
            Optional<String> hostId(RunRuntime asked) {
                return Optional.of(daemon);
            }
        });
    }

    private static RunHost started(RunRuntime arm, String id, String lane, WorkerRuntimes runtimes) {
        RunHost host = new RunHost();
        host.runtime = arm;
        host.runtimes = runtimes;
        host.buildLane = BuildLaneTest.lane(lane);
        host.setting = Optional.of(id);
        host.check(null);
        return host;
    }
}
