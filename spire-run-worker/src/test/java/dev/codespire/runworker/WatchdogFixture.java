package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import jakarta.enterprise.inject.Vetoed;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** An {@link OrphanWatchdog} over an arm that holds no publication (Kubernetes), with every store faked. */
final class WatchdogFixture {

    static final Duration STALE_AFTER = Duration.ofSeconds(600);

    final List<RunResult> reported = new ArrayList<>();

    final Leases leases = new Leases();

    private final OrphanWatchdog watchdog = new OrphanWatchdog();

    WatchdogFixture(RunLauncherTest.FakeRuntime runtime, RunClaimStore claims) {
        watchdog.runtime = runtime;
        watchdog.claims = claims;
        watchdog.leases = leases;
        watchdog.registry = new RunRegistry();
        watchdog.results = new Reporter(reported);
        watchdog.enabled = true;
        watchdog.staleAfterSeconds = STALE_AFTER.toSeconds();
        watchdog.heartbeatEvery = Duration.ofSeconds(30);
    }

    void sweep() {
        watchdog.sweep();
    }

    /** An arm that lists these units, and nothing else. */
    static class ListingRuntime extends RunLauncherTest.FakeRuntime {

        final List<RunHandle> units = new ArrayList<>();

        @Override
        public List<RunHandle> discoverUnits() {
            return List.copyOf(units);
        }

        @Override
        public void destroy(RunHandle handle) {
            super.destroy(handle);
            units.remove(handle);
        }
    }

    /** Every method the sweep reaches is answered here: an inherited one opens a real database. */
    @Vetoed
    static final class Leases extends WorkspaceLeases {

        final List<String> released = new ArrayList<>();

        private final Map<String, Lease> byRun = new HashMap<>();

        void abandoned(String runId) {
            Instant heartbeat = Instant.now().minus(STALE_AFTER.multipliedBy(2));
            byRun.put(runId, new Lease(runId, "TEST-dead-worker", "TEST-unit", heartbeat, null));
        }

        @Override
        public Optional<Instant> staleBefore(Duration staleAfter) {
            return Optional.of(Instant.now().minus(staleAfter));
        }

        @Override
        public Optional<Lease> find(String runId) {
            return Optional.ofNullable(byRun.get(runId));
        }

        @Override
        public void release(String runId) {
            released.add(runId);
            byRun.remove(runId);
        }
    }

    @Vetoed
    static final class Reporter extends RunResultReporter {

        private final List<RunResult> reported;

        /** False: the broker does not take the result. */
        boolean publishes = true;

        Reporter(List<RunResult> reported) {
            this.reported = reported;
        }

        @Override
        public boolean report(RunResult result) {
            return publishes && reported.add(result);
        }
    }
}
