package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.k8s.KindRuntime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Two workers on one run namespace: one checks a held build, and the watchdog of the other one sweeps. No database runs
 * here, so the rows are a stand-in that says what TwoWorkersWatchdogTest proves on the real ones. What this shows is that a
 * sweep which is told of the check leaves every object of it alone on a real cluster.
 */
@Tag("kind")
class TwoWorkersOnKindIT extends BuildStoreKindCase {

    /**
     * The arm asks twice before it makes anything, once after it made the claim, and then at each look at the prepare pod. So this look is the first after
     * the pod and its Secret were made. The container still waits for the pod's seal, and a stop now takes its Secret away.
     * Later there is no Secret to lose, and the test would pass without the guard.
     */
    private static final int FIRST_LOOK_AT_THE_PREPARE_POD = 4;

    /** The builds that the sweep asked about, each of them while its check ran. */
    private final List<String> asked = new ArrayList<>();

    @Test
    void aSweepOfOneWorkerLeavesTheCheckOfTheOtherAlone() {
        RunCommand.ExecuteWorkRun build = command(RUN);
        RunResult.RunWorkReady ready = launched(build, adds("TEST-new.txt"));
        RunCommand.VerifyWork check = new RunCommand.VerifyWork(RUN, build.work(), UUID.randomUUID(), ready.head(),
                List.of("test -f TEST-new.txt"), 300);
        OrphanWatchdog sibling = watchdogOfAnotherWorker();
        AtomicInteger looks = new AtomicInteger();

        VerifyRun run = arm.verifyHeld(unitOf(RUN), new PublicationKey(build.work().publicationKey()),
                successors().verifyUnit(build, check), () -> {
                    if (looks.incrementAndGet() == FIRST_LOOK_AT_THE_PREPARE_POD) {
                        sibling.sweep();
                    }
                    return true;
                });

        assertEquals(List.of(RUN), asked, "the case this test is for");
        assertEquals(VerifyRun.Prepare.PREPARED, run.prepare(), run.toString());
        assertEquals(List.of(0), run.checks().stream().map(VerifyRun.Check::exitCode).toList(), run.toString());
    }

    /** Its arm, its registry and its leases know nothing of the check. */
    private OrphanWatchdog watchdogOfAnotherWorker() {
        WatchdogFixture.Leases leases = new WatchdogFixture.Leases();
        leases.abandoned(RUN);
        OrphanWatchdog watchdog = new OrphanWatchdog();
        watchdog.runtime = KindRuntime.in(namespace);
        watchdog.leases = leases;
        watchdog.registry = new RunRegistry();
        watchdog.enabled = true;
        watchdog.staleAfterSeconds = WatchdogFixture.STALE_AFTER.toSeconds();
        watchdog.stops = new HeldStops() {
            @Override
            boolean whileUnused(String heldRunId, Duration staleAfter, Runnable stop) {
                asked.add(heldRunId);
                return false;
            }
        };
        return watchdog;
    }
}
