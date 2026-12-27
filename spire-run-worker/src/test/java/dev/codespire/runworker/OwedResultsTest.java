package dev.codespire.runworker;

import static dev.codespire.runworker.RunDispatcherTest.EXECUTE;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.smallrye.reactive.messaging.kafka.Record;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A drain waits for the last result of a run that has no row to keep it (artyomsv/code-spire#678). */
class OwedResultsTest {

    private final DispatcherFixture fixture = new DispatcherFixture();

    private final WorkInHand hand = fixture.dispatcher.hand;

    private final OwedResults owed = fixture.dispatcher.owed;

    @BeforeEach
    void theBrokerIsAway() {
        fixture.results.refuseAll = true;
    }

    private void deliver(RunCommand command) {
        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(command)).toCompletableFuture().join();
    }

    private void assertInHandUntilTheBrokerIsBack(String runId) {
        assertEquals(List.of(runId + " (its answer is not sent)"), hand.names());

        owed.send();
        assertEquals(1, hand.names().size(), "the broker is still away");

        fixture.results.refuseAll = false;
        owed.send();
        owed.send();
        assertEquals(1, fixture.results.sent.size(), "it is sent once: " + fixture.results.sent);
        assertEquals(runId, fixture.results.sent.getFirst().runId());
        assertTrue(hand.isEmpty(), "a drain would never end");
    }

    @Test
    void aRunThatPushed() {
        deliver(EXECUTE);

        assertInHandUntilTheBrokerIsBack(EXECUTE.runId());
        assertInstanceOf(RunResult.RunFinished.class, fixture.results.sent.getFirst());
    }

    @Test
    void aDraft() {
        deliver(DraftDispatchTest.DRAFT);

        assertInHandUntilTheBrokerIsBack(DraftDispatchTest.DRAFT.runId());
    }

    @Test
    void aReview() {
        ReviewRunDispatcher reviews = new ReviewRunDispatcher();
        reviews.hand = hand;
        reviews.owed = owed;
        reviews.claims = fixture.claims;
        reviews.runtime = fixture.runtime;
        reviews.launcher = fixture.launcher;
        reviews.results = fixture.results;
        reviews.leases = fixture.leases;
        reviews.registry = fixture.registry;
        reviews.failures = fixture.dispatcher.failures;
        reviews.resultAckSeconds = 1;
        RunCommand review = ReviewRunDispatcherTest.REVIEW;

        reviews.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(review)).toCompletableFuture().join();

        assertInHandUntilTheBrokerIsBack(review.runId());
    }

    @Test
    void aRunThatWasRefusedBeforeItsStart() {
        fixture.claims.taken.add(EXECUTE.runId() + "/" + RunDispatcher.CANCEL_SLOT);

        deliver(EXECUTE);

        assertInHandUntilTheBrokerIsBack(EXECUTE.runId());
    }

    /** Else the watchdog reports what is left of its unit as a second end of the run. */
    @Test
    void aStartThatFailedIsMarkedAsReportedOnceItsResultIsOut() {
        String reported = EXECUTE.runId() + "/" + OrphanWatchdog.REAP_SLOT;
        fixture.launcher.unitId = null;
        fixture.launcher.releasesTheUnit = false;
        deliver(EXECUTE);
        assertFalse(fixture.claims.taken.contains(reported), "nobody has heard of it");

        fixture.results.refuseAll = false;
        owed.send();

        assertTrue(fixture.claims.taken.contains(reported));
    }

    /** The next worker finds this run by its unit and its lease, and says how it ended. */
    @Test
    void nothingIsKeptByAWorkerThatStops() {
        fixture.launcher.onLaunch = fixture.registry::stop;

        deliver(EXECUTE);

        assertTrue(hand.isEmpty());
    }

    /** What the broker was asked to take, when it takes only the results of the runs that {@code isTaken} names. */
    private List<String> askedWhen(Predicate<String> isTaken) {
        List<String> asked = new ArrayList<>();
        owed.results = new RunDispatcherTest.FakeEmitter() {
            @Override
            public CompletionStage<Void> send(Record<String, RunResult> result) {
                asked.add(result.key());
                return isTaken.test(result.key()) ? CompletableFuture.completedFuture(null)
                        : CompletableFuture.failedFuture(new IllegalStateException("TEST not taken"));
            }
        };
        owed.keep(failed("TEST-first"), () -> { });
        owed.keep(failed("TEST-second"), () -> { });
        return asked;
    }

    /** Each more would wait for the same broker, but each gets its turn. */
    @Test
    void aBrokerThatIsAwayIsAskedOnceInAPassAndForAnotherResultEachTime() {
        List<String> asked = askedWhen(run -> false);

        owed.send();
        assertEquals(List.of("TEST-first"), asked);
        owed.send();
        owed.send();

        assertEquals(List.of("TEST-first", "TEST-second", "TEST-first"), asked);
        assertEquals(2, hand.names().size());
    }

    @Test
    void aResultThatIsAlwaysRefusedHoldsNoOtherBack() {
        askedWhen("TEST-second"::equals);

        owed.send();
        owed.send();

        assertEquals(List.of("TEST-first (its answer is not sent)"), hand.names());
    }

    /** The timer can send a result as soon as it is kept, and what is paid before it is owed is owed for ever. */
    @Test
    void aResultIsOwedBeforeAnotherThreadCanSendIt() throws Exception {
        Thread timer = Thread.ofPlatform().unstarted(owed::send);
        fixture.results.refuseAll = false;
        owed.hand = new WorkInHand() {
            @Override
            void owe(String name) { // Without the hand's lock, which would hold the timer back too.
                timer.start();
                assertDoesNotThrow(() -> timer.join(Duration.ofMillis(200)));
                super.owe(name);
            }
        };

        owed.keep(failed("TEST-first"), () -> { });
        assertTrue(timer.join(Duration.ofSeconds(10)));
        owed.send();

        assertEquals(1, fixture.results.sent.size());
        assertTrue(owed.hand.isEmpty(), "a drain would never end");
    }

    /** A newer result of the same run came while the older one was on its way. */
    @Test
    void theOlderResultOfARunDoesNotPayForTheNewer() {
        fixture.results.refuseAll = false;
        owed.keep(failed("TEST-first"), () -> owed.keep(failed("TEST-first"), () -> { }));

        owed.send();
        assertEquals(1, hand.names().size());
        owed.send();

        assertTrue(hand.isEmpty());
        assertEquals(2, fixture.results.sent.size());
    }

    private static RunResult failed(String runId) {
        return new RunResult.RunFailed(runId, "AGENT_FAILED", "TEST failure", false, null, List.of());
    }

    /** Each owner of an answer pays its own. */
    @Test
    void whatAnotherOwesStays() {
        hand.owe("TEST-other-run");
        fixture.results.refuseAll = false;

        owed.send();

        assertEquals(List.of("TEST-other-run (its answer is not sent)"), hand.names());
    }
}
