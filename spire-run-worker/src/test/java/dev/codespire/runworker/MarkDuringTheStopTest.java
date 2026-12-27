package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A stop that comes while the mark of a publisher is written into the row, as on Docker (artyomsv/code-spire#679). Until the
 * mark is committed nothing was started.
 */
@QuarkusTest
class MarkDuringTheStopTest extends PermitCase {

    /** What the database does when the mark is committed. */
    @FunctionalInterface
    private interface Commit {
        void of(Connection connection) throws SQLException;
    }

    @BeforeEach
    void asOnDocker() {
        theMarkIsInTheRow();
    }

    /** Every look at the stop before the write said that this worker goes on. */
    @Test
    void aStopWhileTheRowIsLockedGivesThePermitBack() throws Exception {
        AtomicReference<Connection> holder = new AtomicReference<>();
        fixture.runtime.beforeTheMark = () -> {
            fixture.runtime.beforeTheMark = () -> { }; // The sibling has the same arm.
            holder.set(lockingTheRow());
        };
        Future<?> publishing = threads.submit(() -> controlOf(fixture).onControl(permit));
        try {
            until(() -> holder.get() != null && isWaitedFor(holder.get()));
            stops();
        } finally {
            unlock(holder.get());
        }

        publishing.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(false), fixture.runtime.marks);
        assertTrue(isLeaseBack(), "it would keep a living worker away");
        assertGivenBack();
    }

    private Connection lockingTheRow() {
        try {
            Connection connection = dataSource.getConnection();
            connection.setAutoCommit(false);
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT 1 FROM runworker.work_run WHERE run_id=? FOR UPDATE")) {
                ps.setString(1, held.runId());
                ps.executeQuery().close();
            }
            return connection;
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Asked on the connection that has the lock. */
    private static boolean isWaitedFor(Connection holder) {
        try (PreparedStatement ps = holder.prepareStatement(
                "SELECT count(*) FROM pg_locks WHERE NOT granted AND pg_backend_pid()=ANY(pg_blocking_pids(pid))");
                ResultSet row = ps.executeQuery()) {
            row.next();
            return row.getInt(1) > 0;
        } catch (SQLException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    private static void unlock(Connection holder) throws SQLException {
        if (holder == null) {
            return;
        }
        try (holder) {
            holder.rollback();
        }
    }

    private boolean isLeaseBack() {
        return leases.find(held.runId()).orElseThrow().preserved();
    }

    @Test
    void aCommitOfTheMarkThatFailsInTheStopGivesThePermitBack() {
        commitsTheMark(connection -> {
            stops();
            connection.rollback();
            throw new SQLException("TEST commit refused");
        });

        controlOf(fixture).onControl(permit);

        assertTrue(isLeaseBack(), "it would keep a living worker away");
        assertGivenBack();
    }

    /** The row says that a publisher may have been started, so the permit must not go back. */
    @Test
    void aMarkWhoseAnswerWasLostInTheStopKeepsTheClaimAndGivesItsLeaseBack() {
        commitsTheMark(connection -> {
            stops();
            connection.commit();
            throw new SQLException("TEST the answer was lost");
        });

        controlOf(fixture).onControl(permit);

        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(permit));
        assertEquals(List.of(), owners, "no publisher may start after a mark that failed");
        assertTrue(isLeaseBack(), "it would keep a living worker away");
    }

    /**
     * Else the database is closed under it. The mark stays in the row and nothing was started, so a living worker goes on at
     * once with the publisher that was made.
     */
    @Test
    void theStopWaitsForTheCommitOfTheMarkAndNothingIsStartedAfterIt() {
        fixture.builds.deadline = new StopDeadline();
        fixture.builds.deadline.budget = Duration.ofMillis(300);
        boolean[] isOverEarly = {true};
        commitsTheMark(connection -> {
            stops();
            fixture.builds.awaitHandBacks(null);
            isOverEarly[0] = fixture.builds.deadline.timeLeft().isPositive();
            connection.commit();
        });

        controlOf(fixture).onControl(permit);

        assertFalse(isOverEarly[0], "the stop did not wait");
        assertEquals(List.of(false), fixture.runtime.marks);
        assertEquals(List.of(), owners, "no publisher may start in a stop");
        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(permit));
        assertTrue(isLeaseBack(), "it would keep a living worker away");

        other.worker.builds.recover();

        assertEquals(List.of(other.leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    private void commitsTheMark(Commit commit) {
        fixture.builds.places = new PublicationPlaces();
        fixture.builds.places.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        fixture.builds.places.dataSource = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {DataSource.class}, (proxy, method, arguments) -> committing(dataSource.getConnection(), commit));
    }

    private Connection committing(Connection real, Commit commit) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, arguments) -> {
                    if ("commit".equals(method.getName())) {
                        commit.of(real);
                        return null;
                    }
                    try {
                        return method.invoke(real, arguments);
                    } catch (InvocationTargetException failed) {
                        throw failed.getCause();
                    }
                });
    }
}
