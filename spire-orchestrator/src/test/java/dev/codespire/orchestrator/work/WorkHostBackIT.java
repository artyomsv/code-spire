package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.HostReports.HOST_A;
import static dev.codespire.orchestrator.work.HostReports.HOST_B;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A host that is back after the pass counted, and before the pass ends the waits that are over (artyomsv/code-spire#680). */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = {"spire-viewer", "spire-admin"})
class WorkHostBackIT extends WorkStepsFixture {

    private static final String CHECK = "work_verify_effect";
    private static final String BUILD = "work_run_effect";

    @Inject WorkHostWait hostWait;
    @Inject WorkStarts starts;
    @Inject FactoryQueueView view;
    @Inject RunWorkerStatusConsumer statuses;

    private HostReports hosts;

    @BeforeEach
    void noWorkerYet() throws SQLException {
        executeWith("DELETE FROM run_worker");
        hosts = new HostReports(statuses, factorySlots);
    }

    /** The first step is built on host A, and its check waits. */
    private String aCheckWaits(int number) throws Exception {
        String id = building("autonomous", number, 2);
        saga.on(ready(last(), "c".repeat(40), "TEST-decision").withHeldIn(HeldIn.disk(null).at(HOST_A)));
        return id;
    }

    private String aStepWaits(int number) throws Exception {
        String id = aCheckWaits(number);
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        return id;
    }

    private String aRetryWaits(int number) throws Exception {
        String id = aCheckWaits(number);
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        assertEquals(200, retry(id).status());
        return id;
    }

    private UUID attempt(String id) {
        return store.load(id).progress().attemptId();
    }

    /** What a pass saw while host A was away, for work whose wait is over. */
    private FactoryQueueView.Found seenWhileAway(String table, String id) throws SQLException {
        hosts.takesBuilds(HOST_B);
        starts.fill();
        hostWait.pass(view.find());
        executeWith("UPDATE " + table + " SET waits_for_host_since=waits_for_host_since-interval '2 hours' WHERE attempt_id=?", attempt(id));
        FactoryQueueView.Found seen = view.find();
        assertTrue(seen.usage().isAway(SlotNeeds.of(HOST_A)), "guards the guard: the host is away in what the pass saw");
        return seen;
    }

    private void assertStillWaits(String table, String id, UUID attempt) throws SQLException {
        assertEquals(attempt, attempt(id), "the item is still at the same work");
        assertEquals(1, count("SELECT count(*) FROM " + table + " WHERE attempt_id=? AND state='pending'", attempt));
    }

    @Test
    void theCheckOfAHostThatIsBackIsNotEnded() throws Exception {
        String id = aCheckWaits(381);
        UUID check = attempt(id);
        FactoryQueueView.Found seen = seenWhileAway(CHECK, id);
        hosts.takesBuilds(HOST_A);

        hostWait.pass(seen);

        assertStillWaits(CHECK, id, check);
        verifier.dispatch(check);
        assertEquals(check, verifies.getLast().attemptId());
    }

    @Test
    void theStepOfAHostThatIsBackIsNotEnded() throws Exception {
        String id = aStepWaits(382);
        UUID step = attempt(id);
        FactoryQueueView.Found seen = seenWhileAway(BUILD, id);
        hosts.takesBuilds(HOST_A);

        hostWait.pass(seen);

        assertStillWaits(BUILD, id, step);
    }

    @Test
    void theRetryOfAHostThatIsBackKeepsItsStart() throws Exception {
        String id = aRetryWaits(383);
        UUID retry = attempt(id);
        String start = verifies.getLast().runId();
        FactoryQueueView.Found seen = seenWhileAway(BUILD, id);
        hosts.takesBuilds(HOST_A);

        hostWait.pass(seen);

        assertStillWaits(BUILD, id, retry);
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE start_run_id=? AND start_known", start));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", start));
    }

    /** No host came back: a run worker said meanwhile that the build is on the host that is there. */
    @Test
    void aPlaceThatWasCorrectedMeanwhileCounts() throws Exception {
        String id = aCheckWaits(384);
        UUID check = attempt(id);
        FactoryQueueView.Found seen = seenWhileAway(CHECK, id);
        executeWith("UPDATE factory_run SET held_host=? WHERE run_id=?", HOST_B, last().runId());

        hostWait.pass(seen);

        assertStillWaits(CHECK, id, check);
    }
}
