package dev.codespire.runworker;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static dev.codespire.runworker.HeartbeatLivenessTest.JUST_PAST;
import static dev.codespire.runworker.HeartbeatLivenessTest.at;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Only a heartbeat the database ran resets the liveness count, one that matched no lease included
 * (artyomsv/code-spire#555). JDBC stand-ins rather than a database, so the statement's outcome is chosen.
 */
class LeaseHeartbeatLivenessTest {

    /** What {@code executeUpdate} answers when this worker holds no lease. */
    private static final int NO_ROWS = 0;

    private final HeartbeatLiveness liveness = HeartbeatLivenessTest.started();

    private WorkspaceLeases leasesOn(DataSource source) {
        return leasesOn(source, source);
    }

    private WorkspaceLeases leasesOn(DataSource source, DataSource ofTheChecks) {
        WorkspaceLeases leases = new WorkspaceLeases();
        leases.dataSource = source;
        leases.liveness = liveness;
        leases.checks = new CheckHeartbeat();
        leases.checks.dataSource = ofTheChecks;
        leases.checks.host = TestHosts.of(new HeldBuildArm(List.of(), List.of()), TestHosts.APPLICATION);
        return leases;
    }

    private static <T> T stand(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(LeaseHeartbeatLivenessTest.class.getClassLoader(),
                new Class<?>[] {type}, handler));
    }

    /** A database that cannot be reached. */
    private static DataSource unreachable() {
        return stand(DataSource.class, (proxy, method, args) -> {
            throw new SQLException("TEST database unreachable");
        });
    }

    @Test
    void aHeartbeatThatMatchedNoLeaseStillCounts() {
        liveness.clock = at(JUST_PAST);

        leasesOn(new Database().source()).heartbeat();

        assertEquals(Duration.ZERO, liveness.age(), "the database ran the write; an idle worker is live");
    }

    /** Another worker ends the checks of one that gave no sign of life, whatever its leases say. */
    @Test
    void aHeartbeatWithoutTheChecksDoesNotCount() {
        liveness.clock = at(JUST_PAST);

        leasesOn(new Database().source(), unreachable()).heartbeat();

        assertEquals(JUST_PAST, liveness.age());
    }

    @Test
    void aFailedHeartbeatDoesNotCount() {
        liveness.clock = at(JUST_PAST);

        leasesOn(unreachable()).heartbeat();

        assertEquals(JUST_PAST, liveness.age(), "a worker that cannot write its heartbeat must age out");
    }

    private final TestLogSecrets secrets = new TestLogSecrets();
    private final String first = "TEST-idle:" + UUID.randomUUID();
    private final String second = "TEST-other:" + UUID.randomUUID();
    private final String store = first + LiveSecrets.STORE;
    private final String publication = second + WorkRunWorker.PUBLICATION_SECRETS;

    @AfterEach
    void forgetRegistrations() {
        secrets.close();
    }

    @Test
    void anIdleWorkerBatchesSuffixOnlyKeysAndSkipsEmptyTicks() {
        Database database = new Database();
        WorkspaceLeases leases = leasesOn(database.source());
        ReleasedBuildSecrets.forgetReleased(stand(DataSource.class, (proxy, method, args) -> {
            throw new AssertionError("An empty snapshot must not open a connection");
        }), Set.of());

        secrets.hold(store);
        secrets.hold(publication);
        leases.heartbeat();
        assertEquals(1, database.reads);
        assertTrue(database.bound.containsAll(Set.of(first, second)));
        secrets.assertForgotten(store);
        secrets.assertForgotten(publication);
        leases.heartbeat();
        secrets.assertForgotten(store);
        secrets.assertForgotten(publication);
    }

    @Test
    void failedReleaseReadsKeepProtectionAndDoNotAgeTheWorker() {
        Database database = new Database();
        WorkspaceLeases leases = leasesOn(database.source());
        secrets.hold(first);
        secrets.hold(store);
        secrets.hold(publication);
        for (Failure failure : List.of(Failure.READ, Failure.PARTIAL, Failure.CLOSE)) {
            database.failure = failure;
            database.writes.clear();
            liveness.clock = at(JUST_PAST.multipliedBy(database.reads + 1L));
            leases.heartbeat();
            assertEquals(List.of("run_lease", "work_verify", "run_host"), database.writes);
            assertEquals(Duration.ZERO, liveness.age());
            secrets.assertProtected(first);
            secrets.assertProtected(store);
            secrets.assertProtected(publication);
        }
        assertEquals(3, database.reads);
        database.failure = Failure.NONE;
        leases.heartbeat();
        secrets.assertForgotten(first);
        secrets.assertForgotten(store);
        secrets.assertForgotten(publication);
    }

    @Test
    void aSuccessfulReadCannotSubstituteForEitherWrite() {
        liveness.clock = at(JUST_PAST);
        for (Failure failure : List.of(Failure.LEASE, Failure.CHECK)) {
            Database database = new Database();
            database.failure = failure;
            secrets.hold(first);
            leasesOn(database.source()).heartbeat();
            List<String> attempted = failure == Failure.LEASE ? List.of("run_lease") : List.of("run_lease", "work_verify");
            assertEquals(attempted, database.writes);
            assertEquals(JUST_PAST, liveness.age());
            secrets.assertForgotten(first);
        }
    }

    private enum Failure { NONE, LEASE, CHECK, READ, PARTIAL, CLOSE }

    /** Zero matching leases, with committed releases for the two test runs. */
    private final class Database {
        private Failure failure = Failure.NONE;
        private final List<String> writes = new ArrayList<>();
        private Set<Object> bound;
        private int reads;
        private int timeout;
        private String current;

        DataSource source() {
            return stand(DataSource.class, (proxy, method, args) -> connection());
        }

        private Connection connection() {
            return stand(Connection.class, (proxy, method, args) -> switch (method.getName()) {
                case "prepareStatement" -> statement((String) args[0]);
                case "createArrayOf" -> {
                    assertEquals("text", args[0]);
                    yield stand(Array.class, (array, call, params) -> switch (call.getName()) {
                        case "getArray" -> args[1];
                        case "free" -> null;
                        default -> throw new AssertionError(call);
                    });
                }
                case "close" -> null;
                default -> throw new AssertionError(method);
            });
        }

        private PreparedStatement statement(String sql) {
            timeout = 0;
            return stand(PreparedStatement.class, (proxy, method, args) -> switch (method.getName()) {
                case "setQueryTimeout" -> {
                    timeout = (int) args[0];
                    yield null;
                }
                case "setArray" -> {
                    bound = Set.of((Object[]) ((Array) args[1]).getArray());
                    yield null;
                }
                case "executeUpdate" -> write(sql);
                case "executeQuery" -> read();
                case "setString", "close" -> null;
                default -> throw new AssertionError(method);
            });
        }

        private int write(String sql) throws SQLException {
            String table = sql.split("runworker\\.")[1].split(" ")[0];
            writes.add(table);
            if (failure == Failure.LEASE && table.equals("run_lease")) throw new SQLException();
            if (failure == Failure.CHECK && table.equals("work_verify")) throw new SQLException();
            return NO_ROWS;
        }

        private ResultSet read() throws SQLException {
            assertTrue(timeout > 0);
            reads++;
            if (failure == Failure.READ) throw new SQLException();
            Iterator<String> rows = List.of(first, second).stream().filter(bound::contains).iterator();
            current = null;
            return stand(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
                case "next" -> {
                    if (current != null && failure == Failure.PARTIAL) throw new SQLException();
                    current = rows.hasNext() ? rows.next() : null;
                    yield current != null;
                }
                case "getString" -> current;
                case "close" -> {
                    if (failure == Failure.CLOSE) throw new SQLException();
                    yield null;
                }
                default -> throw new AssertionError(method);
            });
        }
    }
}
