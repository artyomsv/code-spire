package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.encryption.EncryptionService;
import java.time.Duration;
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
    final HeldRemovals removals;
    final HeldBuildFixture worker;

    HostWorker(StoresByHand.Tables tables, HeldBuildArm arm, RunHost host) {
        this.arm = arm;
        stores = new StoresByHand(tables, arm, new HeldBuildUsers());
        stores.isOn(host);
        worker = new HeldBuildFixture(stores.runs, stores.verifies, arm);
        stores.wire(worker.builds, worker.checks);
        removals = new HeldRemovals(worker.builds, arm);
        wire(tables.source(), host);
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
