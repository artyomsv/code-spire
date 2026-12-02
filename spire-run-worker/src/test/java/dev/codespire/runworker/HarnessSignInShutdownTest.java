package dev.codespire.runworker;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.runworker.SignInWorkerFixture.SIGN_IN;
import static dev.codespire.runworker.SignInWorkerFixture.held;
import static dev.codespire.runworker.SignInWorkerFixture.start;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * SIGTERM: every owned unit is stopped and removed at once and reported {@code worker_stopped}; nothing is waited on
 * and no Start is taken (design 2026-12-01, Part 2 §2g). Removed, not only stopped: a stopped Docker container keeps
 * the seat's credential after an approval.
 */
class HarnessSignInShutdownTest {

    private static final List<HarnessSignInResult> STOPPED = List.of(new HarnessSignInResult.Failed(SIGN_IN,
            HarnessSignInResult.Failed.WORKER_STOPPED, SignInSession.STOPPED_DETAIL));

    private final SignInWorkerFixture fixture = new SignInWorkerFixture();

    private final List<HarnessSignInResult> sent = fixture.sent;

    private final SignInWorkerFixture.FakeRuntime runtime = fixture.runtime;

    @AfterEach
    void releaseBlockedStarts() {
        fixture.releaseBlockedStarts();
    }

    @Test
    void shutdownStopsAndRemovesOwnedUnitsAndReportsWorkerStopped() {
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;
        held(worker, SIGN_IN);

        worker.stop(null);
        worker.onCommand(Message.of(start("TEST-after-stop")));

        assertEquals(List.of("cancel TEST-sign-in-unit", "remove TEST-sign-in-unit"), runtime.calls);
        assertEquals(STOPPED, sent);
    }

    /** A removal that fails is logged; the sign-in is still answered, and the age-fenced sweep removes the unit. */
    @Test
    void aFailedRemovalStillReportsWorkerStopped() {
        HarnessSignInWorker worker = fixture.worker();
        held(worker, SIGN_IN);
        runtime.removeFailure = new IllegalStateException("TEST daemon unreachable");

        worker.stop(null);

        assertEquals(List.of("cancel TEST-sign-in-unit", "remove TEST-sign-in-unit"), runtime.calls);
        assertEquals(STOPPED, sent);
    }

    /** Whether the emitter still delivers on shutdown is not proven, so a failed send must not stop the next unit. */
    @Test
    void aFailedShutdownSendStillStopsTheNextUnit() {
        HarnessSignInWorker worker = fixture.worker();
        worker.results = new SignInWorkerFixture.Capturing(sent, id -> true);
        for (String id : List.of("TEST-one", "TEST-two")) {
            held(worker, id);
        }

        worker.stop(null);

        assertEquals(List.of("cancel TEST-one-unit", "cancel TEST-two-unit", "remove TEST-one-unit",
                "remove TEST-two-unit"), runtime.calls.stream().sorted().toList());
    }

    /** The shutdown's pass cannot see a unit still being created; the start stops and removes it once it owns it. */
    @Test
    void aStartThatEndsAfterShutdownBeganStopsAndRemovesItsUnit() {
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;
        runtime.onStart = steps -> {
            worker.stop(null);
            return runtime.printCode();
        };

        worker.onCommand(Message.of(start(SIGN_IN)));

        assertEquals(List.of("cancel TEST-unit", "remove TEST-unit"), runtime.calls);
        assertEquals(STOPPED, sent);
    }

    /** After worker_stopped, a failure of a task must not send a second terminal result. */
    @Test
    void aFailureWhileStoppingSendsNothing() {
        HarnessSignInWorker worker = fixture.worker();
        worker.threads = Runnable::run;
        runtime.findFailure = new IllegalStateException("TEST cluster unreachable");
        worker.stop(null);

        worker.onCommand(Message.of(new HarnessSignInCommand.Cancel(SIGN_IN, "TEST-reason")));

        assertEquals(List.of("find"), runtime.calls);
        assertEquals(List.of(), sent);
    }
}
