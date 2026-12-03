package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunEventRecord;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.FailureCause;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TerminalOutcome;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.ModelLimits;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunHandle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a unit's model proxy saw decides why a failed run failed (harness reviews step 3): a 401 on a model call is the
 * vendor refusing the credential, which marks the pool member; an undeclared path is blocked egress; a 403 is neither.
 */
class RunLauncherModelProxyTest {

    /**
     * Answers {@link #modelProxyOf} with the report a test sets. Overridden on purpose: the interface's default returns
     * {@link ModelProxyReport#NONE}, so a fake that left it alone would make every test below pass with the launcher
     * never reading the report (the CLAUDE.md saga-fake gotcha).
     */
    static class ProxiedRuntime extends RunLauncherTest.FakeRuntime {
        ModelProxyReport report = ModelProxyReport.NONE;
        int reads;
        /** Images this runtime holds; describing any other throws, as a failed pull does. */
        final java.util.Set<String> images = new java.util.HashSet<>();
        final List<String> described = new java.util.ArrayList<>();
        int created;

        @Override
        public ModelProxyReport modelProxyOf(RunHandle handle) {
            reads++;
            return report;
        }

        @Override
        public dev.codespire.runtime.ImageDescription describeImage(String image) {
            described.add(image);
            if (!images.contains(image)) throw new IllegalStateException("TEST pull access denied for " + image);
            return new dev.codespire.runtime.ImageDescription("TEST-pinned", Map.of());
        }

        @Override
        public RunHandle create(dev.codespire.runtime.RunUnitSpec spec) {
            created++;
            return super.create(spec);
        }
    }

    static final String PROXY_IMAGE = "TEST-model-proxy:missing";

    /** A unit as the builder makes it with a model proxy; the launcher only reads its model proxy's image. */
    static dev.codespire.runtime.RunUnitSpec proxiedUnit() {
        return directUnit().withModelProxy(new dev.codespire.runtime.ContainerSpec(PROXY_IMAGE, List.of(),
                Map.of("SPIRE_MODEL_SECRET", "TEST-model-key"), List.of()));
    }

    /** A unit as the builder makes it without a model proxy: every factory build under REVIEWS. */
    static dev.codespire.runtime.RunUnitSpec directUnit() {
        dev.codespire.runtime.ContainerSpec init = new dev.codespire.runtime.ContainerSpec("TEST-publisher",
                List.of("spire-clone"), Map.of(), List.of(dev.codespire.runtime.Mount.writable("workspace", "/workspace")));
        dev.codespire.runtime.ContainerSpec agent = new dev.codespire.runtime.ContainerSpec("TEST-agent", List.of("fake"),
                Map.of(), List.of(dev.codespire.runtime.Mount.writable("workspace", "/workspace"),
                        dev.codespire.runtime.Mount.writable("handoff", "/handoff")));
        dev.codespire.runtime.ContainerSpec publisher = new dev.codespire.runtime.ContainerSpec("TEST-publisher",
                List.of("spire-publish-none"), Map.of(), List.of(dev.codespire.runtime.Mount.readOnly("handoff", "/handoff")));
        return new dev.codespire.runtime.RunUnitSpec(command().runId(), init, agent,
                publisher, dev.codespire.runtime.EnterpriseEnvironment.NONE,
                new dev.codespire.runtime.EgressPolicy(dev.codespire.runtime.EgressPolicy.Mode.ENFORCE,
                        java.util.Set.of("TEST-vendor.example.test")),
                1L << 30, 1_000_000_000L, 1L << 30, java.time.Duration.ofSeconds(60));
    }

    /** The launcher's builder answering every kind of unit with the given one, whose harness named no model call. */
    static void building(RunLauncher launcher, dev.codespire.runtime.RunUnitSpec unit) {
        building(launcher, unit, Set.of());
    }

    /** The same, with the model call paths the builder took from the harness's route. */
    static void building(RunLauncher launcher, dev.codespire.runtime.RunUnitSpec unit, Set<String> modelCallPaths) {
        RunUnitBuilder builder = new RunUnitBuilder() {
            @Override
            BuiltUnit builtRun(RunCommand.ExecuteRun command, dev.codespire.harness.HarnessAdapter adapter) {
                return new BuiltUnit(unit, modelCallPaths);
            }

            @Override
            BuiltUnit builtReview(RunCommand.ExecuteReviewRun review, dev.codespire.harness.HarnessAdapter adapter) {
                return new BuiltUnit(unit, modelCallPaths);
            }
        };
        // The mode that proxies reviews, so a fork reaches the built-unit check (an arm with no route) these fake.
        builder.credentialProxyMode = CredentialProxyMode.REVIEWS;
        builder.egressMode = dev.codespire.runtime.EgressPolicy.Mode.ENFORCE;
        launcher.builder = builder;
    }

