package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.codespire.runworker.RunLauncherModelProxyTest.PROXY_IMAGE;
import static dev.codespire.runworker.RunLauncherModelProxyTest.building;
import static dev.codespire.runworker.RunLauncherModelProxyTest.command;
import static dev.codespire.runworker.RunLauncherModelProxyTest.directUnit;
import static dev.codespire.runworker.RunLauncherModelProxyTest.proxiedUnit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A proxied unit's model proxy image is looked up before the unit is created (harness reviews step 3). */
class RunLauncherModelProxyImageTest {

    private final RunLauncherModelProxyTest.ProxiedRuntime runtime = new RunLauncherModelProxyTest.ProxiedRuntime();

    private final RunLauncher launcher = RunLauncherModelProxyTest.launcher(runtime);

    private static RunCommand.ExecuteReviewRun review() {
        return new RunCommand.ExecuteReviewRun(command().runId(), command(),
                new dev.codespire.contract.review.ReviewRunBinding("TEST-review",
                        dev.codespire.contract.review.ReviewRunBinding.Kind.REVIEW, 7, "a".repeat(40), "TEST-slot", 1),
                dev.codespire.contract.review.HarnessReviewInputs.NONE);
    }

    /**
     * The lane, not the worker, stops on a missing model proxy image: the run fails before anything is created, as
     * IMAGE_UNAVAILABLE naming the variable an operator sets, and nothing of a unit is left behind.
     */
    @Test
    void aReviewRunWithoutTheModelProxyImageFailsAsImageUnavailable() {
        building(launcher, proxiedUnit());

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                launcher.launchReview(review(), RunObserver.IGNORING));

        assertEquals(RunFailureCause.IMAGE_UNAVAILABLE.name(), failed.cause());
        assertTrue(failed.detail().contains("SPIRE_RUN_CREDENTIAL_PROXY_IMAGE"), failed.detail());
        assertTrue(failed.detail().contains(PROXY_IMAGE), failed.detail());
        assertEquals(0, runtime.created, "nothing is created for a unit whose model proxy cannot start");
    }

    /** With the image held, the same review unit is created as usual. */
    @Test
    void aReviewRunWithTheModelProxyImageIsCreated() {
        runtime.images.add(PROXY_IMAGE);
        building(launcher, proxiedUnit());

        launcher.launchReview(review(), RunObserver.IGNORING);

        assertEquals(List.of(PROXY_IMAGE), runtime.described);
        assertEquals(1, runtime.created);
    }

    /** A unit with no model proxy (a seat's, where the mode does not proxy it) is never held up by the model proxy's image. */
    @Test
    void aUnitWithoutAModelProxyIsNotChecked() {
        building(launcher, directUnit());

        launcher.launch(command(), RunObserver.IGNORING);

        assertEquals(List.of(), runtime.described);
        assertEquals(1, runtime.created);
    }
}
