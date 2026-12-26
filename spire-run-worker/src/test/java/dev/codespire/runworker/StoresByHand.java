package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.runtime.RunRuntime;
import javax.sql.DataSource;

/** The stores of one more run worker, wired as the application wires its own. Each has a lease owner of its own. */
final class StoresByHand {

    /** What two workers of one deployment share. */
    record Tables(DataSource source, ObjectMapper mapper, EncryptionService encryption) {
    }

    final WorkspaceLeases leases = new WorkspaceLeases();
    final WorkRunStore runs = new WorkRunStore();
    final WorkVerifyStore verifies = new WorkVerifyStore();
    final RunClaimStore claims = new RunClaimStore();
    final WorkPublicationClaims publications = new WorkPublicationClaims();
    final HeldElsewhere elsewhere = new HeldElsewhere();
    private final PublicationPlaces places = new PublicationPlaces();
    private final DeclinedPermits declined = new DeclinedPermits();
    private final GuestRows guests = new GuestRows();
    private final HeldBuildUsers users;

    StoresByHand(Tables tables, RunRuntime arm, HeldBuildUsers users) {
        this.users = users;
        users.dataSource = tables.source();
        users.runtime = arm;
        elsewhere.runtime = arm;
        users.staleAfterSeconds = TwoWorkersCase.STALE_AFTER_SECONDS;
        leases.dataSource = tables.source();
        leases.liveness = HeartbeatLivenessTest.unstarted();
        leases.checks = new CheckHeartbeat();
        leases.checks.dataSource = tables.source();
        claims.dataSource = tables.source();
        places.dataSource = tables.source();
        declined.dataSource = tables.source();
        wireTheRows(tables);
        publications.dataSource = tables.source();
        publications.store = runs;
        publications.leases = leases;
        publications.users = users;
        guests.dataSource = tables.source();
        guests.staleAfterSeconds = TwoWorkersCase.STALE_AFTER_SECONDS;
        isOn(TestHosts.of(arm, TestHosts.APPLICATION));
    }

    /** Every store that writes or asks for the name of the host. */
    void isOn(RunHost host) {
        runs.host = host;
        verifies.host = host;
        users.host = host;
        publications.host = host;
        places.host = host;
        declined.host = host;
        guests.host = host;
        elsewhere.host = host;
        leases.checks.host = host;
    }

    private void wireTheRows(Tables tables) {
        runs.dataSource = tables.source();
        runs.mapper = tables.mapper();
        runs.encryption = tables.encryption();
        runs.leases = leases;
        runs.objects = new HeldObjects();
        runs.objects.dataSource = tables.source();
        runs.objects.encryption = tables.encryption();
        verifies.dataSource = tables.source();
        verifies.mapper = tables.mapper();
        verifies.encryption = tables.encryption();
        verifies.leases = leases;
        verifies.staleAfterSeconds = TwoWorkersCase.STALE_AFTER_SECONDS;
    }

    private void wireTheAnswer(WorkRunWorker builds) {
        elsewhere.dataSource = runs.dataSource;
        elsewhere.claims = claims;
        elsewhere.declined = declined;
        elsewhere.stored = builds.stored;
        elsewhere.results = builds.results;
        elsewhere.registry = builds.registry;
        elsewhere.hand = builds.hand;
    }

    /** The two consumers of one worker. They share a registry already. */
    void wire(WorkRunWorker builds, WorkVerifyWorker checks) {
        users.registry = builds.registry;
        builds.store = runs;
        builds.claims = claims;
        builds.leases = leases;
        builds.users = users;
        builds.publications = publications;
        builds.declined = declined;
        builds.places = places;
        builds.guests = guests;
        builds.host = runs.host;
        builds.elsewhere = elsewhere;
        wireTheAnswer(builds);
        checks.store = verifies;
        checks.runs = runs;
        checks.users = users;
        checks.claims = claims;
    }
}