    /** What the model proxy logs for every request it refused: a fixed token, never the target. */
    private static final String UNDECLARED = "<refused>";

    private static final String REFUSED_DETAIL =
            "the model proxy refused a request the harness does not declare (" + UNDECLARED + ")";

    private final ProxiedRuntime runtime = new ProxiedRuntime();

    private final RunLauncher launcher = launcher(runtime);

    /** A route the harness named as its model call, and one it did not (an account check). */
    private static final String MODEL_CALL = "/TEST/model";

    private static final String OTHER_ROUTE = "/TEST/account/check";

    /** A proxied unit whose harness named {@link #MODEL_CALL}, as the builder hands it over; its image is held. */
    @BeforeEach
    void proxiedByTheHarness() {
        runtime.images.add(PROXY_IMAGE);
        building(launcher, proxiedUnit(), Set.of(MODEL_CALL));
    }

    static RunLauncher launcher(ProxiedRuntime runtime) {
        return RunLauncherTest.launcher(runtime, new RunLauncherTest.FakeAdapter());
    }

    static RunCommand.ExecuteRun command() {
        return RunLauncherTest.commandWithNoCredentials();
    }

    private RunResult.RunFailed failed() {
        return assertInstanceOf(RunResult.RunFailed.class, launcher.launch(command(), RunObserver.IGNORING));
    }

    @Test
    void aFourOhOneOnTheHarnesssModelCallPathIsCredentialRejected() {
        runtime.report = new ModelProxyReport(2, Map.of(MODEL_CALL, 1), List.of());
        runtime.finalization = Finalization.salvaged(1, "exited 1");

        RunResult.RunFailed failed = failed();

        assertEquals(RunFailureCause.CREDENTIAL_REJECTED.name(), failed.cause());
        assertEquals(RunFailureCause.CREDENTIAL_REJECTED, RunFailureCause.of(failed.cause()));
        assertTrue(failed.detail().contains("(1 model call(s) answered 401)"), failed.detail());
        assertEquals(1, runtime.reads);
    }

    /**
     * A 401 on a route the harness did not name (a seat's account check) is not a refused credential: marking the pool
     * member on it would retire a healthy credential. The run keeps the adapter's own cause and detail.
     */
    @Test
    void aFourOhOneOnAnotherRouteKeepsTheAdaptersCause() {
        runtime.report = new ModelProxyReport(2, Map.of(OTHER_ROUTE, 2), List.of());
        runtime.finalization = Finalization.salvaged(1, "exited 1");

        RunResult.RunFailed failed = failed();

        assertEquals(FailureCause.HARNESS_EXIT_NONZERO.name(), failed.cause(), "the adapter's own cause");
        assertEquals("exit 1", failed.detail(), "the adapter's own detail");
        assertEquals(1, runtime.reads, "guards the guard: the report was read and its 401 was not on the model call");
    }

    /** A unit whose agent holds the credential has no model proxy, so no route of it can be a refused credential. */
    @Test
    void aDirectUnitNamesNoModelCallPath() {
        dev.codespire.harness.HarnessInvocation invocation = new dev.codespire.harness.HarnessInvocation("TEST-run",
                "TEST prompt", "/workspace", "TEST-model", Map.of(), java.time.Duration.ofSeconds(60));
        dev.codespire.harness.CredentialRoute route = new dev.codespire.harness.CredentialRoute(
                "https://TEST-vendor.example.test", dev.codespire.harness.CredentialRoute.Injection.BEARER,
                Set.of(MODEL_CALL, OTHER_ROUTE), List.of(), Set.of(MODEL_CALL));

        assertEquals(Set.of(), AgentCredential.direct(invocation).modelCallPaths());
        assertEquals(Set.of(MODEL_CALL), AgentCredential.proxied(invocation, route, Map.of()).modelCallPaths());
    }

