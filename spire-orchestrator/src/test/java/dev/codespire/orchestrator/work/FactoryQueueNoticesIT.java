package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The notices that the passes send through the database, as the change feed gets them. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryQueueNoticesIT extends FactoryQueueFixture {

    private static final Duration QUIET = Duration.ofMillis(300);

    /** How often one pass says that every screen must read again. The triggers' own notices name an item. */
    private long toldBy(NoticeTap tap) throws SQLException {
        tap.drain(QUIET);
        queue.pass();
        return tap.drain(QUIET).stream().filter("*"::equals).count();
    }

    @Test
    void aSendIsToldOnceAndAPassThatChangesNothingIsNot() throws Exception {
        workerWithSlots(1);
        queue.pass();
        buildsWait(2);
        try (NoticeTap tap = NoticeTap.listen()) {
            assertEquals(1, toldBy(tap));
            executeWith("UPDATE run_worker SET seen_at=now()");
            assertEquals(0, toldBy(tap), "the worker reported again and nothing else happened");
        }
    }

    @Test
    void theEndOfARunIsToldWithNothingWaiting() throws Exception {
        workerWithSlots(1);
        buildsWait(1);
        queue.pass();
        saga.on(new RunResult.RunFailed(heldCommands.getFirst().runId(), "AGENT_FAILED", "TEST-failure", false, Map.of("INPUT", 1L), List.of()));
        assertEquals(0, queueRows.pending().size());

        try (NoticeTap tap = NoticeTap.listen()) {
            assertEquals(1, toldBy(tap));
            assertEquals(0, toldBy(tap));
        }
    }

    /** Nothing is written when a worker goes silent. */
    @Test
    void aWorkerThatGoesSilentIsTold() throws Exception {
        workerWithSlots(1);
        queue.pass();
        try (NoticeTap tap = NoticeTap.listen()) {
            executeWith("UPDATE run_worker SET seen_at=now()-interval '60 seconds'");
            assertEquals(0, toldBy(tap));
            executeWith("UPDATE run_worker SET seen_at=now()-interval '91 seconds'");
            assertEquals(1, toldBy(tap));
        }
    }

    @Test
    void withNoWorkerKnownASendIsNotTold() throws Exception {
        executeWith("DELETE FROM run_worker");
        queue.pass();
        buildsWait(1);
        try (NoticeTap tap = NoticeTap.listen()) {
            assertEquals(0, toldBy(tap));
        }
        assertEquals(1, heldCommands.size());
    }
}
