package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunHandle;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

/** The watchdog's stop of a kept build, against a check or a publication of the same build. */
class KeptBuildStopTest {

    private static final String RUN = "TEST-run-kept";

    private static final Duration LONG = Duration.ofSeconds(30);

    /** Long enough for a registration that does not wait to be seen; a slow host cannot make it fail. */
    private static final long LOOK_MILLIS = 300;

    private final RunRegistry registry = new RunRegistry();

    private static RunRegistry.LiveRun user() {
        return new RunRegistry.LiveRun(new RunHandle(RUN, "TEST-unit"), "TEST-harness", RunNotes.IGNORING, false);
    }

    private CompletableFuture<Boolean> registering(String runId) {
        return CompletableFuture.supplyAsync(() -> registry.registerKept(runId, user(), LONG));
    }

    @Test
    void aUserThatComesDuringTheStopWaitsForItsEnd() throws Exception {
        List<CompletableFuture<Boolean>> users = new ArrayList<>();

        assertTrue(registry.stopUnowned(RUN, () -> {
            CompletableFuture<Boolean> user = registering(RUN);
            users.add(user);
            assertThrows(TimeoutException.class, () -> user.get(LOOK_MILLIS, TimeUnit.MILLISECONDS));
            assertFalse(registry.isExecuting(RUN));
        }));

        assertTrue(users.getFirst().get(LONG.toSeconds(), TimeUnit.SECONDS));
        assertTrue(registry.isExecuting(RUN));
    }

    /** One slow stop may hold up nothing else. */
    @Test
    void aUserOfAnotherBuildDoesNotWait() {
        assertTrue(registry.stopUnowned(RUN, () ->
                assertTrue(registry.registerKept("TEST-run-other", user(), Duration.ZERO))));
    }

    @Test
    void aBuildInUseIsNotStopped() {
        registry.registerKept(RUN, user(), Duration.ZERO);

        assertFalse(registry.stopUnowned(RUN, () -> {
            throw new AssertionError("TEST the user's process was stopped");
        }));
    }

    @Test
    void aStopThatFailsLetsTheNextUserIn() {
        assertThrows(IllegalStateException.class, () -> registry.stopUnowned(RUN, () -> {
            throw new IllegalStateException("TEST-refused");
        }));

        assertTrue(registry.registerKept(RUN, user(), Duration.ZERO));
    }

    /** A stopping worker interrupts its threads, and this wait must not hold it up. */
    @Test
    void anInterruptEndsTheWait() {
        registry.stopUnowned(RUN, () -> {
            Thread.currentThread().interrupt();
            assertFalse(registry.registerKept(RUN, user(), LONG));
            assertTrue(Thread.interrupted(), "the interrupt stays for the caller");
        });
    }

    @Test
    void aCheckThatCannotRegisterStartsNothing() {
        WorkVerifyWorkerTest check = new WorkVerifyWorkerTest();
        check.wire();
        check.worker.longestStop = Duration.ZERO;

        check.worker.registry.stopUnowned(check.command.runId(), () -> check.execute(check.command));

        assertEquals("verify_could_not_run", check.only().reason());
        assertEquals(0, check.verifies);
        assertEquals(List.of(check.attempt), check.cleaned, "it made nothing, so it owes no removal");
    }

    /** The wait can take a minute, and an arm prepares with a credential before it asks for itself. */
    @Test
    void aBuildCancelledDuringTheWaitIsNotChecked() {
        WorkVerifyWorkerTest check = new WorkVerifyWorkerTest();
        check.wire();
        check.worker.registry = new RunRegistry() {
            @Override
            boolean registerKept(String runId, LiveRun run, Duration longest) {
                check.cancelled = true;
                return super.registerKept(runId, run, longest);
            }
        };

        check.execute(check.command);

        assertEquals("verify_could_not_run", check.only().reason());
        assertEquals(0, check.verifies);
    }

    /** It may be on a thread that takes the cancels, so it does not wait: the recovery publishes a moment later. */
    @Test
    void aPublicationDuringTheStopIsLeftToTheRecovery() {
        WorkRunWorkerTest build = new WorkRunWorkerTest();
        build.wire();
        String run = build.command.runId();

        build.worker.registry.stopUnowned(run, () -> build.worker.publish(build.permit));
        assertEquals(0, build.publications);
        assertEquals("publishing", build.state);
        assertTrue(build.events.contains("preserve"), "the recovery takes a preserved lease at once");

        build.worker.recover();
        LiveSecrets.forget(run);
        assertEquals(1, build.publications);
    }
}
