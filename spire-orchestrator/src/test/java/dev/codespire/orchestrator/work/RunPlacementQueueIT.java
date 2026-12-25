package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunTarget;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The worker of a run that does not wait, chosen while another choice is under way on a second connection. */
@QuarkusTest
class RunPlacementQueueIT extends FactoryQueueFixture {

    private static final String LOCK = "SELECT pg_advisory_xact_lock(hashtextextended('factory-queue', 0))";

    @Inject FactoryRunProjection runs;
    @Inject RunPlacement placement;

    @BeforeEach
    void twoFreeWorkers() throws Exception {
        executeWith("DELETE FROM run_worker");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions) VALUES"
                + " ('TEST-a','DOCKER',1,1,now(),'{0}'),('TEST-b','DOCKER',1,1,now(),'{1}')");
    }

    /** The runs belong to no work item, so the shared clean-up does not know them. */
    @Override
    @AfterEach
    void cleanWork() throws Exception {
        try {
            executeWith("DELETE FROM factory_run WHERE repository_id=?", repository);
        } finally {
            super.cleanWork();
        }
    }

    private String queuedRun() {
        String runId = "run::github:TEST-WS/TEST-REPO:TEST-placement-" + UUID.randomUUID() + ":1";
        assertTrue(runs.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-MODEL", "main", "a".repeat(40),
                "TEST-branch", "TEST-bot", null), null, repository));
        return runId;
    }

    /** With no lock it would count before the other choice is visible, and take the same worker. */
    @Test
    void itSeesWhereTheChoiceUnderWayWent() throws Exception {
        String first = queuedRun();
        String second = queuedRun();
        RunPlacement patient = new RunPlacement();
        patient.dataSource = dataSource;
        patient.slots = factorySlots;
        patient.topic = TestTopics.of(PARTITIONS);
        patient.tries = 1000;
        try (Connection other = dataSource.getConnection(); ExecutorService person = Executors.newSingleThreadExecutor()) {
            other.setAutoCommit(false);
            try {
                chooseOn(other, first);
                Future<RunTarget> placed = person.submit(() -> patient.place(second));
                assertThrows(TimeoutException.class, () -> placed.get(1, TimeUnit.SECONDS), "it chose beside the other one");
                other.commit();

                assertEquals(new RunTarget("TEST-b", 1), placed.get(20, TimeUnit.SECONDS));
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        assertEquals(1, sentTo("TEST-b", second), "it is stored before the run is sent");
    }

    private static void chooseOn(Connection other, String run) throws SQLException {
        try (PreparedStatement lock = other.prepareStatement(LOCK);
             PreparedStatement chosen = other.prepareStatement(
                     "UPDATE factory_run SET dispatched_to='TEST-a',dispatched_partition=0 WHERE run_id=?")) {
            lock.execute();
            chosen.setString(1, run);
            chosen.executeUpdate();
        }
    }

    @Test
    void aLockThatStaysTakenDoesNotStopTheRun() throws Exception {
        String run = queuedRun();
        try (Connection other = dataSource.getConnection(); ExecutorService person = Executors.newSingleThreadExecutor()) {
            other.setAutoCommit(false);
            try (PreparedStatement lock = other.prepareStatement(LOCK)) {
                lock.execute();

                assertEquals(new RunTarget("TEST-a", 0), person.submit(() -> placement.place(run)).get(20, TimeUnit.SECONDS));
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        assertEquals(1, sentTo("TEST-a", run));
    }

    /** The broker may take its time, and every claim waits for this lock. */
    @Test
    void theBrokerIsAskedBeforeTheLockIsTaken() throws Exception {
        String run = queuedRun();
        List<Boolean> wasFree = new ArrayList<>();
        QuarkusMock.installMockForType(TestTopics.asked(() -> wasFree.add(isTheQueueFree()), new KnownPartitions(PARTITIONS)), WorkTopic.class);

        placement.place(run);

        assertEquals(List.of(true), wasFree);
    }

    /** With no worker named: nobody knows who reads the partition that the key falls on. */
    @Test
    void withNoAnswerOfTheBrokerNoWorkerIsStored() throws Exception {
        String run = queuedRun();
        QuarkusMock.installMockForType(TestTopics.of(KnownPartitions.UNKNOWN), WorkTopic.class);

        assertEquals(RunTarget.BY_KEY, placement.place(run));

        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND dispatched_to IS NULL AND dispatched_partition IS NULL", run));
    }

    private boolean isTheQueueFree() {
        try {
            return count("SELECT CASE WHEN pg_try_advisory_xact_lock(hashtextextended('factory-queue', 0)) THEN 1 ELSE 0 END") == 1;
        } catch (SQLException failure) {
            throw new AssertionError(failure);
        }
    }

    private long sentTo(String worker, String run) throws SQLException {
        return count("SELECT count(*) FROM factory_run WHERE run_id=? AND dispatched_to=? AND dispatched_partition=?", run, worker,
                "TEST-a".equals(worker) ? 0 : 1);
    }
}
