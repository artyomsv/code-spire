package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.HostReports.HOST_A;
import static dev.codespire.orchestrator.work.HostReports.HOST_B;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.HostPlace;
import dev.codespire.orchestrator.factory.RunCommandEmitter;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunTarget;
import dev.codespire.orchestrator.pipeline.BrokerAckFailure;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** An answer that is about the send before the last one, or about a place that is no longer true (artyomsv/code-spire#680). */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = {"spire-viewer", "spire-admin"})
class WorkMisplacedLateIT extends WorkStepsFixture {

    private static final String HEAD = "c".repeat(40);
    private static final String CHECK = "work_verify_effect";
    private static final String BUILD = "work_run_effect";

    /** Such a worker takes any build, so what comes back can be sent again at once. */
    @BeforeEach
    void aWorkerThatReadsEveryBuildIsKnown() throws SQLException {
        workerWithSlots(9);
    }

    private String text(String sql, Object key) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "no row for " + key;
            }
        }
    }

    private String stateOf(String table, UUID attempt) throws SQLException {
        return text("SELECT state FROM " + table + " WHERE attempt_id=?", attempt);
    }

    private String statusOf(String runId) throws SQLException {
        return text("SELECT status FROM factory_run WHERE run_id=?", runId);
    }

    /** @return the attempt of the check of the first step, which waits */
    private UUID aCheckWaits(int number) throws Exception {
        String id = building("autonomous", number, 2);
        saga.on(ready(last(), HEAD, "TEST-decision").withHeldIn(HeldIn.disk(null).at(HOST_B)));
        return store.load(id).progress().attemptId();
    }

    /** @return the attempt of the second step, which waits and starts from the first one */
    private UUID aStepWaits(int number) throws Exception {
        String id = verifiedStep(number);
        return store.load(id).progress().attemptId();
    }

    private String verifiedStep(int number) throws Exception {
        aCheckWaits(number);
        verifier.drain();
        RunCommand.VerifyWork check = verifies.getLast();
        verifyResults.apply(passed(check));
        return check.work().workItemId();
    }

    private static RunWorkHeldElsewhere answerTo(RunCommand.ExecuteWorkRun step) {
        return new RunWorkHeldElsewhere(step.runId(), step.work().buildAttemptId(), step.execution().startFromRunId(), HOST_A, null);
    }

    private static RunWorkHeldElsewhere answerTo(RunCommand.VerifyWork check) {
        return new RunWorkHeldElsewhere(check.runId(), check.attemptId(), check.runId(), HOST_A, check.expiresAt());
    }

    private static BrokerAckFailure refusedByTheBroker() {
        return BrokerAckFailure.rejected("TEST-command", new RecordTooLargeException("TEST"));
    }

    /** The right worker has the command and did not start it yet, so the row looks as it did after the first send. */
    @Test
    void aSecondAnswerDoesNotTouchABuildThatWasSentAgain() throws Exception {
        UUID attempt = aStepWaits(371);
        dispatcher.dispatch(attempt);
        RunCommand.ExecuteWorkRun first = last();
        assertNotNull(first.dispatchedAt());
        RunWorkHeldElsewhere answer = answerTo(first).toSendOf(first.dispatchedAt());
        saga.on(answer);
        assertEquals("pending", stateOf(BUILD, attempt));
        dispatcher.dispatch(attempt);
        assertEquals(first.runId(), last().runId());
        assertNotEquals(first.dispatchedAt(), last().dispatchedAt(), "guards the guard: each send has its own moment");
        assertEquals("queued", statusOf(first.runId()));
        int sent = heldCommands.size();

        saga.on(answer);

        assertEquals("queued", statusOf(first.runId()));
        assertEquals("sent", stateOf(BUILD, attempt));
        dispatcher.dispatch(attempt);
        assertEquals(sent, heldCommands.size());
    }

    /** A run worker of an older version does not say which send it answers. */
    @Test
    void anAnswerWithoutAMomentCountsForEverySend() throws Exception {
        UUID attempt = aStepWaits(372);
        dispatcher.dispatch(attempt);

        saga.on(answerTo(last()));

        assertEquals("pending", stateOf(BUILD, attempt));
        assertEquals("failed", statusOf(last().runId()));
    }

    /** An older orchestrator that sends it next writes no moment. With the old one left there, the answer to that send would count. */
    @Test
    void aBuildThatCameBackIsAtNoSend() throws Exception {
        UUID attempt = aStepWaits(379);
        dispatcher.dispatch(attempt);
        assertEquals("t", text("SELECT e.dispatched_at=r.started_at FROM work_run_effect e JOIN factory_run r ON r.run_id=e.run_id"
                + " WHERE e.attempt_id=?", attempt));

        saga.on(answerTo(last()));

        assertEquals("t", text("SELECT dispatched_at IS NULL FROM work_run_effect WHERE attempt_id=?", attempt));
    }

    private void says(String runId, String place, Long order) {
        saga.on(new RunWorkHeldElsewhere(runId, UUID.randomUUID(), runId, place, null).inOrder(order));
    }

    private String placeOf(String runId) throws SQLException {
        return text("SELECT held_host FROM factory_run WHERE run_id=?", runId);
    }

    @Test
    void anOlderPlaceNeverReplacesALaterOne() throws Exception {
        aCheckWaits(373);
        String build = last().runId();
        String everyHost = HostPlace.anyOf("DOCKER");

        says(build, HOST_A, 5L);
        assertEquals(HOST_A, placeOf(build));
        says(build, everyHost, 7L);
        assertEquals(everyHost, placeOf(build));

        says(build, HOST_A, 5L);
        assertEquals(everyHost, placeOf(build), "the first one came twice");
        says(build, HOST_A, 6L);
        assertEquals(everyHost, placeOf(build), "it was made before, and came after");
        says(build, HOST_A, null);
        assertEquals(everyHost, placeOf(build), "nobody knows how old it is");
        says(build, HOST_B, 8L);
        assertEquals(HOST_B, placeOf(build));
    }

    /** The place does not change, but how late it is known does. */
    @Test
    void theSamePlaceSeenLaterCountsAsLater() throws Exception {
        aCheckWaits(374);
        String build = last().runId();
        says(build, HOST_A, 5L);
        says(build, HOST_A, 9L);

        says(build, HOST_B, 7L);

        assertEquals(HOST_A, placeOf(build));
    }

    @Test
    void workersThatGiveNoOrderCorrectEachOtherAsBefore() throws Exception {
        aCheckWaits(375);
        String build = last().runId();

        says(build, HOST_A, null);
        assertEquals(HOST_A, placeOf(build));
        says(build, HOST_B, null);
        assertEquals(HOST_B, placeOf(build));
        says(build, HOST_A, 1L);
        assertEquals(HOST_A, placeOf(build), "a number replaces a place without one");
    }

    /**
     * The broker has the first send, and its answer to it is slow. Meanwhile the work comes back and is sent again. Then the
     * first send turns out to be refused.
     *
     * @param second what the broker does with the second send
     */
    private void theFirstSendIsAnsweredAfterTheSecond(UUID attempt, Runnable second) {
        AtomicInteger sends = new AtomicInteger();
        QuarkusMock.installMockForType(new RunCommandEmitter() {
            @Override
            public void dispatch(RunCommand command, RunTarget target) {
                if (sends.incrementAndGet() > 1) {
                    second.run();
                    return;
                }
                RunCommand.ExecuteWorkRun step = (RunCommand.ExecuteWorkRun) command;
                saga.on(answerTo(step).toSendOf(step.dispatchedAt()));
                dispatcher.dispatch(attempt);
                throw refusedByTheBroker();
            }

            @Override
            public void control(RunCommand command) {
            }
        }, RunCommandEmitter.class);
        dispatcher.dispatch(attempt);
        assertEquals(2, sends.get(), "guards the guard: it was sent again");
    }

    /** Else the run is failed and is sent a third time while the second command is at work. */
    @Test
    void theAnswerToTheFirstSendDoesNotFailTheRunOfTheSecond() throws Exception {
        UUID attempt = aStepWaits(376);

        theFirstSendIsAnsweredAfterTheSecond(attempt, () -> { });

        assertEquals("sent", stateOf(BUILD, attempt));
        assertEquals("queued", text("SELECT r.status FROM factory_run r JOIN work_run_effect e ON e.run_id=r.run_id WHERE e.attempt_id=?", attempt));
    }

    @Test
    void theAnswerToTheFirstSendDoesNotSettleTheClaimOfTheSecond() throws Exception {
        UUID attempt = aStepWaits(377);

        theFirstSendIsAnsweredAfterTheSecond(attempt, () -> {
            throw BrokerAckFailure.notAcknowledged("TEST-lost-ack", null);
        });

        assertEquals("uncertain", stateOf(BUILD, attempt));
    }

    @Test
    void theAnswerToTheFirstSendOfACheckDoesNotSettleTheSecond() throws Exception {
        UUID attempt = aCheckWaits(378);
        AtomicInteger sends = new AtomicInteger();
        QuarkusMock.installMockForType(new WorkVerifyTransport() {
            @Override
            public RunLaunch.Outcome dispatch(RunCommand.VerifyWork command, RunTarget target) {
                if (sends.incrementAndGet() > 1) {
                    return new RunLaunch.Uncertain(new IllegalStateException("TEST-lost-ack"));
                }
                saga.on(answerTo(command));
                verifier.dispatch(attempt);
                return new RunLaunch.DefiniteMiss(refusedByTheBroker());
            }
        }, WorkVerifyTransport.class);

        verifier.dispatch(attempt);

        assertEquals(2, sends.get(), "guards the guard: it was sent again");
        assertEquals("uncertain", stateOf(CHECK, attempt));
    }
}
