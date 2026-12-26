package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.attention.AttentionQueries;
import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.pipeline.BrokerAckFailure;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Builds wait in the database until a run worker has a free slot, on the real tables and claims. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryQueueGateIT extends FactoryQueueFixture {

    private static final int PAST_THE_LIMIT_MINUTES = 91;

    @Inject FactoryRunProjection runs;
    @Inject AttentionQueries attention;
    @Inject FactoryQueueView view;
    @Inject FactoryQueueAttentionRows attentionRows;

    /** The rows with this code in the whole bell, as the dashboard gets it. */
    private List<AttentionView> bell(String code) {
        return attention.collect().stream().filter(row -> code.equals(row.code())).toList();
    }

    @Test
    void onlyAsManyAsTheSlotsAreSentAndEachEndSendsTheNext() throws Exception {
        workerWithSlots(2);
        buildsWait(5);

        queue.pass();
        assertEquals(2, heldCommands.size());
        queue.pass();
        assertEquals(2, heldCommands.size(), "both slots are taken");

        saga.on(new RunResult.RunFailed(heldCommands.getFirst().runId(), "AGENT_FAILED", "TEST-failure", false, Map.of("INPUT", 1L), List.of()));
        queue.pass();
        assertEquals(3, heldCommands.size(), "a failed build gives its slot back");

        // The second build waits for its delivery now: it holds no slot, and its check goes before the next new build.
        checkpoint(heldCommands.get(1));
        queue.pass();
        assertEquals(1, verifies.size());
        assertEquals(3, heldCommands.size(), "the check holds the slot");

        verifyResults.apply(passed(verifies.getFirst()));
        queue.pass();
        assertEquals(4, heldCommands.size(), "an answered check gives its slot back");
    }

    @Test
    void twoOrchestratorsAtOnceDoNotPassTheCapacity() throws Exception {
        workerWithSlots(2);
        buildsWait(5);
        CyclicBarrier together = new CyclicBarrier(2);
        try (ExecutorService orchestrators = Executors.newFixedThreadPool(2)) {
            List<Future<?>> passes = new ArrayList<>();
            for (int n = 0; n < 2; n++) {
                passes.add(orchestrators.submit(() -> passWith(together)));
            }
            for (Future<?> pass : passes) {
                pass.get(60, TimeUnit.SECONDS);
            }
        }
        queue.pass();

        assertEquals(2, runsOfTheTest());
    }

    /** The value is unused; with one, the call may throw what the barrier throws. */
    private Void passWith(CyclicBarrier other) throws Exception {
        other.await(20, TimeUnit.SECONDS);
        queue.pass();
        return null;
    }

    /** Another orchestrator is inside its claim: this one ends without waiting, and the row is still in the queue. */
    @Test
    void aClaimNeverWaitsForAnotherOne() throws Exception {
        workerWithSlots(1);
        buildsWait(1);
        UUID attempt = attempt(items.getFirst());
        try (Connection other = dataSource.getConnection(); ExecutorService orchestrator = Executors.newSingleThreadExecutor()) {
            other.setAutoCommit(false);
            try (PreparedStatement lock = other.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended('factory-queue', 0))")) {
                lock.execute();
                Future<Boolean> claim = orchestrator.submit(() -> builds.dispatch(EffectDrain.turn(attempt)));
                ExecutionException ended = assertThrows(ExecutionException.class, () -> claim.get(20, TimeUnit.SECONDS));
                assertInstanceOf(NoFreeSlot.class, ended.getCause());
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        assertEquals("pending", effect("work_run_effect", attempt));

        assertTrue(builds.dispatch(EffectDrain.turn(attempt)));
    }

    /** Another orchestrator sent work after this pass read its counts, so the free slot belongs to another repository. */
    @Test
    void aRowThatIsNoLongerTheFirstTakesNoSlot() throws Exception {
        workerWithSlots(2);
        buildsWait(2);
        assertTrue(builds.dispatch(EffectDrain.turn(attempt(items.getFirst()))));
        UUID second = attempt(items.getLast());
        List<Integer> counted = new ArrayList<>();

        assertThrows(NoFreeSlot.class, () -> builds.dispatch(new FactoryTurn(second, now -> {
            counted.add(now.usage().byRepository().get(repository));
            return false;
        }, () -> KnownPartitions.UNKNOWN)));

        assertEquals(List.of(1), counted, "the claim counts what the other one took");
        assertEquals("pending", effect("work_run_effect", second));
        assertEquals(1, slotsInUse());
    }

    /** The pass looked before the first build had ended. Its check waits by the time the claim of the second build looks. */
    @Test
    void aNewBuildThatWasPickedBeforeTheCheckCameTakesNoSlot() throws Exception {
        workerWithSlots(1);
        buildsWait(2);
        assertTrue(builds.dispatch(EffectDrain.turn(attempt(items.getFirst()))));
        FactoryQueueView.Found old = view.find();
        FactoryOrder order = new FactoryOrder(old.pending(), old.usage().byRepository(), old.usage().now());
        FactoryOrder.Pending second = old.pending().stream().filter(row -> row.workItemId().equals(items.getLast())).findFirst()
                .orElseThrow(() -> new AssertionError("The second build does not wait in the queue"));
        for (FactoryOrder.Pending next = nextOf(order); !next.equals(second);) {
            next = nextOf(order);
        }

        checkpoint(heldCommands.getFirst());

        assertEquals(0, slotsInUse());
        assertThrows(NoFreeSlot.class, () -> builds.dispatch(new FactoryTurn(second.attemptId(),
                now -> order.isStillFirst(second, now), () -> KnownPartitions.UNKNOWN)));
        assertEquals(1, heldCommands.size());
    }

    private static FactoryOrder.Pending nextOf(FactoryOrder order) {
        return order.next().orElseThrow(() -> new AssertionError("The order ended before it gave the second build"));
    }

    @Test
    void withNoWorkerEverSeenEverythingIsSent() throws Exception {
        executeWith("DELETE FROM run_worker");
        buildsWait(3);

        queue.pass();

        assertEquals(3, heldCommands.size());
        assertTrue(bell(FactoryQueueAttentionRows.NO_WORKER_CODE).isEmpty());
    }

    @Test
    void aSilentWorkerHasNoSlotsAndTheBellSaysThatWorkWaits() throws Exception {
        workerWithSlots(3);
        executeWith("UPDATE run_worker SET seen_at=now()-interval '89 seconds'");
        assertFalse(factorySlots.usage().hasNoWorker());
        executeWith("UPDATE run_worker SET seen_at=now()-interval '91 seconds'");
        assertTrue(bell(FactoryQueueAttentionRows.NO_WORKER_CODE).isEmpty(), "nothing waits, so nothing is blocked");
        buildsWait(1);

        queue.pass();

        assertEquals(0, heldCommands.size());
        assertEquals("pending", effect("work_run_effect", attempt(items.getFirst())));
        AttentionView row = bell(FactoryQueueAttentionRows.NO_WORKER_CODE).getFirst();
        assertEquals(AttentionView.Severity.BLOCKING, row.severity());
        assertFalse(row.message().matches(".*\\d.*"), "no count and no time: " + row.message());
    }

    @Test
    void workersWithoutABuildLaneLeaveTheWorkInTheQueue() throws Exception {
        workerWithSlots(0);
        executeWith("UPDATE run_worker SET build_slots=0");
        buildsWait(1);

        queue.pass();

        assertEquals(0, heldCommands.size());
        assertEquals(1, bell(FactoryQueueAttentionRows.NO_WORKER_CODE).size());
    }

    @Test
    void aWaitingRowAsksNeitherTheTrackerNorTheForge() throws Exception {
        workerWithSlots(0);
        buildsWait(2);
        forge.resetRequests();

        queue.pass();

        assertEquals(0, forge.getAllServeEvents().size());
        workerWithSlots(1);
        queue.pass();
        assertFalse(forge.getAllServeEvents().isEmpty(), "the count above can see a request");
    }

    @Test
    void aStaleRowIsRefusedWithNoSlotFree() throws Exception {
        workerWithSlots(0);
        buildsWait(1);
        UUID attempt = attempt(items.getFirst());
        executeWith("UPDATE work_run_effect SET generation=generation+1 WHERE attempt_id=?", attempt);

        assertFalse(builds.dispatch(EffectDrain.turn(attempt)));

        assertEquals("refused", effect("work_run_effect", attempt));
    }

    @Test
    void anUnconfirmedSendHoldsItsSlotUntilTheLimit() throws Exception {
        workerWithSlots(1);
        buildsWait(2);
        brokerFailure = BrokerAckFailure.notAcknowledged("TEST-lost-ack", null);
        queue.pass();
        brokerFailure = null;
        queue.pass();
        assertEquals(1, runsOfTheTest());

        backdateRuns();
        queue.pass();

        assertEquals(2, runsOfTheTest());
        assertTrue(bell(FactoryQueueAttentionRows.LIMIT_CODE).stream().noneMatch(this::isOfTheTest),
                "an unconfirmed send has its own row already");
    }

    @Test
    void aSendThatTheBrokerRefusedHoldsNoSlot() throws Exception {
        workerWithSlots(1);
        buildsWait(1);
        brokerFailure = BrokerAckFailure.rejected("TEST-never-sent", new org.apache.kafka.common.errors.SerializationException("TEST-invalid"));

        assertFalse(builds.dispatch(EffectDrain.turn(attempt(items.getFirst()))));

        assertEquals(0, slotsInUse());
        assertEquals("pending", effect("work_run_effect", attempt(items.getFirst())));
    }

    /** An orchestrator that died between the claim and the send leaves this: nobody ever ends the run. */
    @Test
    void aRunLeftQueuedGivesItsSlotBackAndRingsTheBell() throws Exception {
        workerWithSlots(1);
        buildsWait(2);
        queue.pass();
        executeWith("UPDATE work_run_effect SET state='uncertain' WHERE work_item_id=? AND state='sent'", items.getFirst());
        String left = heldCommands.getFirst().runId();
        assertEquals("queued", runs.find(left).orElseThrow().status());
        assertTrue(bell(FactoryQueueAttentionRows.LIMIT_CODE).stream().noneMatch(this::isOfTheTest));

        backdateRuns();
        queue.pass();

        assertEquals(2, runsOfTheTest());
        AttentionView row = bell(FactoryQueueAttentionRows.LIMIT_CODE).stream().filter(this::isOfTheTest).findFirst().orElseThrow();
        assertEquals(left, row.subject());
        attentionRows.dismiss(left);
        assertTrue(bell(FactoryQueueAttentionRows.LIMIT_CODE).stream().noneMatch(this::isOfTheTest));
    }

    private boolean isOfTheTest(AttentionView row) {
        return heldCommands.stream().anyMatch(command -> command.runId().equals(row.subject()));
    }

    private void backdateRuns() throws SQLException {
        executeWith("UPDATE factory_run SET started_at=now()-make_interval(mins=>?) WHERE repository_id=?", PAST_THE_LIMIT_MINUTES, repository);
    }
}
