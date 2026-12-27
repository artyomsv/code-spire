package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.HarnessSignInCommand;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.HarnessSignInResult;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What each consumer does with a command while the worker drains (artyomsv/code-spire#678). */
class DrainAtTheDispatchersTest {

    private final DispatcherFixture fixture = new DispatcherFixture();

    private final SignInWorkerFixture signIns = new SignInWorkerFixture();

    private final AtomicInteger acks = new AtomicInteger();

    @AfterEach
    void releaseBlockedStarts() {
        signIns.releaseBlockedStarts();
    }

    /** Neither acked nor nacked, so the broker gives it to the next worker. */
    private void assertLeftForTheNextWorker(RunDispatcherTest.Delivery delivery) {
        assertFalse(delivery.acked);
        assertEquals(List.of(), fixture.order, "it was claimed, or launched");
        assertEquals(List.of(), fixture.results.sent);
        assertTrue(fixture.dispatcher.hand.isEmpty(), "what was refused must not hold the drain open");
    }

    @Test
    void aFactoryRunIsLeftForTheNextWorker() {
        fixture.dispatcher.hand.drain();
        RunDispatcherTest.Delivery delivery = new RunDispatcherTest.Delivery(fixture.order);

        fixture.dispatcher.onCommand(delivery.of(DraftDispatchTest.DRAFT)).toCompletableFuture().join();

        assertLeftForTheNextWorker(delivery);
    }

    @Test
    void aReviewIsLeftForTheNextWorker() {
        ReviewRunDispatcher reviews = new ReviewRunDispatcher();
        reviews.hand = fixture.dispatcher.hand;
        reviews.hand.drain();
        RunDispatcherTest.Delivery delivery = new RunDispatcherTest.Delivery(fixture.order);
        RunCommand review = ReviewRunDispatcherTest.REVIEW;

        reviews.onCommand(delivery.of(review)).toCompletableFuture().join();

        assertLeftForTheNextWorker(delivery);
    }

    @Test
    void aPermitIsTakenAndIsInHandMeanwhile() {
        List<List<String>> inHand = new ArrayList<>();
        RunControlListener listener = new RunControlListener();
        WorkInHand hand = new WorkInHand();
        listener.workRuns = new WorkRunWorker() {
            @Override
            void publish(PermitTries tries, HeldPublication held) {
                inHand.add(hand.names());
            }
        };
        listener.workRuns.hand = hand;
        listener.workRuns.runtime = new BlockingArm();
        hand.drain();
        RunCommand.PublishWorkRun permit = HeldBuildFixture.permitOf(HeldRunLauncherTest.COMMAND);

        listener.onControl(permit);

        assertEquals(List.of(List.of(permit.runId())), inHand);
        assertTrue(hand.isEmpty());
    }

    private Message<HarnessSignInCommand> message(HarnessSignInCommand command) {
        return Message.of(command, () -> {
            acks.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        });
    }

    @Test
    void aSignInIsLeftForTheNextWorkerAndTakesNoPermit() {
        HarnessSignInWorker worker = signIns.worker();
        worker.threads = task -> { throw new AssertionError("a sign-in began in a drain"); };
        worker.hand.drain();

        for (int i = 0; i <= HarnessSignInWorker.START_PERMITS; i++) {
            worker.onCommand(message(SignInWorkerFixture.start(SignInWorkerFixture.SIGN_IN)))
                    .toCompletableFuture().join();
        }

        assertEquals(0, acks.get(), "with a permit lost each time, the last one would be acked as one too many");
        assertTrue(worker.hand.isEmpty());
    }

    @Test
    void aCancelOfASignInIsHandledInADrain() throws Exception {
        HarnessSignInWorker worker = signIns.worker();
        worker.hand.drain();

        worker.onCommand(message(new HarnessSignInCommand.Cancel(SignInWorkerFixture.SIGN_IN, "TEST-reason")));

        assertTrue(signIns.awaitSent(HarnessSignInResult.Failed.class));
        assertEquals(1, acks.get());
    }

    @Test
    void aSignInIsInHandUntilItEnds() throws Exception {
        signIns.runtime.blockStarts();
        HarnessSignInWorker worker = signIns.worker();

        worker.onCommand(message(SignInWorkerFixture.start(SignInWorkerFixture.SIGN_IN)));
        assertTrue(signIns.runtime.entered.await(5, TimeUnit.SECONDS));
        assertEquals(List.of("sign-in " + SignInWorkerFixture.SIGN_IN), worker.hand.names());

        signIns.releaseBlockedStarts();
        BuildSlotsCase.await(worker.hand::isEmpty);
        assertEquals(1, acks.get());
    }

    @Test
    void aSignInThatNoThreadTookIsNotInHand() {
        HarnessSignInWorker worker = signIns.worker();
        worker.threads = task -> { throw new IllegalStateException("TEST no thread"); };

        worker.onCommand(message(SignInWorkerFixture.start(SignInWorkerFixture.SIGN_IN)));

        assertTrue(worker.hand.isEmpty());
    }

    @Test
    void aSignInThatNoThreadTookGivesItsPermitBack() {
        HarnessSignInWorker worker = signIns.worker();
        worker.threads = task -> { throw new IllegalStateException("TEST no thread"); };
        for (int i = 0; i < HarnessSignInWorker.START_PERMITS; i++) {
            starts(worker);
        }
        List<Runnable> begun = new ArrayList<>();
        worker.threads = begun::add;

        starts(worker);

        assertEquals(1, begun.size(), "this worker would start no sign-in until it is started again");
    }

    /** An error is no failure that anybody reports, and the drain would wait for this sign-in for ever. */
    @Test
    void aSignInThatEndsWithAnErrorIsNotInHand() {
        HarnessSignInWorker worker = signIns.worker();
        signIns.runtime.onStart = steps -> { throw new AssertionError("TEST error"); };
        worker.threads = task -> assertThrows(AssertionError.class, task::run);

        starts(worker);

        assertTrue(worker.hand.isEmpty());
    }

    /** The orchestrator sends it again. A record that nobody acks grows old and fails the channel. */
    @Test
    void aSignInThatIsOneTooManyIsAcked() {
        HarnessSignInWorker worker = signIns.worker();
        worker.threads = task -> { };

        for (int i = 0; i <= HarnessSignInWorker.START_PERMITS; i++) {
            starts(worker);
        }

        assertEquals(HarnessSignInWorker.START_PERMITS + 1, acks.get());
    }

    @Test
    void aSignInThatComesDuringAStopIsAckedAndDoesNotBegin() {
        HarnessSignInWorker worker = signIns.worker();
        worker.threads = task -> { throw new AssertionError("a sign-in began in a stop"); };
        worker.units.stopAll();

        starts(worker);

        assertEquals(1, acks.get());
        assertTrue(worker.hand.isEmpty());
    }

    private void starts(HarnessSignInWorker worker) {
        worker.onCommand(message(SignInWorkerFixture.start(SignInWorkerFixture.SIGN_IN))).toCompletableFuture().join();
    }
}
