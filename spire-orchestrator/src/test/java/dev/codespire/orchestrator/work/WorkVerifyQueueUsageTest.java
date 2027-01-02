package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@TestSecurity(user = "TEST-accept-admin", roles = "spire-admin")
class WorkVerifyQueueUsageTest extends WorkVerifyToolsFixture {

    @Inject
    ReadSnapshot snapshots;

    private class CountedSlots extends FactorySlots {
        int reads;

        @Override
        public Usage usage(Connection c) throws SQLException {
            reads++;
            return factorySlots.usage(c);
        }
    }

    /** With room on the older worker the pass skips these rows. Otherwise they stay in the order. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void waitingForABusyMakerCostsOneCountForThePass(boolean olderHasRoom) throws Exception {
        anOlderWorkerAndAMaker();
        theMakerIsFull();
        List<UUID> attempts = List.of(checkOf(built(218)), checkOf(built(219)), checkOf(built(220)));
        if (!olderHasRoom) {
            executeWith("UPDATE run_worker SET is_stopped=true WHERE worker_id='TEST-run-worker'");
        }

        CountedSlots counted = new CountedSlots();
        List<UUID> settled = new ArrayList<>();

        countedQueue(counted, olderHasRoom, settled).pass();

        assertEquals(1, counted.reads);
        assertEquals(attempts.size(), settled.size());
        assertTrue(settled.containsAll(attempts));
        assertTrue(verifies.isEmpty());
        for (UUID attempt : attempts) {
            assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'", attempt));
        }
    }

    private WorkVerifyDispatcher waitingChecks(CountedSlots counted, boolean olderHasRoom, List<UUID> settled) {
        WorkVerifyDispatcher waiting = new WorkVerifyDispatcher() {
            @Override public boolean dispatch(FactoryTurn turn) {
                throw new AssertionError("No claim expected for " + turn.attemptId());
            }

            @Override void settle(UUID attempt, FactorySlots.Usage snapshot) {
                assertEquals(olderHasRoom, snapshot.free() > 0);
                super.settle(attempt, snapshot);
                settled.add(attempt);
            }
        };
        waiting.dataSource = dataSource;
        waiting.store = store;
        waiting.results = verifyResults;
        waiting.slots = counted;
        return waiting;
    }

    private FactoryQueue countedQueue(CountedSlots counted, boolean olderHasRoom, List<UUID> settled) {
        FactoryQueue pass = new FactoryQueue();
        pass.checks = waitingChecks(counted, olderHasRoom, settled);
        pass.rows = queueRows;
        pass.topic = TestTopics.of(PARTITIONS);
        pass.view = new FactoryQueueView();
        pass.view.snapshots = snapshots;
        pass.view.slots = counted;
        pass.starts = new WorkStarts() { @Override void fill() { } };
        pass.hostWait = new WorkHostWait() { @Override void pass(FactoryQueueView.Found found) { } };
        // Exclude the independent read that refreshes the screens after the pass.
        pass.notices = new FactoryQueueNotices() {
            @Override synchronized void found(FactorySlots.Usage usage, Collection<FactoryOrder.Pending> rows) { }
            @Override synchronized void tell() { }
        };
        return pass;
    }

    @Test
    void aMakerThatArrivesAfterTheCountPreventsARefusal() throws Exception {
        workerThatSays(null);
        UUID check = checkOf(built(221));
        FactorySlots.Usage snapshot = view.find().usage();
        assertTrue(snapshot.lacksAMaker(new SlotNeeds(null, true)));
        executeWith("UPDATE run_worker SET tool_images='LOCAL'");

        checks.settle(check, snapshot);

        assertTrue(verifies.isEmpty());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'", check));
        assertTrue(verifier.dispatch(check));
        checks.settle(check, snapshot);
        assertEquals(1, verifies.size());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='sent'", check));
    }

    @Test
    void settlementUsesTheCurrentBuildHostAndCommandEvenWhenTheRowSaysNoTools() throws Exception {
        anOlderWorkerAndAMaker();
        String id = built(222);
        UUID check = checkOf(id);
        executeWith("UPDATE run_worker SET host=CASE WHEN worker_id='TEST-maker' THEN ? ELSE ? END",
                HostReports.HOST_A, HostReports.HOST_B);
        executeWith("UPDATE work_verify_effect SET needs_images=false WHERE attempt_id=?", check);
        FactorySlots.Usage snapshot = view.find().usage();
        assertFalse(snapshot.lacksAMaker(new SlotNeeds(null, true)));
        executeWith("UPDATE factory_run SET held_host=? WHERE run_id=?", HostReports.HOST_B, heldCommands.getLast().runId());

        checks.settle(check, snapshot);

        assertUnavailable(id);
        assertTrue(verifies.isEmpty());
    }

    /** The column is for the order and the line on the screen. The claim reads the command. */
    @Test
    void aWrongColumnDoesNotSendACheckToAnOlderWorker() throws Exception {
        anOlderWorkerAndAMaker();
        theMakerIsFull();
        String id = built(213);
        executeWith("UPDATE work_verify_effect SET needs_images=false WHERE attempt_id=?", checkOf(id));

        assertThrows(NoRoomOnItsHost.class, () -> verifier.dispatch(checkOf(id)));

        assertEquals(List.of(), verifies);
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'", checkOf(id)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aClaimChecksTheLastSlotAndTheOrderAgain(boolean slotTaken) throws Exception {
        workerThatSays("LOCAL");
        UUID first = checkOf(built(223));
        UUID second = checkOf(built(224));
        workerWithSlots(1);
        executeWith("UPDATE run_worker SET tool_images='LOCAL'");
        FactoryQueueView.Found found = view.find();
        assertEquals(1, found.usage().free(new SlotNeeds(null, true)));

        FactoryOrder order = new FactoryOrder(found.pending(), found.usage().byRepository(), found.usage().now());
        FactoryOrder.Pending picked = order.next().orElseThrow();
        UUID other = picked.attemptId().equals(first) ? second : first;
        FactoryTurn turn = new FactoryTurn(picked.attemptId(), now -> order.isStillFirst(picked, now),
                () -> new KnownPartitions(PARTITIONS), picked.needs());

        if (slotTaken) {
            assertTrue(verifier.dispatch(other));
        } else {
            executeWith("UPDATE work_verify_effect SET created_at=now()-interval '1 hour' WHERE attempt_id=?", other);
        }
        assertThrows(NoFreeSlot.class, () -> checks.dispatch(turn));

        assertEquals(slotTaken ? 1 : 0, verifies.size());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'", picked.attemptId()));
    }
}
