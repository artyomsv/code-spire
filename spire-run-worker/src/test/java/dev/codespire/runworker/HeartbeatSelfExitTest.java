package dev.codespire.runworker;

import io.quarkus.scheduler.Scheduled;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static dev.codespire.runworker.HeartbeatLivenessTest.JUST_PAST;
import static dev.codespire.runworker.HeartbeatLivenessTest.LIMIT;
import static dev.codespire.runworker.HeartbeatLivenessTest.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Under Compose a worker that cannot write its heartbeat ends itself, once, so it is restarted (artyomsv/code-spire#555). */
class HeartbeatSelfExitTest {

    private final HeartbeatLiveness liveness = HeartbeatLivenessTest.started();

    private final List<Integer> exits = new ArrayList<>();

    private HeartbeatSelfExit selfExit(HeartbeatSelfExitMode mode) {
        HeartbeatSelfExit bean = new HeartbeatSelfExit();
        bean.mode = mode;
        bean.heartbeat = liveness;
        bean.exit = exits::add;
        return bean;
    }

    @Test
    void pastTheLimitTheWorkerExitsOnceWithItsCode() {
        HeartbeatSelfExit selfExit = selfExit(HeartbeatSelfExitMode.EXIT);
        liveness.clock = at(JUST_PAST);

        selfExit.watch();
        selfExit.watch();

        assertEquals(List.of(HeartbeatSelfExit.EXIT_CODE), exits, "one stop; a second would interrupt the first");
    }

    @Test
    void withinTheLimitTheWorkerStays() {
        HeartbeatSelfExit selfExit = selfExit(HeartbeatSelfExitMode.EXIT);
        liveness.clock = at(LIMIT);

        selfExit.watch();

        assertEquals(List.of(), exits);
    }

    @Test
    void offNeverExits() {
        // The chart sets off: the liveness probe restarts the pod, and an exit of its own would race the kubelet.
        HeartbeatSelfExit selfExit = selfExit(HeartbeatSelfExitMode.OFF);
        liveness.clock = at(JUST_PAST);

        selfExit.watch();

        assertEquals(List.of(), exits);
    }

    @Test
    void theWatchRunsOnTheHeartbeatsTimer() throws NoSuchMethodException {
        // The test profile disables the scheduler, so only the declaration can be asserted; without it nothing exits.
        Scheduled scheduled = HeartbeatSelfExit.class.getMethod("watch").getAnnotation(Scheduled.class);

        assertNotNull(scheduled, "without a timer the worker never ends itself");
        assertEquals("${spire.run.lease-heartbeat}", scheduled.every());
        assertEquals(Scheduled.ConcurrentExecution.SKIP, scheduled.concurrentExecution());
        assertEquals(Scheduled.ApplicationNotRunning.class, scheduled.skipExecutionIf(),
                "a tick before the application runs, or during its stop, must not start a second stop");
    }
}
