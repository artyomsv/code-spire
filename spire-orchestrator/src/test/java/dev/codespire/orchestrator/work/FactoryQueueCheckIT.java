package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.VerifyWait;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A check waits for a slot, its time limit counts from the send, and its slot always comes back. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryQueueCheckIT extends FactoryQueueFixture {

    @Inject WorkVerifyDeadline deadline;
    @Inject WorkItemControl control;

    @Test
    void aCheckWaitsForASlotAndItsLimitCountsFromTheSend() throws Exception {
        workerWithSlots(1);
        buildsWait(1);
        queue.pass();
        checkpoint(heldCommands.getFirst());
        UUID check = attempt(items.getFirst());
        workerWithSlots(0);
        queue.pass();
        assertEquals("pending", effect("work_verify_effect", check));
        assertTrue(verifies.isEmpty());
        // The check may take 60 s, and the deadline adds 15 minutes.
        executeWith("UPDATE work_verify_effect SET created_at=now()-interval '1 hour' WHERE attempt_id=?", check);
        assertEquals(0, deadline.expire(Instant.now()), "a waiting check never expires");

        workerWithSlots(1);
        queue.pass();
        assertEquals("sent", effect("work_verify_effect", check));
        assertEquals(1, slotsInUse());
        assertEquals(0, deadline.expire(Instant.now()));

        // A row that was sent before the clock, the limit and the end had their own columns.
        executeWith("UPDATE work_verify_effect SET sent_at=NULL,sent_limit_seconds=NULL,expires_at=NULL WHERE attempt_id=?", check);
        assertEquals(1, deadline.expire(Instant.now()));
        assertEquals(0, slotsInUse());
    }

    /** The preparation gives a check 60 s, and this item has 20 s left. */
    @Test
    void theDeadlineUsesTheLimitThatWasSent() throws Exception {
        buildsWait(1);
        queue.pass();
        RunCommand.ExecuteWorkRun build = heldCommands.getFirst();
        long cap = store.load(items.getFirst()).policy().limits().maxWallClockSeconds();
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), cap - 20));
        queue.pass();
        long sent = verifies.getFirst().timeoutSeconds();
        assertTrue(sent <= 20, "the item had less time than the check may take: " + sent);

        assertEquals(0, deadline.expire(Instant.now().plus(VerifyWait.GRACE)));
        assertEquals(1, deadline.expire(Instant.now().plus(VerifyWait.GRACE).plusSeconds(30)));
        assertEquals(0, slotsInUse());
    }

    /** Else a worker could begin a check that this side has given up, or leave one that it still waits for. */
    @Test
    void theWorkerGetsTheEndThatThisSideKeeps() throws Exception {
        buildsWait(1);
        queue.pass();
        checkpoint(heldCommands.getFirst());
        UUID check = attempt(items.getFirst());
        queue.pass();
        Instant end = verifies.getFirst().expiresAt();
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND expires_at=?", check,
                java.sql.Timestamp.from(end)));
        // The other clocks say much later, and are not asked.
        executeWith("UPDATE work_verify_effect SET sent_at=now()+interval '1 day' WHERE attempt_id=?", check);

        assertEquals(0, deadline.expire(end.minusSeconds(1)));
        assertEquals(1, deadline.expire(end));
    }

    /** The pass had no slot for these. One may be free by now, and it belongs to a row further ahead. */
    @Test
    void settlingACheckRefusesAStaleOneAndNeverSends() throws Exception {
        workerWithSlots(1);
        buildsWait(1);
        queue.pass();
        checkpoint(heldCommands.getFirst());
        UUID check = attempt(items.getFirst());
        assertEquals(0, slotsInUse());
        workerWithSlots(0);
        FactorySlots.Usage snapshot = factorySlots.usage();
        assertThrows(NoFreeSlot.class, () -> checks.dispatch(EffectDrain.turn(check)));
        assertEquals("pending", effect("work_verify_effect", check));
        workerWithSlots(1);

        checks.settle(check, snapshot);

        assertEquals("pending", effect("work_verify_effect", check));
        assertTrue(verifies.isEmpty());
        executeWith("UPDATE work_verify_effect SET generation=generation+1 WHERE attempt_id=?", check);
        checks.settle(check, snapshot);
        assertEquals("refused", effect("work_verify_effect", check));
    }

    /** Taken over by a person while its check ran, then superseded: no build is there to name, but the check held a slot. */
    @Test
    void aSilentCheckOfAnOlderGenerationGivesItsSlotBack() throws Exception {
        buildsWait(1);
        String id = items.getFirst();
        queue.pass();
        checkpoint(heldCommands.getFirst());
        UUID check = attempt(id);
        queue.pass();
        assertEquals("sent", effect("work_verify_effect", check));
        control.suspend(id, "scm", "TEST-takeover-" + UUID.randomUUID(), "900123", store.load(id).progress().execution().head());
        // Capture the old restart shape directly. Verification cannot resume through intake.
        transitions.underLock(id, (connection, history, current) -> {
            var restarted = current.readmit();
            store.appendDecision(connection, history, restarted.decision(restarted.policyRevision(), restarted.authority(),
                    restarted.policy(), "build", "awaiting_input", "TEST-restarted", "READMITTED", null,
                    restarted.progress().withExecution(null)), "TEST-restarted");
            return null;
        });
        assertEquals(2, store.load(id).generation());

        assertEquals(1, deadline.expire(Instant.now().plus(Duration.ofHours(2))));

        assertEquals("refused", effect("work_verify_effect", check));
        assertEquals(0, slotsInUse());
    }
}
