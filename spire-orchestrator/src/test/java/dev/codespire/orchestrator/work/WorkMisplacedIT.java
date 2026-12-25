package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Work that a run worker gave back, because the build that it needs is on another host (artyomsv/code-spire#680). */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = {"spire-viewer", "spire-admin"})
class WorkMisplacedIT extends WorkStepsFixture {

    private static final String HOST_A = "docker:TEST-a";
    private static final String HEAD = "c".repeat(40);
    private static final String CHECK = "work_verify_effect";
    private static final String BUILD = "work_run_effect";

    @Inject WorkItemControl control;

    private String text(String sql, Object key) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "no row for " + key);
                return rs.getString(1);
            }
        }
    }

    private String effect(String table, String column, UUID attempt) throws SQLException {
        return text("SELECT " + column + "::text FROM " + table + " WHERE attempt_id=?", attempt);
    }

    private String run(String column, String runId) throws SQLException {
        return text("SELECT " + column + "::text FROM factory_run WHERE run_id=?", runId);
    }

    /** The first step is built, by a worker that did not say its host, and its check is sent. */
    private RunCommand.VerifyWork sentCheck(int number) throws Exception {
        building("autonomous", number, 2);
        saga.on(ready(last(), HEAD, "TEST-decision"));
        verifier.drain();
        RunCommand.VerifyWork check = verifies.getLast();
        assertEquals("sent", effect(CHECK, "state", check.attemptId()));
        return check;
    }

    private static RunWorkHeldElsewhere answerTo(RunCommand.VerifyWork check, String place) {
        return new RunWorkHeldElsewhere(check.runId(), check.attemptId(), check.runId(), place);
    }

    /** The second step is sent. It starts from the first one, which is on the disk of host A. */
    private RunCommand.ExecuteWorkRun sentStep(int number) throws Exception {
        building("autonomous", number, 2);
        saga.on(ready(last(), HEAD, "TEST-decision").withHeldIn(HeldIn.disk(null).at("docker:TEST-b")));
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        dispatcher.drain();
        RunCommand.ExecuteWorkRun step = last();
        assertNotNull(step.execution().startFromRunId());
        assertEquals("sent", effect(BUILD, "state", attemptOf(step)));
        assertEquals("queued", run("status", step.runId()));
        return step;
    }

    private static UUID attemptOf(RunCommand.ExecuteWorkRun build) {
        return build.work().buildAttemptId();
    }

    private static RunWorkHeldElsewhere answerTo(RunCommand.ExecuteWorkRun step) {
        return new RunWorkHeldElsewhere(step.runId(), attemptOf(step), step.execution().startFromRunId(), HOST_A);
    }

    @Test
    void aCheckWaitsAgainWithItsOldAge() throws Exception {
        RunCommand.VerifyWork check = sentCheck(331);
        UUID attempt = check.attemptId();
        executeWith("UPDATE work_verify_effect SET created_at=now()-interval '1 hour',sent_at=now()-interval '1 hour',"
                + "expires_at=now()-interval '1 minute' WHERE attempt_id=?", attempt);
        String made = effect(CHECK, "created_at", attempt);
        int sent = verifies.size();

        saga.on(answerTo(check, HOST_A));

        assertEquals("pending", effect(CHECK, "state", attempt));
        for (String column : new String[] {"reason", "sent_at", "sent_limit_seconds", "expires_at", "dispatched_to", "dispatched_partition"}) {
            assertNull(effect(CHECK, column, attempt), column);
        }
        assertEquals(made, effect(CHECK, "created_at", attempt), "it keeps its turn");

        verifier.drain();
        assertEquals(sent + 1, verifies.size());
        assertEquals(attempt, verifies.getLast().attemptId());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND expires_at>now()", attempt));
    }

    @Test
    void aBuildIsSentAgainWithTheSameRunId() throws Exception {
        RunCommand.ExecuteWorkRun step = sentStep(332);
        int sent = heldCommands.size();

        saga.on(answerTo(step));

        assertEquals("pending", effect(BUILD, "state", attemptOf(step)));
        assertEquals("DISPATCH_FAILED", run("failure_cause", step.runId()));
        assertEquals(WorkMisplaced.DETAIL, run("failure_detail", step.runId()));
        assertEquals(HOST_A, run("held_host", step.execution().startFromRunId()));

        dispatcher.drain();
        assertEquals(sent + 1, heldCommands.size());
        assertEquals(step.runId(), last().runId());
        assertEquals(step.execution().startFromRunId(), last().execution().startFromRunId());
        assertEquals("queued", run("status", step.runId()));
        assertNull(run("failure_cause", step.runId()));
    }

    /** The broker had not answered yet when the run worker gave it back. */
    @Test
    void workWhoseSendIsNotAnsweredYetGoesBackToo() throws Exception {
        RunCommand.ExecuteWorkRun step = sentStep(333);
        executeWith("UPDATE work_run_effect SET state='uncertain' WHERE attempt_id=?", attemptOf(step));
        executeWith("UPDATE factory_run SET status='dispatch_uncertain' WHERE run_id=?", step.runId());

        saga.on(answerTo(step));

        assertEquals("pending", effect(BUILD, "state", attemptOf(step)));
        assertEquals("failed", run("status", step.runId()));
    }

    @Test
    void anOldRowLearnsItsPlace() throws Exception {
        RunCommand.VerifyWork check = sentCheck(334);
        assertNull(run("held_host", check.runId()));

        saga.on(answerTo(check, HOST_A));

        assertEquals(HOST_A, run("held_host", check.runId()));
    }

    /** The same answer came twice, and the right host has the work since. */
    @Test
    void aSecondMessageDoesNotTouchARunningBuild() throws Exception {
        RunCommand.ExecuteWorkRun step = sentStep(335);
        saga.on(answerTo(step));
        dispatcher.drain();
        saga.on(new RunResult.RunStarted(step.runId(), "TEST-unit"));
        int sent = heldCommands.size();

        saga.on(answerTo(step));

        assertEquals("running", run("status", step.runId()));
        assertEquals("sent", effect(BUILD, "state", attemptOf(step)));
        dispatcher.drain();
        assertEquals(sent, heldCommands.size());
    }

    /** A person took the item over while the check was on its way. */
    @Test
    void aStoppedItemIsNotSentAgain() throws Exception {
        RunCommand.VerifyWork check = sentCheck(336);
        control.suspend(check.work().workItemId(), "scm", "TEST-takeover-" + UUID.randomUUID(), "900123", HEAD);
        int sent = verifies.size();

        saga.on(answerTo(check, HOST_A));
        verifier.drain();

        assertEquals("refused", effect(CHECK, "state", check.attemptId()));
        assertEquals(sent, verifies.size());
    }

    /** No worker could ever match it. The work goes back all the same, or nobody would do it. */
    @Test
    void aBrokenPlaceIsNotStored() throws Exception {
        RunCommand.VerifyWork check = sentCheck(337);

        saga.on(answerTo(check, "TEST no host"));

        assertNull(run("held_host", check.runId()));
        assertEquals("pending", effect(CHECK, "state", check.attemptId()));
    }

    /** Its delivery is taken back by the decline of the permit, not by this. */
    @Test
    void aMessageAboutAPermitOnlyCorrectsThePlace() throws Exception {
        RunCommand.VerifyWork check = sentCheck(338);
        RunCommand.ExecuteWorkRun build = last();
        String status = run("status", build.runId());
        String state = effect(BUILD, "state", attemptOf(build));

        saga.on(new RunWorkHeldElsewhere(build.runId(), UUID.randomUUID(), build.runId(), HOST_A));

        assertEquals(HOST_A, run("held_host", build.runId()));
        assertEquals(status, run("status", build.runId()));
        assertEquals(state, effect(BUILD, "state", attemptOf(build)));
        assertEquals("sent", effect(CHECK, "state", check.attemptId()));
    }

    @Test
    void itIsNeverTheResultOfTheRun() throws Exception {
        RunCommand.ExecuteWorkRun step = sentStep(339);
        String item = step.work().workItemId();

        saga.on(answerTo(step));

        assertNull(effect(BUILD, "result_payload", attemptOf(step)));
        assertNull(effect(BUILD, "ready_payload", attemptOf(step)));
        assertEquals("build", store.load(item).phase());
        assertEquals("active", store.load(item).workflowStatus());
        assertEquals(attemptOf(step), store.load(item).progress().attemptId());
    }
}
