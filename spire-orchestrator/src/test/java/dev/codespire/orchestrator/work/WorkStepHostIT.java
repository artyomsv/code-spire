package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** On which host the build is that a next step or a retry starts from. */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = {"spire-viewer", "spire-admin"})
class WorkStepHostIT extends WorkStepsFixture {

    private static final String HOST_A = "docker:TEST-a";

    @Inject WorkStarts starts;
    @Inject WorkStepAssembly steps;
    @Inject WorkVerifyHistory verifyHistory;
    @Inject FactoryQueueRows queueRows;
    @Inject RunWorkerStatusConsumer statuses;

    @AfterEach
    void forgetTheWorkers() throws SQLException {
        executeWith("DELETE FROM run_worker");
    }

    private UUID attempt(String id) {
        return store.load(id).progress().attemptId();
    }

    private Pending row(String id) {
        return queueRows.pending().stream().filter(row -> attempt(id).equals(row.attemptId())).findFirst().orElseThrow();
    }

    private String startOf(String id) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT start_run_id FROM work_run_effect WHERE attempt_id=? AND start_known")) {
            ps.setObject(1, attempt(id));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new AssertionError("the start of " + id + " is not known");
                }
                return rs.getString(1);
            }
        }
    }

    /** The build of the current step is on the disk of host A, and its check gave its answer. */
    private RunCommand.ExecuteWorkRun checked(String head, boolean isPassed) {
        return checked(last(), head, isPassed);
    }

    private RunCommand.ExecuteWorkRun checked(RunCommand.ExecuteWorkRun build, String head, boolean isPassed) {
        saga.on(ready(build, head, "TEST-decision").withHeldIn(HeldIn.disk(null).at(HOST_A)));
        verifier.drain();
        verifyResults.apply(isPassed ? passed(verifies.getLast()) : failed(verifies.getLast()));
        return build;
    }

    private void onlyHostBTakesBuilds() throws SQLException {
        theRestIsElsewhere();
        statuses.keep(new RunWorkerStatus("TEST-b", "TEST", 1, 1, Instant.EPOCH, List.of(1), List.of(), false, "docker:TEST-b"));
    }

    @Test
    void theNextStepGoesToTheHostOfTheStepBefore() throws Exception {
        String id = building("autonomous", 281, 2);
        RunCommand.ExecuteWorkRun first = checked("c".repeat(40), true);

        starts.fill();

        assertEquals(first.runId(), startOf(id));
        assertEquals(HOST_A, row(id).needs().place());
    }

    @Test
    void aRetryGoesToTheHostOfTheBuildBefore() throws Exception {
        String id = building("autonomous", 282, 2);
        RunCommand.ExecuteWorkRun first = checked("c".repeat(40), false);
        assertEquals(200, retry(id).status());

        starts.fill();

        assertEquals(first.runId(), startOf(id));
        assertEquals(HOST_A, row(id).needs().place());
    }

    /** The row came after the pass wrote down the starts, so the row itself names no host. */
    @Test
    void theClaimAsksForTheHostItself() throws Exception {
        String id = building("autonomous", 283, 2);
        checked("c".repeat(40), true);
        assertNull(row(id).needs().place());
        onlyHostBTakesBuilds();

        assertThrows(NoRoomOnItsHost.class, () -> builds.dispatch(EffectDrain.turn(attempt(id))));
    }

    /** The row of an attempt that is not the current one of its item: its claim refuses it, on any host. */
    @Test
    void aStaleRowHasNoStart() throws Exception {
        String id = building("autonomous", 284, 2);
        RunCommand.ExecuteWorkRun first = last();
        String other = building("autonomous", 285, 2); // Before any second step waits: it sends every build that does.
        checked("e".repeat(40), true); // The other item has a start, which must not be taken for this row.
        checked(first, "c".repeat(40), true);
        UUID row = attempt(id);
        executeWith("UPDATE work_run_effect SET work_item_id=? WHERE attempt_id=?", other, row);
        try {
            starts.fill();
            assertNull(startOf(id));
            assertNotNull(startOf(other));
        } finally {
            executeWith("UPDATE work_run_effect SET work_item_id=? WHERE attempt_id=?", id, row);
        }
    }

    @Test
    void aRowThatFailsDoesNotStopTheOtherOnes() throws Exception {
        String broken = building("autonomous", 286, 2);
        RunCommand.ExecuteWorkRun ofBroken = last();
        String id = building("autonomous", 287, 2); // Before any second step waits: it sends every build that does.
        RunCommand.ExecuteWorkRun first = last();
        checked(ofBroken, "c".repeat(40), true); // Its row is the older one, so the failure comes first.
        checked(first, "e".repeat(40), true); // Not the fixture's base: a step that ends there committed nothing.
        WorkStarts failing = new WorkStarts();
        failing.dataSource = dataSource;
        failing.steps = steps;
        failing.verifyHistory = verifyHistory;
        failing.store = new WorkItemStore() {
            @Override public List<EventEnvelope> history(String item) {
                if (broken.equals(item)) {
                    throw new IllegalStateException("TEST failure");
                }
                return store.history(item);
            }
        };

        failing.fill();

        assertEquals(first.runId(), startOf(id));
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE attempt_id=? AND state='pending' AND NOT start_known",
                attempt(broken)));
    }
}
