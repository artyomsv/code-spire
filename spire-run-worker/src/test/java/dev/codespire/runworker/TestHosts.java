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
        RunHost host = new RunHost();
        host.runtime = arm;
        host.runtimes = new WorkerRuntimes();
        host.buildLane = BuildLaneTest.lane(lane);
        host.setting = Optional.of(id);
        host.check(null);
        return host;
    }
}
