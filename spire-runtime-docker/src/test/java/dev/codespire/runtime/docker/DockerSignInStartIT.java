package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.SignInRuntime;
import dev.codespire.runtime.SignInStartFailed;
import dev.codespire.runtime.SignInStep;
import dev.codespire.runtime.SignInUnitSpec;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * How a sign-in unit starts and how a stopping worker removes it, against a real daemon, on a small public image
 * that is pulled when absent, so these run on every machine with a daemon. The device-code flow itself is in
 * {@link DockerSignInRuntimeIT}.
 */
class DockerSignInStartIT {

    private static final String SMALL_IMAGE = "alpine:3.20";

    private static final long MEGABYTE = 1024L * 1024L;

    private final DockerRunRuntime runs = new DockerRunRuntime();
    private final DockerClient client = runs.client();
    private final DockerSignInRuntime runtime = new DockerSignInRuntime(client);

    /**
     * A stopping worker removes a unit that is still running, in one call: a stopped container would keep what it
     * wrote, which after an approval is the seat's credential.
     */
    @Test
    void removeNowRemovesARunningUnit() {
        runs.ensureImage(SMALL_IMAGE);
        String unitId = "TEST-remove-now-" + System.nanoTime();
        SignInRuntime.Handle handle = runtime.start(new SignInUnitSpec(unitId, SMALL_IMAGE, List.of("sleep", "300"),
                "/tmp/absent.json", EnterpriseEnvironment.NONE, 64 * MEGABYTE, 1_000_000_000L, MEGABYTE,
                Duration.ofMinutes(1), Duration.ofMinutes(1)), line -> { }, step -> { });
        try {
            runtime.removeNow(handle);

            assertTrue(runtime.find(unitId).isEmpty(), "no container is left, running or stopped");
            assertDoesNotThrow(() -> runtime.removeNow(handle), "a unit already gone is the outcome asked for");
        } finally {
            runtime.destroy(handle);
        }
    }

    /** Docker sees two steps of a start: the container exists, then it runs. In that order, each once. */
    @Test
    void aStartReportsItsStepsInOrder() {
        runs.ensureImage(SMALL_IMAGE);
        List<SignInStep> steps = new CopyOnWriteArrayList<>();
        SignInRuntime.Handle handle = runtime.start(smallSpec("TEST-steps-" + System.nanoTime(), "/bin/true"),
                line -> { }, steps::add);
        try {
            assertEquals(List.of(SignInStep.UNIT_CREATED, SignInStep.WAITING_FOR_CODE), steps);
        } finally {
            runtime.destroy(handle);
        }
    }

    /** A step that cannot be sent is not a failed start: the sign-in goes on and the next step is still offered. */
    @Test
    void aStepConsumerThatThrowsDoesNotEndTheStart() {
        runs.ensureImage(SMALL_IMAGE);
        List<SignInStep> offered = new CopyOnWriteArrayList<>();
        SignInRuntime.Handle handle = runtime.start(smallSpec("TEST-steps-throw-" + System.nanoTime(), "/bin/true"),
                line -> { }, step -> {
                    offered.add(step);
                    if (step == SignInStep.UNIT_CREATED) {
                        throw new IllegalStateException("TEST broker down");
                    }
                });
        try {
            assertEquals(List.of(SignInStep.UNIT_CREATED, SignInStep.WAITING_FOR_CODE), offered);
        } finally {
            runtime.destroy(handle);
        }
    }

    /** A container this start created and could not run is this sign-in's failure, by name, and is removed. */
    @Test
    void aCreatedUnitThatCannotRunIsAnOwnedFailure() {
        runs.ensureImage(SMALL_IMAGE);
        String unitId = "TEST-no-run-" + System.nanoTime();
        List<SignInStep> steps = new CopyOnWriteArrayList<>();

        SignInStartFailed failed = assertThrows(SignInStartFailed.class, () -> runtime.start(
                smallSpec(unitId, "/TEST/no-such-command"), line -> { }, steps::add));

        assertEquals(SignInStartFailed.UNIT_FAILED, failed.reason());
        assertEquals(List.of(SignInStep.UNIT_CREATED), steps);
        assertTrue(runtime.find(unitId).isEmpty(), "the start removes what it made");
    }

    /** An image the daemon does not have fails the create: nothing was owned, so nothing is reported. */
    @Test
    void aMissingImageIsNotAnOwnedFailure() {
        List<SignInStep> steps = new CopyOnWriteArrayList<>();
        SignInUnitSpec absent = new SignInUnitSpec("TEST-no-image-" + System.nanoTime(), "spire-test-absent:none",
                List.of("/bin/true"), "/tmp/absent.json", EnterpriseEnvironment.NONE, 64 * MEGABYTE, 1_000_000_000L,
                MEGABYTE, Duration.ofMinutes(1), Duration.ofMinutes(1));

        RuntimeException failed = assertThrows(RuntimeException.class,
                () -> runtime.start(absent, line -> { }, steps::add));

        assertFalse(failed instanceof SignInStartFailed, failed.getClass().getName());
        assertTrue(steps.isEmpty(), steps.toString());
    }

    private SignInUnitSpec smallSpec(String unitId, String command) {
        return new SignInUnitSpec(unitId, SMALL_IMAGE, List.of(command), "/tmp/absent.json",
                EnterpriseEnvironment.NONE, 64 * MEGABYTE, 1_000_000_000L, MEGABYTE, Duration.ofMinutes(1),
                Duration.ofMinutes(1));
    }
}
