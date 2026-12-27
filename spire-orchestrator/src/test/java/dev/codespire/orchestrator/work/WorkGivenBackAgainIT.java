package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.store.HeldIn;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Work that goes back and forth: no run worker reports its status, so nobody knows which one is on the right host, and each send
 * can reach the wrong one again.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = {"spire-viewer", "spire-admin"})
class WorkGivenBackAgainIT extends WorkStepsFixture {

    private static final String HEAD = "c".repeat(40);

    @Inject WorkHostWait hostWait;
    @Inject FactoryQueueView view;

    @BeforeEach
    void noWorkerIsKnown() throws SQLException {
        executeWith("DELETE FROM run_worker");
    }

    private RunCommand.VerifyWork sentCheck(int number) throws Exception {
        building("autonomous", number, 2);
        saga.on(ready(last(), HEAD, "TEST-decision").withHeldIn(HeldIn.disk(null).at(HostReports.HOST_B)));
        verifier.drain();
        return verifies.getLast();
    }

    private RunCommand.ExecuteWorkRun sentStep(int number) throws Exception {
        verifyResults.apply(passed(sentCheck(number)));
        dispatcher.drain();
        return last();
    }

    private void isGivenBack(RunCommand.VerifyWork check) {
        saga.on(new RunWorkHeldElsewhere(check.runId(), check.attemptId(), check.runId(), HostReports.HOST_A, check.expiresAt()));
    }

    private UUID isGivenBack(RunCommand.ExecuteWorkRun step) {
        UUID attempt = step.work().buildAttemptId();
        saga.on(new RunWorkHeldElsewhere(step.runId(), attempt, step.execution().startFromRunId(), HostReports.HOST_A, null));
        return attempt;
    }

    private void aMinuteLater(String table, UUID attempt) throws SQLException {
        executeWith("UPDATE " + table + " SET given_back_at=now()-interval '61 seconds' WHERE attempt_id=?", attempt);
    }

    @Test
    void aCheckGoesAgainOnlyAfterAMinute() throws Exception {
        RunCommand.VerifyWork check = sentCheck(361);
        int sent = verifies.size();
        isGivenBack(check);

        verifier.drain();
        assertEquals(sent, verifies.size());

        aMinuteLater("work_verify_effect", check.attemptId());
        verifier.drain();
        assertEquals(sent + 1, verifies.size());
    }

    @Test
    void aBuildGoesAgainOnlyAfterAMinute() throws Exception {
        RunCommand.ExecuteWorkRun step = sentStep(362);
        int sent = heldCommands.size();
        UUID attempt = isGivenBack(step);

        dispatcher.drain();
        assertEquals(sent, heldCommands.size());

        aMinuteLater("work_run_effect", attempt);
        dispatcher.drain();
        assertEquals(sent + 1, heldCommands.size());
    }

    /** The wait counts from the first time that it came back, through every send since. */
    @Test
    void itEndsAfterTheLimitToo() throws Exception {
        RunCommand.VerifyWork check = sentCheck(363);
        UUID attempt = check.attemptId();
        isGivenBack(check);
        hostWait.pass(view.find());
        executeWith("UPDATE work_verify_effect SET waits_for_host_since=waits_for_host_since-interval '2 hours' WHERE attempt_id=?", attempt);
        aMinuteLater("work_verify_effect", attempt);
        verifier.drain();
        isGivenBack(verifies.getLast());

        hostWait.pass(view.find());

        assertState(store.load(check.work().workItemId()), "verify", "waiting_approval", "verify_unverified");
    }

    /** The host was away before, came back and got the work. That it gives it back starts another wait. */
    @Test
    void withAKnownWorkerTheOldWaitDoesNotCount() throws Exception {
        RunCommand.VerifyWork check = sentCheck(364);
        executeWith("UPDATE work_verify_effect SET waits_for_host_since=now()-interval '2 hours' WHERE attempt_id=?", check.attemptId());
        workerWithSlots(9);

        isGivenBack(check);

        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='pending'"
                + " AND waits_for_host_since IS NULL", check.attemptId()));
    }

    /** Its run said that the work item says what happens next. Now it says why nothing does. */
    @Test
    void aStepThatEndsAfterTheLimitSaysThatItWasNotStarted() throws Exception {
        RunCommand.ExecuteWorkRun step = sentStep(366);
        UUID attempt = isGivenBack(step);
        hostWait.pass(view.find());
        executeWith("UPDATE work_run_effect SET waits_for_host_since=waits_for_host_since-interval '2 hours' WHERE attempt_id=?", attempt);

        hostWait.pass(view.find());

        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND failure_detail=?", step.runId(), WorkHostWait.NOT_STARTED));
    }

    /** A run worker tells unasked where a build is. A build that is at work must not go back in the line for that. */
    @Test
    void aBuildThatNamesItselfDoesNotGoBack() throws Exception {
        RunCommand.ExecuteWorkRun step = sentStep(367);
        UUID attempt = step.work().buildAttemptId();

        saga.on(new RunWorkHeldElsewhere(step.runId(), attempt, step.runId(), HostReports.HOST_A, null));

        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE attempt_id=? AND state='sent'", attempt));
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND held_host=?", step.runId(), HostReports.HOST_A));
    }

    /** A cancel would be stored for a run that nobody ever gets. */
    @Test
    void aBuildThatIsNotSentAgainCannotBeCancelled() throws Exception {
        RunCommand.ExecuteWorkRun step = sentStep(365);
        UUID attempt = isGivenBack(step);
        executeWith("UPDATE work_run_effect SET state='refused' WHERE attempt_id=?", attempt);

        given().contentType("application/json").body("{\"reason\":\"TEST-cancel\"}")
                .when().post("/api/runs/" + step.runId() + "/cancel").then().statusCode(409);

        assertEquals(0, count("SELECT count(*) FROM run_cancel WHERE run_id=?", step.runId()));
    }
}
