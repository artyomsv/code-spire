package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunCharges;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/**
 * The time between the end of a build and the row of its check. The result of a build is handled in three
 * transactions, a fourth one marks it as handled, and a pass of the queue can come after each of them.
 */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryQueueHandoverIT extends FactoryQueueFixture {

    @Inject FactoryRunProjection runs;
    @Inject RunCharges charges;
    @Inject WorkItemRunBridge bridge;
    @Inject FactoryQueueView view;

    private RunCommand.ExecuteWorkRun firstOfTwoBuilds() throws Exception {
        workerWithSlots(1);
        buildsWait(2);
        queue.pass();
        assertEquals(1, heldCommands.size());
        return heldCommands.getFirst();
    }

    private static RunResult.RunWorkReady ready(RunCommand.ExecuteWorkRun build) {
        return new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9);
    }

    /** The place on the screen comes from the same counts as the pass. */
    private void theSecondBuildWaits() {
        queue.pass();
        assertEquals(1, heldCommands.size(), "no new build takes the slot of the check that comes");
        assertEquals(1, slotsInUse());
        assertTrue(view.find().shown().places().containsKey(items.getLast()), "the screen says that it waits");
    }

    @Test
    void aPassBeforeTheCheckHasItsRowSendsNoNewBuild() throws Exception {
        RunResult.RunWorkReady ready = ready(firstOfTwoBuilds());

        runs.apply(ready);
        theSecondBuildWaits();
        // The saga records the cost here. An item whose spending is unknown stops, and then no check comes.
        charges.record(ready);
        assertTrue(bridge.record(ready));
        theSecondBuildWaits();
        bridge.apply(ready.runId());
        assertEquals(0, slotsInUse(), "the row of the check is there, and the slot is free for it");

        queue.pass();

        assertEquals(1, verifies.size());
        assertEquals(1, heldCommands.size());
    }

    /** The item went on, and the mark that its result was handled is not there yet: the orchestrator died in between. */
    private void goesOnWithoutItsMark(RunResult.RunWorkReady ready) throws Exception {
        assertTrue(bridge.record(ready));
        bridge.apply(ready.runId());
        executeWith("UPDATE work_run_effect SET ready_processed=false WHERE run_id=?", ready.runId());
    }

    @Test
    void aBuildAndItsCheckNeverHoldTwoSlots() throws Exception {
        RunResult.RunWorkReady ready = ready(firstOfTwoBuilds());
        runs.apply(ready);
        charges.record(ready);
        goesOnWithoutItsMark(ready);
        assertEquals(0, slotsInUse());

        queue.pass();
        assertEquals(1, verifies.size());
        assertEquals(1, slotsInUse(), "the check alone");
        workerWithSlots(2);
        queue.pass();

        assertEquals(2, heldCommands.size(), "the second slot is free for the second build");
    }

    /** With no cost recorded the item stops for a person, so its build ends with no check. */
    @Test
    void aBuildThatEndsWithNoCheckGivesTheSlotBackWithoutItsMark() throws Exception {
        RunResult.RunWorkReady ready = ready(firstOfTwoBuilds());
        runs.apply(ready);
        goesOnWithoutItsMark(ready);
        assertEquals("run_usage_unknown", store.load(items.getFirst()).reason());

        assertEquals(0, slotsInUse());
        queue.pass();

        assertEquals(0, verifies.size());
        assertEquals(2, heldCommands.size());
    }

    /** An orchestrator that died after the first transaction, or a tracker that is away, leaves this. */
    @Test
    void aResultThatIsNeverAppliedGivesTheSlotBack() throws Exception {
        RunResult.RunWorkReady ready = ready(firstOfTwoBuilds());
        runs.apply(ready);

        executeWith("UPDATE factory_run SET work_ready_at=now()-interval '110 seconds' WHERE run_id=?", ready.runId());
        theSecondBuildWaits();
        executeWith("UPDATE factory_run SET work_ready_at=now()-interval '121 seconds' WHERE run_id=?", ready.runId());
        assertEquals(0, slotsInUse());
        assertFalse(view.find().shown().places().containsKey(items.getLast()));
        queue.pass();

        assertEquals(2, heldCommands.size());
    }

    /** The late result of a stopped item is counted for the item. No check comes, and the slot is free at once. */
    @Test
    void aStoppedItemGivesTheSlotBackWithItsResult() throws Exception {
        RunResult.RunWorkReady ready = ready(firstOfTwoBuilds());
        stop(items.getFirst());

        saga.on(ready);

        assertEquals(0, slotsInUse());
        queue.pass();
        assertEquals(0, verifies.size());
        assertEquals(2, heldCommands.size());
    }

    private void stop(String id) throws Exception {
        transitions.underLock(id, this::stopped);
    }

    private WorkItemTransitions.Outcome stopped(Connection c, List<EventEnvelope> history, WorkItemEvent item)
            throws SQLException, IOException {
        store.appendDecision(c, history, WorkItemLifecycle.state(item, "stopped", "TEST-stopped", "WORK_ITEM_REFUSED", item.gate(),
                item.progress().reserve(false)), "TEST-stop");
        return new WorkItemTransitions.Outcome(200, "TEST-stopped", item);
    }

    /** The sweep and the message handler can have the same result at the same time. */
    @Test
    void aResultOfACheckThatWasAppliedAlreadyWarnsNobody() throws Exception {
        checkpoint(firstOfTwoBuilds());
        queue.pass();
        RunVerification.RunWorkVerified result = passed(verifies.getFirst());
        verifyResults.apply(result);

        assertEquals(List.of(), warningsOf(() -> verifyResults.apply(result)));
        executeWith("UPDATE work_verify_effect SET state='refused' WHERE attempt_id=?", verifies.getFirst().attemptId());
        assertEquals(1, warningsOf(() -> verifyResults.apply(result)).size(), "one that nobody waits for is still named");
    }

    /** The deadline can answer "could not run" for a slow check, whose own answer then comes too late and is lost. */
    @Test
    void anotherResultForACheckThatWasAppliedIsNamed() throws Exception {
        checkpoint(firstOfTwoBuilds());
        queue.pass();
        RunCommand.VerifyWork check = verifies.getFirst();
        verifyResults.apply(unverified(check, "verify_could_not_run"));
        RunVerification.RunWorkVerified applied = unverified(check, "verify_could_not_run");
        assertEquals(List.of(), warningsOf(() -> verifyResults.apply(applied)));
        WorkVerification verification = applied.verification();

        for (RunVerification.RunWorkVerified other : List.of(passed(check),
                new RunVerification.RunWorkVerified("TEST-other-run", applied.work(), verification),
                new RunVerification.RunWorkVerified(applied.runId(), applied.work(), couldNotRun(verification.attemptId(), "c".repeat(40))),
                new RunVerification.RunWorkVerified(applied.runId(), applied.work(), couldNotRun(UUID.randomUUID(), verification.head())))) {
            assertEquals(1, warningsOf(() -> verifyResults.apply(other)).size(), other.toString());
        }
    }

    private static WorkVerification couldNotRun(UUID attempt, String head) {
        return new WorkVerification(attempt, head, WorkVerification.Outcome.UNVERIFIED, "verify_could_not_run", List.of());
    }

    private static List<LogRecord> warningsOf(Runnable action) {
        List<LogRecord> warnings = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= java.util.logging.Level.WARNING.intValue()) {
                    warnings.add(record);
                }
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger logger = Logger.getLogger(WorkVerifyResults.class.getName());
        logger.addHandler(handler);
        try {
            action.run();
        } finally {
            logger.removeHandler(handler);
        }
        return warnings;
    }
}
