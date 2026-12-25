package dev.codespire.orchestrator.factory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.pipeline.BrokerAckFailure;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** In which order the stored cancels go out, and who waits for them: one that is never taken holds nobody back. */
@QuarkusTest
@TestSecurity(user = "TEST-operator", roles = "spire-admin")
class RunCancelSweepTest extends RunCancelsCase {

    /** As many as one sweep reads. */
    private static final int PAGE = 20;

    /** Cancels that wait, the oldest first. The broker was away when they were asked for. */
    private List<String> waiting(int count) {
        isBrokerAway = true;
        List<String> waiting = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            waiting.add(cancelledRun());
        }
        isBrokerAway = false;
        tried.clear();
        return waiting;
    }

    @Test
    void aCancelThatCanNeverBeSentHoldsNoOtherBack() {
        List<String> waiting = waiting(2);
        refused.add(waiting.getFirst());

        cancels.sweep();

        assertEquals(waiting, tried);
    }

    @Test
    void aFullPageOfRefusedCancelsLeavesRoomForTheNext() {
        List<String> waiting = waiting(PAGE + 1);
        refused.addAll(waiting.subList(0, PAGE));

        cancels.sweep();
        assertEquals(waiting.subList(0, PAGE), tried);
        cancels.sweep();

        assertEquals(waiting, tried);
    }

    /** The broker answers for the other: one partition can be away alone. */
    @Test
    void aCancelThatGetsNoAnswerGoesBehindTheOthers() {
        List<String> waiting = waiting(2);
        unanswered.add(waiting.getFirst());

        cancels.sweep();
        cancels.sweep();

        assertEquals(List.of(waiting.get(0), waiting.get(1), waiting.get(0)), tried);
    }

    @Test
    void aRefusedCancelIsTriedAgainWhenItsTimeComes() {
        String run = waiting(1).getFirst();
        refused.add(run);
        cancels.sweep();
        refused.clear();
        cancels.sweep();
        assertEquals(List.of(run), tried, "not in every sweep");

        execute("UPDATE run_cancel SET next_try_at = now() WHERE run_id = ?", run);
        cancels.sweep();

        assertEquals(List.of(run, run), tried);
    }

    /** Unlike a cancel that the broker refuses for good: here the broker did not answer, so it may be away. */
    @Test
    void aSweepEndsAtTheFirstWithoutAnAnswer() {
        away = BrokerAckFailure.notAcknowledged("TEST no answer in time", null);
        aSweepEndsAtTheFirstThatIsNotTaken();
    }

    @Test
    void aSweepEndsAtTheFirstThatIsNotTaken() {
        waiting(2);
        isBrokerAway = true;

        cancels.sweep();

        assertEquals(1, tried.size(), "each more waits for the same broker");
    }

    /** It works already, and each moment more can end in a push. */
    @Test
    void theCancelOfARunThatStartedGoesFirst() {
        List<String> waiting = waiting(2);

        cancels.started(waiting.getLast());

        assertEquals(waiting.reversed(), tried);
    }

    /** The worker that started the run may not have been there yet when the cancel left. */
    @Test
    void aStartWhileTheCancelIsOnItsWayIsNotForgotten() {
        String run = waiting(1).getFirst();
        whileSending = sending -> {
            whileSending = later -> { };
            execute("UPDATE run_cancel SET sent_at = NULL, next_try_at = clock_timestamp() WHERE run_id = ?", sending);
        };

        cancels.sweep();
        cancels.sweep();

        assertEquals(List.of(run, run), tried);
    }

    /** Else the end of every other run would wait behind this start. */
    @Test
    void theReaderOfTheResultsDoesNotWaitForTheControlTopic() throws Exception {
        String run = cancelledRun();
        QuarkusMock.installMockForType(new RunCancelWaker(), RunCancelWaker.class);
        CountDownLatch startIsRead = new CountDownLatch(1);
        CountDownLatch cancelIsOut = new CountDownLatch(1);
        AtomicBoolean wasReadFirst = new AtomicBoolean();
        whileSending = sending -> {
            wasReadFirst.set(isDown(startIsRead));
            cancelIsOut.countDown();
        };

        saga.on(new RunResult.RunStarted(run, "TEST-unit"));
        startIsRead.countDown();

        assertTrue(isDown(cancelIsOut), "the start did not send its cancel again");
        assertTrue(wasReadFirst.get(), "the start waited for the broker");
    }

    private static boolean isDown(CountDownLatch latch) {
        try {
            return latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
