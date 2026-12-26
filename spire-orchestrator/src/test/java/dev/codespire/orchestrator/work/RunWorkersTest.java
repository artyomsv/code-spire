package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.FactoryRunProjection.QueuedRun;
import dev.codespire.orchestrator.work.SlotCount.Listing;
import dev.codespire.orchestrator.work.SlotCount.Worker;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What is kept of a worker's status, on the real tables. */
@QuarkusTest
class RunWorkersTest {

    private static final String WORKER = "TEST-one";

    @Inject DataSource dataSource;
    @Inject RunWorkerStatusConsumer statuses;
    @Inject FactoryRunProjection runs;

    @BeforeEach
    @AfterEach
    void forgetTheWorkers() throws SQLException {
        execute("DELETE FROM run_worker");
    }

    private void execute(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.executeUpdate();
        }
    }

    private void says(long sequence, List<String> holds) {
        statuses.keep(new RunWorkerStatus(WORKER, "DOCKER", 2, sequence, Instant.EPOCH, List.of(3, 5), holds, false));
    }

    private Worker worker() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            List<Worker> all = SlotRows.workers(c).all();
            assertEquals(1, all.size());
            return all.getFirst();
        }
    }

    private Map<String, Boolean> listed() throws SQLException {
        return listed(worker());
    }

    private static Map<String, Boolean> listed(Worker worker) {
        return worker.listings().stream().collect(Collectors.toMap(Listing::holdId, Listing::isHeld));
    }

    @Test
    void anIdThatLeftTheListKeepsItsRow() throws SQLException {
        says(1, List.of("TEST-a", "TEST-b"));
        execute("UPDATE run_worker_hold SET seen_at=now()-interval '5 minutes'");

        says(2, List.of("TEST-b"));

        assertEquals(Map.of("TEST-a", false, "TEST-b", true), listed());
        Instant recent = Instant.now().minusSeconds(120);
        assertEquals(List.of(), worker().listings().stream().filter(listing -> listing.seenAt().isBefore(recent)).toList(),
                "both have the time of this status");
    }

    /** The two minutes count from the status without it, not from the newest one. */
    @Test
    void theTimeAnIdLeftDoesNotMove() throws SQLException {
        says(1, List.of("TEST-a"));
        says(2, List.of());
        execute("UPDATE run_worker_hold SET seen_at=now()-interval '5 minutes'");
        Instant left = worker().listings().getFirst().seenAt();

        says(3, List.of());

        assertEquals(left, worker().listings().getFirst().seenAt());
    }

    @Test
    void anIdThatCameBackIsHeldAgain() throws SQLException {
        says(1, List.of("TEST-a"));
        says(2, List.of());
        says(3, List.of("TEST-a"));

        assertEquals(Map.of("TEST-a", true), listed());
    }

    @Test
    void anOldStatusChangesNoList() throws SQLException {
        says(7, List.of("TEST-a"));

        says(7, List.of());
        says(6, List.of("TEST-b"));

        assertEquals(Map.of("TEST-a", true), listed());
    }

    /** Null is an older version: it says nothing, which is not the same as "none". */
    @Test
    void aStatusWithoutTheListsTouchesNone() throws SQLException {
        says(1, List.of("TEST-a"));

        statuses.keep(new RunWorkerStatus(WORKER, "DOCKER", 2, 2, Instant.EPOCH));

        assertEquals(Map.of("TEST-a", true), listed());
        assertNull(worker().partitions());
    }

    @Test
    void thePartitionsAndTheStopAreKept() throws SQLException {
        says(1, List.of());
        assertEquals(List.of(3, 5), worker().partitions());
        assertFalse(worker().isStopped());

        statuses.keep(new RunWorkerStatus(WORKER, "DOCKER", 0, 2, Instant.EPOCH, List.of(), List.of("TEST-a"), true));

        assertEquals(List.of(), worker().partitions());
        assertTrue(worker().isStopped());
        assertEquals(Map.of("TEST-a", true), listed());
    }

    /** Else the worker is new and its list is old, and a run that it took counts for nobody. */
    @Test
    void aListThatCannotBeStoredKeepsTheWholeOldStatus() throws SQLException {
        says(1, List.of("TEST-a"));

        String refusedByTheDatabase = "TEST-\0";
        statuses.keep(new RunWorkerStatus(WORKER, "DOCKER", 2, 2, Instant.EPOCH, List.of(9), List.of(refusedByTheDatabase), false));

        assertEquals(List.of(3, 5), worker().partitions());
        assertEquals(Map.of("TEST-a", true), listed());
    }

    @Test
    void aStatusThatArrivesDuringAReadIsNotHalfRead() throws SQLException {
        says(1, List.of("TEST-a"));
        RunWorkerStatus next = new RunWorkerStatus(WORKER, "DOCKER", 0, 2, Instant.EPOCH, List.of(), List.of("TEST-b"), true);

        try (Connection c = dataSource.getConnection()) {
            Worker read = SlotRows.workers(afterEachQuery(c, () -> statuses.keep(next))).all().getFirst();

            assertEquals(List.of(3, 5), read.partitions());
            assertEquals(Map.of("TEST-a", true), listed(read));
        }
        assertEquals(Map.of("TEST-a", false, "TEST-b", true), listed(), "guards the guard: the status did arrive");
    }

    private static Connection afterEachQuery(Connection real, Runnable arrival) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, given) -> {
                    Object answer = method.invoke(real, given);
                    return answer instanceof PreparedStatement statement ? afterEachQuery(statement, arrival) : answer;
                });
    }

    private static PreparedStatement afterEachQuery(PreparedStatement real, Runnable arrival) {
        return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class}, (proxy, method, given) -> {
                    Object answer = method.invoke(real, given);
                    if (method.getName().equals("executeQuery")) {
                        arrival.run();
                    }
                    return answer;
                });
    }

    @Test
    void afterADayOnlyWhatLeftIsForgotten() throws SQLException {
        says(1, List.of("TEST-gone", "TEST-held"));
        says(2, List.of("TEST-held"));
        execute("UPDATE run_worker_hold SET seen_at=now()-interval '25 hours'");

        statuses.keep(new RunWorkerStatus(WORKER, "DOCKER", 2, 3, Instant.EPOCH));

        assertEquals(Map.of("TEST-held", true), listed());
    }

    /** Without its record it would look like a run that no worker took yet, and take a slot again. */
    @Test
    void whatLeftIsRememberedWhileItsRunIsOpen() throws SQLException {
        String run = "run::github:TEST-WS/TEST-REPO:TEST-remembered:1";
        assertTrue(runs.queued(new QueuedRun(run, "codex", "TEST-MODEL", "main", "a".repeat(40), "TEST-branch", "TEST-bot", null), null, null));
        try {
            says(1, List.of(run));
            says(2, List.of());
            execute("UPDATE run_worker_hold SET seen_at=now()-interval '25 hours'");
            execute("UPDATE run_worker SET seen_at=now()-interval '25 hours'");

            RunWorkerStatus another = new RunWorkerStatus("TEST-two", "DOCKER", 2, 1, Instant.EPOCH, List.of(), List.of(), false);
            statuses.keep(another);
            assertEquals(1, rows("run_worker_hold"), "the row, and with it the worker that it belongs to");
            assertEquals(2, rows("run_worker"));

            execute("UPDATE factory_run SET status='succeeded',ended_at=now() WHERE run_id='" + run + "'");
            statuses.keep(new RunWorkerStatus("TEST-two", "DOCKER", 2, 2, Instant.EPOCH, List.of(), List.of(), false));
            assertEquals(0, rows("run_worker_hold"));
            assertEquals(1, rows("run_worker"));
        } finally {
            execute("DELETE FROM factory_run WHERE run_id='" + run + "'");
        }
    }

    /** A worker that was killed never says that it let go, so its rows stay held; they must not keep it for ever. */
    @Test
    void aSilentWorkerThatStillHeldARunGoesWhenTheRunIsClosed() throws SQLException {
        String run = "run::github:TEST-WS/TEST-REPO:TEST-silent:1";
        assertTrue(runs.queued(new QueuedRun(run, "codex", "TEST-MODEL", "main", "a".repeat(40), "TEST-branch", "TEST-bot", null), null, null));
        try {
            says(1, List.of(run));
            execute("UPDATE run_worker_hold SET seen_at=now()-interval '25 hours'");
            execute("UPDATE run_worker SET seen_at=now()-interval '25 hours'");

            statuses.keep(new RunWorkerStatus("TEST-two", "DOCKER", 2, 1, Instant.EPOCH, List.of(), List.of(), false));
            assertEquals(1, rows("run_worker_hold WHERE is_held"), "the run is open");
            assertEquals(2, rows("run_worker"));

            execute("UPDATE factory_run SET status='succeeded',ended_at=now() WHERE run_id='" + run + "'");
            statuses.keep(new RunWorkerStatus("TEST-two", "DOCKER", 2, 2, Instant.EPOCH, List.of(), List.of(), false));
            assertEquals(0, rows("run_worker_hold"));
            assertEquals(1, rows("run_worker"));
        } finally {
            execute("DELETE FROM factory_run WHERE run_id='" + run + "'");
        }
    }

    /** The queue's answer goes to every viewer. */
    @Test
    void theNameOfARuntimeIsShownOnlyInItsForm() throws SQLException {
        statuses.keep(new RunWorkerStatus("TEST-one", "KUBERNETES", 1, 1, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus("TEST-two", "TESTprivate", 1, 1, Instant.EPOCH));
        statuses.keep(new RunWorkerStatus("TEST-three", "TEST0PRIVATE", 1, 1, Instant.EPOCH));
        List<WorkerLoad> all = Stream.of("TEST-one", "TEST-two", "TEST-three").map(id -> new WorkerLoad(id, 1, List.of(), 0, 0, 0)).toList();

        try (Connection c = dataSource.getConnection()) {
            assertEquals(List.of("KUBERNETES", WorkerStatusText.NO_ARM, WorkerStatusText.NO_ARM),
                    RunWorkers.seen(c, all).stream().map(RunWorkers.Seen::arm).sorted().toList());
        }
    }

    private long rows(String table) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM " + table);
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            return rs.getLong(1);
        }
    }
}
