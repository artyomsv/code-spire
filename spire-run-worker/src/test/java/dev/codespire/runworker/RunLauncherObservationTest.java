package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TerminalOutcome;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.ModelLimits;
import dev.codespire.runtime.ModelProxyReport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.codespire.runworker.RunLauncherModelProxyTest.PROXY_IMAGE;
import static dev.codespire.runworker.RunLauncherModelProxyTest.building;
import static dev.codespire.runworker.RunLauncherModelProxyTest.command;
import static dev.codespire.runworker.RunLauncherModelProxyTest.proxiedUnit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The vendor's limit line a unit's model proxy logged reaches the caller once, before the run's result is decided, and
 * a limit on a failed run makes it rate limited (seat limits). The same proxied unit as
 * {@link RunLauncherModelProxyTest}, whose observation cases these were.
 */
class RunLauncherObservationTest {

    /** A route the harness named as its model call. */
    private static final String MODEL_CALL = "/TEST/model";

    private final RunLauncherModelProxyTest.ProxiedRuntime runtime = new RunLauncherModelProxyTest.ProxiedRuntime();

    private final RunLauncher launcher = RunLauncherModelProxyTest.launcher(runtime);

    /** A proxied unit whose harness named {@link #MODEL_CALL}, as the builder hands it over; its image is held. */
    @BeforeEach
    void proxiedByTheHarness() {
        runtime.images.add(PROXY_IMAGE);
        building(launcher, proxiedUnit(), Set.of(MODEL_CALL));
    }

    /** Records what it was told about the credential, in order, into the same list the adapter writes to. */
    private static final class ObservingObserver extends NoOpRunObserver {
        final List<RunCredentialObserved> observations = new ArrayList<>();
        final List<String> order;
        RuntimeException fails;

        ObservingObserver(List<String> order) {
            this.order = order;
        }

        @Override
        public void credentialObserved(RunCredentialObserved observed) {
            order.add("observed");
            observations.add(observed);
            if (fails != null) {
                throw fails;
            }
        }
    }

    /** Writes "decided" when the launcher asks the adapter to classify the exit: the moment the result is decided. */
    private static final class DecidingAdapter extends RunLauncherTest.FakeAdapter {
        final List<String> order;

        DecidingAdapter(List<String> order) {
            this.order = order;
        }

        @Override
        public TerminalOutcome classify(int exitCode, RunEventSummary seen) {
            order.add("decided");
            return super.classify(exitCode, seen);
        }
    }

    private static ModelProxyReport limited(ModelLimits limits) {
        return new ModelProxyReport(2, Map.of(), List.of(), Map.of(MODEL_CALL, 1), limits);
    }

    private static ModelLimits aLimitLine() {
        return new ModelLimits(Instant.parse("1970-01-01T00:00:00Z"), Map.of("primary-used-percent", 42.0));
    }

    @Test
    void theObservationIsPublishedBeforeTheResultIsDecided() {
        runtime.report = limited(aLimitLine());
        List<String> order = new ArrayList<>();
        RunLauncher ordered = RunLauncherTest.launcher(runtime, new DecidingAdapter(order));
        building(ordered, proxiedUnit(), Set.of(MODEL_CALL));
        ObservingObserver observer = new ObservingObserver(order);

        RunResult result = ordered.launch(command(), observer);
        order.add(result.getClass().getSimpleName());

        assertEquals(List.of("observed", "decided", "RunFinished"), order);
    }

    /** A worker that stops during the teardown must already know that this run has its own result. */
    @Test
    void theAgentsEndIsToldBeforeTheUnitIsRemoved() {
        List<String> order = new ArrayList<>();
        RunObserver observer = new NoOpRunObserver() {
            @Override
            public void agentEnded() {
                order.add("ended");
            }

            @Override
            public void unitReleased() {
                order.add("released");
            }
        };

        launcher.launch(command(), observer);

        assertEquals(List.of("ended", "released"), order);
    }

    @Test
    void aFailedSalvageStillPublishesTheObservationOnce() {
        runtime.report = limited(aLimitLine());
        runtime.salvageFails = new IllegalStateException("TEST salvage fault");
        ObservingObserver observer = new ObservingObserver(new ArrayList<>());

        assertInstanceOf(RunResult.RunFailed.class, launcher.launch(command(), observer));

        assertEquals(1, observer.observations.size());
        assertEquals(List.of("observed"), observer.order);
    }

    @Test
    void anObserverThatThrowsStillGetsTheTerminalResult() {
        runtime.report = limited(aLimitLine());
        ObservingObserver observer = new ObservingObserver(new ArrayList<>());
        observer.fails = new IllegalStateException("TEST observer fault");

        assertInstanceOf(RunResult.RunFinished.class, launcher.launch(command(), observer));

        assertEquals(1, observer.observations.size());
    }

    @Test
    void aRunThatSucceededAfterALimitIsFinished() {
        runtime.report = limited(aLimitLine());
        ObservingObserver observer = new ObservingObserver(new ArrayList<>());

        assertInstanceOf(RunResult.RunFinished.class, launcher.launch(command(), observer));

        assertEquals(1, observer.observations.size());
    }

    @Test
    void aFailedRunAfterALimitIsRateLimited() {
        runtime.report = limited(aLimitLine());
        runtime.finalization = Finalization.salvaged(1, "exited 1");
        ObservingObserver observer = new ObservingObserver(new ArrayList<>());

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                launcher.launch(command(), observer));

        assertEquals(RunFailureCause.CREDENTIAL_RATE_LIMITED.name(), failed.cause());
        assertTrue(failed.detail().contains("(1 model call(s) answered 429)"), failed.detail());
        assertEquals(1, observer.observations.size());
    }

    @Test
    void theObservationCarriesTheLineAndTheRun() {
        runtime.report = limited(aLimitLine());
        ObservingObserver observer = new ObservingObserver(new ArrayList<>());

        launcher.launch(command(), observer);

        assertEquals(command().runId(), observer.observations.getFirst().runId());
        assertEquals(Map.of("primary-used-percent", 42.0), observer.observations.getFirst().numbers());
    }

    @Test
    void noLimitLineNoObservation() {
        runtime.report = limited(null);
        ObservingObserver observer = new ObservingObserver(new ArrayList<>());

        launcher.launch(command(), observer);

        assertTrue(observer.observations.isEmpty());
    }
}
