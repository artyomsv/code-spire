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
import java.util.concurrent.CompletableFuture;

/** An {@link OrphanWatchdog} over an arm that holds no publication (Kubernetes), with every store faked. */
final class WatchdogFixture {

    static final Duration STALE_AFTER = Duration.ofSeconds(600);

    final List<RunResult> reported = new ArrayList<>();

    final Leases leases = new Leases();

    final RunRegistry registry = new RunRegistry();

    private final OrphanWatchdog watchdog = new OrphanWatchdog();

    WatchdogFixture(RunLauncherTest.FakeRuntime runtime, RunClaimStore claims) {
        watchdog.runtime = runtime;
        watchdog.claims = claims;
        watchdog.leases = leases;
        watchdog.registry = registry;
        watchdog.stops = unusedBuilds();
        watchdog.results = new Reporter(reported);
        watchdog.enabled = true;
        watchdog.staleAfterSeconds = STALE_AFTER.toSeconds();
        watchdog.heartbeatEvery = Duration.ofSeconds(30);
    }

    /** Nobody uses a held build, so each stop runs. Who does is read from the database (TwoWorkersWatchdogTest). */
    static HeldStops unusedBuilds() {
        return new HeldStops() {
            @Override
            boolean whileUnused(String heldRunId, Duration staleAfter, Runnable stop) {
                stop.run();
                return true;
            }
        };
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

        void alive(String runId) {
            byRun.put(runId, new Lease(runId, "TEST-other-worker", "TEST-unit", Instant.now(), null));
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

    /**
     * A broker. {@link #report} and {@link #await} are the real ones, so a wait is bounded as in production; only the
     * send is faked, which would reach a real emitter.
     */
    @Vetoed
    static final class Reporter extends RunResultReporter {

        private final List<RunResult> reported;

        private final List<CompletableFuture<Void>> unanswered = new ArrayList<>();

        /** False: the broker does not take the result. */
        boolean publishes = true;

        /** How many results the broker holds before it answers all of them; {@link Integer#MAX_VALUE}: it never does. */
        int acksAfter = 1;

        Reporter(List<RunResult> reported) {
            this.reported = reported;
        }

        /** Every sent result, the ones the broker never answers too. */
        @Override
        public CompletableFuture<?> send(RunResult result) {
            if (!publishes) {
                return CompletableFuture.failedFuture(new IllegalStateException("TEST-broker-refused"));
            }
            reported.add(result);
            CompletableFuture<Void> answer = new CompletableFuture<>();
            unanswered.add(answer);
            if (unanswered.size() >= acksAfter) {
                unanswered.forEach(held -> held.complete(null));
                unanswered.clear();
            }
            return answer;
        }
    }
}