    /**
     * A request that is not a rejection (a 403 among them: a challenge or an entitlement answer, which the report counts
     * as a request and nothing more) marks nothing, and the run keeps the harness's own cause and detail, untouched.
     */
    @Test
    void aRequestThatIsNotARejectionMarksNothing() {
        runtime.report = new ModelProxyReport(1, Map.of(), List.of());
        runtime.finalization = Finalization.salvaged(1, "exited 1");

        RunResult.RunFailed failed = failed();

        assertNotEquals(RunFailureCause.CREDENTIAL_REJECTED.name(), failed.cause());
        assertEquals(FailureCause.HARNESS_EXIT_NONZERO.name(), failed.cause(), "the adapter's own cause");
        assertEquals("exit 1", failed.detail(), "the adapter's own detail, with nothing of the proxy's put on it");
        assertEquals(1, runtime.reads, "guards the guard: the report was read and said nothing");
    }

    @Test
    void aRefusedModelPathFailsAsBlockedEgress() {
        runtime.report = new ModelProxyReport(2, Map.of(), List.of(UNDECLARED));
        runtime.finalization = Finalization.salvaged(1, "exited 1");

        RunResult.RunFailed failed = failed();

        assertEquals(RunFailureCause.BLOCKED_EGRESS.name(), failed.cause());
        assertTrue(failed.detail().contains(REFUSED_DETAIL), failed.detail());
    }

    /** A refused credential is the more exact story than a refused host, so it wins over the egress proxy's. */
    @Test
    void aRejectedCredentialOutranksARefusedHost() {
        runtime.report = new ModelProxyReport(1, Map.of(MODEL_CALL, 1), List.of());
        runtime.egress = List.of(new EgressAttempt("TEST-undeclared.example.test", 443, false));
        runtime.finalization = Finalization.salvaged(1, "exited 1");

        assertEquals(RunFailureCause.CREDENTIAL_REJECTED.name(), failed().cause());
    }

    /** Nobody observed the exit, but the model proxy's record is still read before the unit is preserved. */
    @Test
    void theReportIsReadWhenSalvageFails() {
        runtime.report = new ModelProxyReport(1, Map.of(MODEL_CALL, 1), List.of());
        runtime.salvageFails = new IllegalStateException("TEST daemon went away");

        RunResult.RunFailed failed = failed();

        assertEquals(RunFailureCause.CREDENTIAL_REJECTED.name(), failed.cause());
        assertEquals(1, runtime.reads);
    }

    /** An overrun is unobserved too, through the salvaged path's other branch. */
    @Test
    void anOverrunAfterARefusedPathIsBlockedEgress() {
        runtime.report = new ModelProxyReport(1, Map.of(), List.of(UNDECLARED));
        runtime.finalization = Finalization.overran("the wall clock ran out");

        RunResult.RunFailed failed = failed();

        assertEquals(RunFailureCause.BLOCKED_EGRESS.name(), failed.cause());
        assertTrue(failed.detail().contains(REFUSED_DETAIL), failed.detail());
    }

    @Test
    void aCleanReportChangesNothing() {
        runtime.report = new ModelProxyReport(3, Map.of(), List.of());
        runtime.finalization = Finalization.salvaged(1, "exited 1");

        assertEquals(FailureCause.HARNESS_EXIT_NONZERO.name(), failed().cause());
        assertEquals(1, runtime.reads);
    }

    /** A run that succeeded keeps its outcome whatever the proxy saw: only a failed run is explained by it. */
    @Test
    void aFinishedRunIsNotRewrittenByARejection() {
        runtime.report = new ModelProxyReport(2, Map.of(MODEL_CALL, 1), List.of());

        assertInstanceOf(RunResult.RunFinished.class, launcher.launch(command(), RunObserver.IGNORING));
    }

    /** Records what it was told about the credential, in order, into the same list the adapter writes to. */
    private static final class ObservingObserver implements RunObserver {
        final List<RunResult.RunCredentialObserved> observations = new ArrayList<>();
        final List<String> order;
        RuntimeException fails;

        ObservingObserver(List<String> order) {
            this.order = order;
        }

        @Override
        public void event(RunEventRecord record) {
        }

        @Override
        public void unitCreated(String unitId, RunNotes notes) {
        }

        @Override
        public void unitReleased() {
        }

        @Override
        public void credentialObserved(RunResult.RunCredentialObserved observed) {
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

    /** A report that cannot be read is no report: the run is decided without it. */
    @Test
    void anUnreadableReportIsNone() {
        ProxiedRuntime throwing = new ProxiedRuntime() {
            @Override
            public ModelProxyReport modelProxyOf(RunHandle handle) {
                throw new IllegalStateException("TEST log gone");
            }
        };
        throwing.finalization = Finalization.salvaged(1, "exited 1");

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                launcher(throwing).launch(command(), RunObserver.IGNORING));

        assertEquals(FailureCause.HARNESS_EXIT_NONZERO.name(), failed.cause());
    }
}
