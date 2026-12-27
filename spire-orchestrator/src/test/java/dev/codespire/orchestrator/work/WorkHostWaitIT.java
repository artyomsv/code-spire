package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.HostReports.HOST_A;
import static dev.codespire.orchestrator.work.HostReports.HOST_B;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.pipeline.BrokerAckFailure;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Work whose build is on host A while host A takes no work (artyomsv/code-spire#680). The limit is the default, 60 minutes. */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = {"spire-viewer", "spire-admin"})
class WorkHostWaitIT extends WorkStepsFixture {

    private static final String HEAD = "c".repeat(40);
    private static final String CHECK = "work_verify_effect";
    private static final String BUILD = "work_run_effect";

    @Inject WorkHostWait hostWait;
    @Inject WorkStarts starts;
    @Inject FactoryQueueView view;
    @Inject RunWorkerStatusConsumer statuses;
    @Inject FactoryQueueAttentionRows attention;

    private HostReports hosts;

    @BeforeEach
    void noWorkerYet() throws SQLException {
        executeWith("DELETE FROM run_worker");
        hosts = new HostReports(statuses, factorySlots);
    }

    /** The first step is built on host A. Its check waits. */
    private String aCheckWaits(int number) throws Exception {
        String id = building("autonomous", number, 2);
        saga.on(ready(last(), HEAD, "TEST-decision").withHeldIn(HeldIn.disk(null).at(HOST_A)));
        return id;
    }

    /** The second step waits. It must start from the first one. */
    private String aStepWaits(int number) throws Exception {
        String id = aCheckWaits(number);
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        return id;
    }

    /** The first step did not pass, and its retry waits. It can start from the base. */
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

    /** What a pass does beside the sending. */
    private void pass() {
        starts.fill();
        hostWait.pass(view.find());
    }

    private void twoHoursLater(String table, String id) throws SQLException {
        executeWith("UPDATE " + table + " SET waits_for_host_since=waits_for_host_since-interval '2 hours' WHERE attempt_id=?", attempt(id));
    }

    private boolean isWaiting(String table, String id) throws SQLException {
        return 1 == count("SELECT count(*) FROM " + table + " WHERE attempt_id=? AND state='pending'"
                + " AND waits_for_host_since>now()-interval '1 minute'", attempt(id));
    }

    private boolean isPendingWithoutAWait(String table, String id) throws SQLException {
        return 1 == count("SELECT count(*) FROM " + table + " WHERE attempt_id=? AND state='pending' AND waits_for_host_since IS NULL",
                attempt(id));
    }

    private boolean isInTheBell() throws SQLException {
        List<AttentionView> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            attention.collect(c, rows);
        }
        return rows.stream().anyMatch(row -> "FACTORY_HOST_AWAY".equals(row.code()));
    }

    private void assertAsksAPerson(String id, String why) {
        WorkItemEvent item = store.load(id);
        assertState(item, "verify", "waiting_approval", "verify_unverified");
        assertEquals(why, item.progress().execution().verification().reason());
    }

    @Test
    void aCheckWaitsWhileItsHostIsAwayAndRunsWhenItIsBack() throws Exception {
        String id = aCheckWaits(351);
        UUID check = attempt(id);
        hosts.takesBuilds(HOST_B);

        pass();
        assertTrue(isWaiting(CHECK, id));
        assertTrue(isInTheBell());
        assertEquals("held_on_another_host", view.find().shown().places().get(id).reason());

        hosts.takesBuilds(HOST_A);
        pass();
        assertTrue(isPendingWithoutAWait(CHECK, id));
        assertFalse(isInTheBell());
        verifier.drain();
        assertEquals(check, verifies.getLast().attemptId());
    }

    @Test
    void aCheckEndsAsCouldNotRunAfterTheLimit() throws Exception {
        String id = aCheckWaits(352);
        int sent = verifies.size();
        int builds = heldCommands.size();
        hosts.takesBuilds(HOST_B);
        pass();
        twoHoursLater(CHECK, id);

        pass();

        assertAsksAPerson(id, "verify_could_not_run");
        assertFalse(isInTheBell());
        pass();
        verifier.drain();
        dispatcher.drain();
        assertEquals(sent, verifies.size(), "nothing starts again by itself");
        assertEquals(builds, heldCommands.size());
    }

    /** The host may be back later, so the step before does not count as lost. */
    @Test
    void aLaterStepAsksAPersonAndARetryWaitsForTheHostAgain() throws Exception {
        String id = aStepWaits(353);
        UUID step = attempt(id);
        int builds = heldCommands.size();
        hosts.takesBuilds(HOST_B);
        pass();
        assertTrue(isWaiting(BUILD, id));
        assertTrue(isInTheBell());
        twoHoursLater(BUILD, id);

        pass();

        assertAsksAPerson(id, "step_run_failed");
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE attempt_id=? AND state='refused' AND reason='host_away'", step));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        assertFalse(isInTheBell());

        assertEquals(200, retry(id).status());
        pass();
        assertTrue(isWaiting(BUILD, id));
        assertEquals(builds, heldCommands.size());
        hosts.takesBuilds(HOST_A);
        dispatcher.drain();
        assertTrue(last().checkpointRequired());
        assertEquals(verifies.getLast().runId(), last().execution().startFromRunId());
    }

    /** The policy changed while the step waited. There is no gate to ask at, and the item must not stay at work for ever. */
    @Test
    void aLaterStepWithVerifySwitchedOffEndsItsItem() throws Exception {
        String id = aStepWaits(360);
        saveCeiling("suggest");
        WorkSourceRegistry.Source seen = sources.get(source).orElseThrow();
        store.reconcile(seen, policies.get(repository).revision(),
                WorkEvidence.collect(() -> sources.client(seen), store.load(id).issue(), null), "TEST-verify-off");
        assertState(store.load(id), "build", "active", "phase_started");
        hosts.takesBuilds(HOST_B);
        pass();
        twoHoursLater(BUILD, id);
        pass();

        assertState(store.load(id), "build", "failed", "phase_failed");
    }

    /** It was sent while the host was there, and an administrator says that it never ran. The old wait ended with that. */
    @Test
    void aBuildThatNeverRanStartsANewWait() throws Exception {
        String id = aRetryWaits(368);
        hosts.takesBuilds(HOST_A);
        brokerFailure = BrokerAckFailure.notAcknowledged("TEST-lost-ack", null);
        dispatcher.drain();
        brokerFailure = null;
        executeWith("UPDATE work_run_effect SET waits_for_host_since=now()-interval '2 hours',given_back_at=now()-interval '2 hours'"
                + " WHERE attempt_id=? AND state='uncertain'", attempt(id));
        executeWith("UPDATE factory_run SET status='failed',failure_cause='DISPATCH_FAILED',ended_at=now() WHERE run_id=?", last().runId());
        hosts.stops(HOST_A);
        hosts.takesBuilds(HOST_B);
        queueRows.rearmNeverRan();
        pass();

        assertTrue(isWaiting(BUILD, id));
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE attempt_id=? AND given_back_at IS NULL", attempt(id)));
    }

    /** The orchestrator stopped after it refused the build and before the item was told. */
    @Test
    void aStepWhoseItemWasNotToldIsToldByTheNextPass() throws Exception {
        String id = aStepWaits(354);
        executeWith("UPDATE work_run_effect SET state='refused',reason='host_away' WHERE attempt_id=?", attempt(id));

        pass();

        assertAsksAPerson(id, "step_run_failed");
    }

    @Test
    void aRetryStartsFromTheBaseWithTheNoteAndTheOldBuildIsReleased() throws Exception {
        String id = aRetryWaits(355);
        String old = last().runId();
        hosts.takesBuilds(HOST_B);
        pass();
        assertTrue(isWaiting(BUILD, id));
        twoHoursLater(BUILD, id);

        pass();
        assertState(store.load(id), "build", "active", "phase_started");
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", old), "else its disk stays until the item ends");
        pass();
        assertTrue(isPendingWithoutAWait(BUILD, id), "it does not wait for that host again");
        dispatcher.drain();

        assertFalse(old.equals(last().runId()));
        assertNull(last().execution().startFromRunId());
        assertFalse(last().checkpointRequired());
        assertTrue(last().execution().prompt().contains("Its commits could not be read, so this build starts again from the base."));
    }

    /** It stood in the line for three hours, and the host was there. That time is not the host's. */
    @Test
    void aLongLineBeforeTheAbsenceDoesNotCount() throws Exception {
        String id = aCheckWaits(356);
        executeWith("UPDATE work_verify_effect SET created_at=now()-interval '3 hours' WHERE attempt_id=?", attempt(id));
        hosts.takesBuilds(HOST_B);

        pass();

        assertTrue(isWaiting(CHECK, id));
    }

    @Test
    void aHostThatComesBackStartsTheClockAgain() throws Exception {
        String id = aCheckWaits(357);
        hosts.takesBuilds(HOST_B);
        pass();
        twoHoursLater(CHECK, id);
        hosts.takesBuilds(HOST_A);
        pass();
        assertTrue(isPendingWithoutAWait(CHECK, id));

        hosts.stops(HOST_A);
        pass();

        assertTrue(isWaiting(CHECK, id));
    }

    @Test
    void aHostWithItsLaneOffCountsAsAway() throws Exception {
        String id = aCheckWaits(358);
        hosts.takesNoBuilds(HOST_A);
        hosts.takesBuilds(HOST_B);

        pass();

        assertTrue(isWaiting(CHECK, id));
    }

    /** One builder that is off for a night must not end its own work, whatever a worker for reviews reports. */
    @Test
    void withNobodyWhoTakesBuildsNothingEnds() throws Exception {
        String id = aCheckWaits(359);
        pass();
        assertTrue(isPendingWithoutAWait(CHECK, id), "no worker ever reported");

        hosts.stops(HOST_A);
        hosts.takesNoBuilds(HOST_B);
        pass();
        assertTrue(isPendingWithoutAWait(CHECK, id), "only a worker for reviews");
    }
}
