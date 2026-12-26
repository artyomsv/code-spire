package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.encryption.EncryptionService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

/** One more run worker with a host and a runtime of its own, and everything of it that removes builds or records that. */
final class HostWorker {

    static final Duration RETENTION = Duration.ofDays(7);

    final HeldBuildArm arm;
    final StoresByHand stores;
    final HeldReleases releases = new HeldReleases();
    final HeldDisks disks = new HeldDisks();
    final HeldHosts hosts = new HeldHosts();
    final HeldRetention retention = new HeldRetention();
    final HeldPlaces places = new HeldPlaces();
    final HeldRemovals removals;
    final HeldBuildFixture worker;
    final RunDispatcher dispatcher = new RunDispatcher();
    /** The build lane's work at each status that this worker gave. */
    final List<List<String>> listed = new ArrayList<>();

    HostWorker(StoresByHand.Tables tables, HeldBuildArm arm, RunHost host) {
        this.arm = arm;
        stores = new StoresByHand(tables, arm, new HeldBuildUsers());
        stores.isOn(host);
        worker = new HeldBuildFixture(stores.runs, stores.verifies, arm);
        stores.wire(worker.builds, worker.checks);
        removals = new HeldRemovals(worker.builds, arm);
        wire(tables.source(), host);
        wireTheDispatcher();
    }

    private void wireTheDispatcher() {
        BuildLaneWork work = new BuildLaneWork();
        dispatcher.hand = worker.builds.hand;
        dispatcher.elsewhere = stores.elsewhere;
        dispatcher.workRuns = worker.builds;
        dispatcher.verifies = worker.checks;
        dispatcher.laneWork = work;
        dispatcher.status = new RunWorkerStatusReporter() {
            @Override public synchronized void report() {
                listed.add(work.ids());
            }
        };
    }

    /** The broker gives this command to this worker. */
    RunDispatcherTest.Delivery gets(RunCommand command) {
        RunDispatcherTest.Delivery delivery = new RunDispatcherTest.Delivery(new ArrayList<>());
        dispatcher.onCommand(delivery.of(command)).toCompletableFuture().join();
        return delivery;
    }

    static StoresByHand.Tables tables(DataSource source, ObjectMapper mapper, EncryptionService encryption) {
        return new StoresByHand.Tables(source, mapper, encryption);
    }

    private void wire(DataSource source, RunHost host) {
        releases.dataSource = source;
        releases.store = stores.runs;
        releases.host = host;
        disks.dataSource = source;
        disks.host = host;
        disks.staleAfterSeconds = TwoWorkersCase.STALE_AFTER_SECONDS;
        hosts.dataSource = source;
        hosts.host = host;
        hosts.runtime = arm;
        places.dataSource = source;
        places.store = stores.runs;
        places.host = host;
        places.runtime = arm;
        places.results = stores.elsewhere.results;
        retention.store = stores.runs;
        retention.releases = releases;
        retention.leases = stores.leases;
        retention.hosts = hosts;
        retention.runtime = arm;
        retention.retention = RETENTION;
    }

    boolean isDue(String runId) {
        return releases.due(RETENTION).stream().anyMatch(held -> held.execution().runId().equals(runId));
    }

    boolean isOwedARemoval(String runId) {
        return stores.runs.awaitingRelease().stream().anyMatch(held -> held.execution().runId().equals(runId));
    }
}
