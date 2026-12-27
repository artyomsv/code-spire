package dev.codespire.runworker;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;

import static dev.codespire.runworker.HeartbeatLivenessTest.JUST_PAST;
import static dev.codespire.runworker.HeartbeatLivenessTest.at;
import static org.junit.jupiter.api.Assertions.assertEquals;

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

    /** A database that runs every statement and matches no row. */
    private static DataSource answering() {
        PreparedStatement statement = stand(PreparedStatement.class,
                (proxy, method, args) -> "executeUpdate".equals(method.getName()) ? NO_ROWS : null);
        Connection connection = stand(Connection.class,
                (proxy, method, args) -> "prepareStatement".equals(method.getName()) ? statement : null);
        return stand(DataSource.class, (proxy, method, args) -> connection);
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

        leasesOn(answering()).heartbeat();

        assertEquals(Duration.ZERO, liveness.age(), "the database ran the write; an idle worker is live");
    }

    /** Another worker ends the checks of one that gave no sign of life, whatever its leases say. */
    @Test
    void aHeartbeatWithoutTheChecksDoesNotCount() {
        liveness.clock = at(JUST_PAST);

        leasesOn(answering(), unreachable()).heartbeat();

        assertEquals(JUST_PAST, liveness.age());
    }

    @Test
    void aFailedHeartbeatDoesNotCount() {
        liveness.clock = at(JUST_PAST);

        leasesOn(unreachable()).heartbeat();

        assertEquals(JUST_PAST, liveness.age(), "a worker that cannot write its heartbeat must age out");
    }
}
