package dev.codespire.runworker;

import dev.codespire.contract.event.HarnessSignInResult;
import io.quarkus.scheduler.Scheduled;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static dev.codespire.runworker.SignInWorkerFixture.SIGN_IN;
import static dev.codespire.runworker.SignInWorkerFixture.held;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The worker repeats the step of every sign-in it holds, so the orchestrator can tell a live owner from a lost one. */
class HarnessSignInHeartbeatTest {

    private final SignInWorkerFixture fixture = new SignInWorkerFixture();

    private final List<HarnessSignInResult> sent = fixture.sent;

    /** At startup the emitter is not yet usable, and the sweep's report failed there (§6c). */
    @Test
    void theSweepWaitsPastStartup() throws NoSuchMethodException {
        Scheduled scheduled = HarnessSignInWorker.class.getDeclaredMethod("destroyAbandonedUnits")
                .getAnnotation(Scheduled.class);

        assertEquals("${spire.harness-sign-in.sweep-delay:2m}", scheduled.delayed());
    }

    /**
     * The heartbeat's first tick at startup came before the results emitter could be injected and logged an ERROR
     * (seen live on 0.2.3). It skips until the application runs; a delay would be wrong, because a beat held back
     * past 90 s ends a live sign-in as worker_lost.
     */
    @Test
    void theHeartbeatSkipsUntilTheApplicationRuns() throws NoSuchMethodException {
        Scheduled scheduled = HarnessSignInWorker.class.getDeclaredMethod("heartbeat").getAnnotation(Scheduled.class);

        assertEquals(Scheduled.ApplicationNotRunning.class, scheduled.skipExecutionIf());
        assertEquals("", scheduled.delayed());
    }

    /**
     * Every held sign-in with a step is repeated, a claim still inside the runtime's start included; one with no step
     * yet, or one this process does not hold, is not (§3a).
     */
    @Test
    void heartbeatRepeatsOwnedStepsOnly() {
        HarnessSignInWorker worker = fixture.worker();
        worker.clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        worker.units.claim("TEST-starting");
        worker.units.reached("TEST-starting", HarnessSignInResult.Progress.SEAL_RUNNING);
        held(worker, "TEST-prompted");
        worker.units.reached("TEST-prompted", HarnessSignInResult.Progress.WAITING_FOR_APPROVAL);
        held(worker, "TEST-no-step");
        worker.units.reached("TEST-not-held", HarnessSignInResult.Progress.UNIT_CREATED);

        worker.heartbeat();

        assertEquals(Set.of(
                new HarnessSignInResult.Progress("TEST-starting", HarnessSignInResult.Progress.SEAL_RUNNING, Instant.EPOCH),
                new HarnessSignInResult.Progress("TEST-prompted", HarnessSignInResult.Progress.WAITING_FOR_APPROVAL,
                        Instant.EPOCH)), Set.copyOf(sent));
        assertEquals(2, sent.size());
    }

    /** A unit that ended, or a worker that is stopping, beats no more: a beat would keep a dead row open. */
    @Test
    void heartbeatStopsWhenTheUnitEnds() {
        HarnessSignInWorker worker = fixture.worker();
        held(worker, SIGN_IN);
        worker.units.reached(SIGN_IN, HarnessSignInResult.Progress.WAITING_FOR_CODE);
        worker.heartbeat();
        assertEquals(1, sent.size());

        worker.units.release(SIGN_IN);
        worker.heartbeat();
        assertEquals(1, sent.size(), "the unit ended");

        held(worker, "TEST-other");
        worker.units.reached("TEST-other", HarnessSignInResult.Progress.WAITING_FOR_CODE);
        worker.units.stopAll();
        worker.heartbeat();
        assertEquals(1, sent.size(), "the worker is stopping");
    }

    /**
     * One failed send must not end the pass. Each sign-in fails in turn, so the other must be sent whichever order the
     * pass takes.
     */
    @Test
    void aFailedBeatStillReachesTheNextSignIn() {
        HarnessSignInWorker worker = fixture.worker();
        AtomicReference<String> failing = new AtomicReference<>();
        worker.results = new SignInWorkerFixture.Capturing(sent, id -> id.equals(failing.get()));
        for (String id : List.of("TEST-one", "TEST-two")) {
            held(worker, id);
            worker.units.reached(id, HarnessSignInResult.Progress.WAITING_FOR_CODE);
        }

        failing.set("TEST-one");
        worker.heartbeat();
        failing.set("TEST-two");
        worker.heartbeat();

        assertEquals(List.of("TEST-two", "TEST-one"), sent.stream().map(HarnessSignInResult::signInId).toList());
    }
}
