package dev.codespire.runworker;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.runtime.RuntimeType;
import jakarta.inject.Inject;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;

/**
 * Two workers of one arm on one database (artyomsv/code-spire#677): the one of {@link HeldBuildCase}, and a sibling with an
 * id, stores and a registry of its own. Nothing but the rows and the arm tells one of the other.
 */
abstract class TwoWorkersCase extends HeldBuildCase {

    /** The test profile's own. A dead owner is one whose sign of life was moved back by more. */
    static final long STALE_AFTER_SECONDS = 86_400;

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    Sibling other;

    @BeforeEach
    void wireTheSibling() {
        other = new Sibling();
    }

    /** One more worker, wired as the application wires its own. */
    final class Sibling {
        private final StoresByHand stores = new StoresByHand(
                new StoresByHand.Tables(dataSource, mapper, encryption), fixture.runtime, limitedUsers());
        final WorkspaceLeases leases = stores.leases;
        final WorkVerifyStore verifies = stores.verifies;
        final WorkRunStore runs = stores.runs;
        final HeldBuildFixture worker = new HeldBuildFixture(runs, verifies, fixture.runtime);
        final OrphanWatchdog watchdog = new OrphanWatchdog();

        Sibling() {
            stores.wire(worker.builds, worker.checks);
            wireTheWatchdog();
        }

        private void wireTheWatchdog() {
            watchdog.runtime = fixture.runtime;
            watchdog.leases = leases;
            watchdog.claims = stores.claims;
            watchdog.registry = worker.builds.registry;
            watchdog.results = worker.builds.results;
            watchdog.enabled = true;
            watchdog.staleAfterSeconds = STALE_AFTER_SECONDS;
            watchdog.heartbeatEvery = Duration.ofSeconds(30);
            watchdog.stops = new HeldStops();
            watchdog.stops.dataSource = dataSource;
            watchdog.stops.host = stores.runs.host;
        }
    }

    /** The owner of the checks of this build gave no sign of life for longer than the stale time. */
    void ownerIsDead(String heldRunId) {
        change("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '2 days' WHERE run_id=?", heldRunId);
    }

    void change(String sql, String runId) {
        try {
            execute(sql, runId);
        } catch (SQLException refused) {
            throw new IllegalStateException(refused);
        }
    }

    static boolean lists(WorkVerifyStore store, RunCommand.VerifyWork check) {
        return store.endable(RuntimeType.DOCKER, Set.of()).stream().anyMatch(row -> row.attemptId().equals(check.attemptId()));
    }

    /** What was reported of the check: each worker sends every stored result, so either one may have sent it. */
    String reasonOf(RunCommand.VerifyWork check) {
        return Stream.of(fixture, other.worker).filter(worker -> worker.checked.containsKey(check.attemptId())).findFirst()
                .orElseThrow(() -> new AssertionError("nothing was reported of the check " + check.attemptId()))
                .reasonOf(check);
    }

    boolean isReported(RunCommand.VerifyWork check) {
        return fixture.checked.containsKey(check.attemptId()) || other.worker.checked.containsKey(check.attemptId());
    }

    RunVerification.RunWorkVerified resultOf(HeldBuildFixture worker, RunCommand.VerifyWork check) {
        return worker.checked.get(check.attemptId());
    }

    /** How many transactions wait for a lock of this held build, whoever has it: for all hosts, or for this one. */
    int waitingFor(String heldRunId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT count(*) FROM pg_locks l CROSS JOIN (SELECT hashtextextended('held-build:' || ?, 0) AS id
                    UNION ALL SELECT hashtextextended('held-build-on:' || ? || ' ' || ?, 0)) k
                WHERE l.locktype='advisory' AND NOT l.granted
                    AND l.classid::bigint = ((k.id >> 32) & 4294967295) AND l.objid::bigint = (k.id & 4294967295)
                """)) {
            ps.setString(1, heldRunId);
            ps.setString(2, users.host.id());
            ps.setString(3, heldRunId);
            try (ResultSet row = ps.executeQuery()) {
                row.next();
                return row.getInt(1);
            }
        } catch (SQLException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    /** A database that refuses every connection. */
    static DataSource refusing() {
        return (DataSource) Proxy.newProxyInstance(TwoWorkersCase.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, arguments) -> {
                    throw new SQLException("TEST database away");
                });
    }
}
