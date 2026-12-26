package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A permit is sent once, so a fault of a moment must not end it (artyomsv/code-spire#679). */
@QuarkusTest
class PermitTriesTest extends PermitCase {

    private final List<Duration> waits = new CopyOnWriteArrayList<>();

    @BeforeEach
    void waitsAreWrittenDown() {
        fixture.builds.handBacks.pause = waits::add;
    }

    private void assertPublishedHere() {
        assertEquals(List.of(leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    @Test
    void aLivingWorkerPublishesAfterAListThatFailed() {
        theFirstListFails();

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitTries.BETWEEN), waits);
        assertPublishedHere();
    }

    @Test
    void aDrainedWorkerGivesThePermitBackAfterAListThatFailed() {
        theFirstListFails();
        isDrained();

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitTries.BETWEEN, PermitHandBack.SIBLING_FIRST), waits);
        assertGivenBackAfterAFault();
    }

    @Test
    void aStoppingWorkerGivesThePermitBackAfterAListThatFailed() {
        theFirstListFails();
        stops();

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitTries.BETWEEN, PermitHandBack.SIBLING_FIRST), waits);
        assertGivenBackAfterAFault();
    }

    /** Its sibling had its time already, and the permit does not get longer. */
    @Test
    void aDeclineThatFailedIsMadeAgainWithNoSecondWaitForTheSibling() {
        fixture.builds.declined = new DeclinedPermits() {
            private boolean isAway = true;

            @Override
            boolean decline(RunCommand.PublishWorkRun request, String cause) {
                if (isAway) {
                    isAway = false;
                    throw new IllegalStateException("TEST database away");
                }
                return super.decline(request, cause);
            }
        };
        fixture.builds.declined.dataSource = dataSource;
        fixture.builds.declined.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        isDrained();

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitHandBack.SIBLING_FIRST, PermitTries.BETWEEN), waits);
        assertGivenBackAfterAFault();
    }

    /** It was not drained, so it began to publish. After the wait it must not go on with that. */
    @Test
    void aStopBetweenTwoTriesGivesThePermitBack() {
        theFirstListFails();
        fixture.builds.handBacks.pause = wait -> {
            waits.add(wait);
            stops();
        };

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitTries.BETWEEN, PermitHandBack.SIBLING_FIRST), waits);
        assertGivenBackAfterAFault();
    }

    /** The process ends: one more try at once, and that one gives the permit back. */
    @Test
    void anInterruptBetweenTwoTriesStillGivesThePermitBack() {
        theFirstListFails();
        fixture.builds.handBacks.pause = wait -> {
            waits.add(wait);
            throw new InterruptedException("TEST the process ends");
        };
        stops();

        controlOf(fixture).onControl(permit);

        assertTrue(Thread.interrupted(), "whoever interrupted it must still be seen");
        assertEquals(List.of(PermitTries.BETWEEN), waits, "there is no time for a sibling");
        assertTrue(declined.isDeclined(permit));
        other.worker.builds.flushResults();
        assertGivenBackAfterAFault();
    }

    /** The process would be ended by force, and nothing else of the stop would be done. */
    @Test
    void aStopWhoseTimeIsOverMakesNoSecondTry() {
        fixture.builds.deadline.budget = Duration.ZERO;

        assertAsksTheArmOnce(this::stops);
    }

    @Test
    void aStopWhoseTimeEndsInTheHandBackMakesNoSecondTry() {
        stops();

        assertAsksTheArmOnce(() -> fixture.builds.deadline.nanoTime = () -> System.nanoTime() + TimeUnit.MINUTES.toNanos(1));
    }

    /** Each question to the arm fails. */
    private void assertAsksTheArmOnce(Runnable meanwhile) {
        int[] asked = {0};
        fixture.runtime.duringTheList = () -> {
            asked[0]++;
            meanwhile.run();
            throw new IllegalStateException("TEST daemon away");
        };

        controlOf(fixture).onControl(permit);

        assertEquals(1, asked[0]);
        assertEquals(List.of(), waits);
        assertFalse(declined.isDeclined(permit));
        assertEquals("ready", rowOf(held).state());
    }

    /** With an arm that never answers. The log names the kind of the fault once, and never its text. */
    private void assertGoesOnUntilThePermitEnds() {
        fixture.runtime.listFails = true;
        fixture.builds.handBacks.pause = wait -> {
            waits.add(wait);
            TimeUnit.MILLISECONDS.sleep(50);
        };
        RunCommand.PublishWorkRun brief = endingIn(Duration.ofSeconds(1));
        Instant end = brief.permit().expiresAt();

        String logged = LoggedText.of(WorkRunWorker.class, () -> controlOf(fixture).onControl(brief));

        assertFalse(Instant.now().isBefore(end), "it gave up before the end of the permit");
        assertTrue(waits.size() > 1, "it tried only once more");
        assertEquals(2, logged.split("does not try it again", -1).length, "once: " + logged);
        assertTrue(logged.contains(IllegalStateException.class.getName()), logged);
        assertFalse(logged.contains("TEST daemon away"), logged);
        assertEquals("ready", rowOf(held).state());
        assertEquals(List.of(), owners);
        assertFalse(fixture.builds.active.contains(held.runId()));
    }

    @Test
    void aLivingWorkerTriesUntilThePermitEnds() {
        assertGoesOnUntilThePermitEnds();
    }

    @Test
    void aDrainedWorkerTriesUntilThePermitEnds() {
        isDrained();

        assertGoesOnUntilThePermitEnds();
    }

    /** @param isCommitted whether the first claim is in the row although its answer was lost */
    private List<Boolean> theFirstClaimFails(boolean isCommitted) {
        List<Boolean> later = new CopyOnWriteArrayList<>();
        fixture.builds.publications = new WorkPublicationClaims() {
            private boolean isFirst = true;

            @Override
            public boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
                if (!isFirst) {
                    boolean isClaimed = publications.claim(request, tries);
                    later.add(isClaimed);
                    return isClaimed;
                }
                isFirst = false;
                assertTrue(!isCommitted || publications.claim(request, tries), "the case this test is for");
                throw new IllegalStateException("TEST database away");
            }
        };
        fixture.builds.publications.dataSource = dataSource; // For the reason of a refusal.
        return later;
    }

    @Test
    void aClaimThatFailedIsMadeAgain() {
        List<Boolean> later = theFirstClaimFails(false);

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(true), later);
        assertPublishedHere();
    }

    /** The row has the claim, and a recovery goes on with it. A second one here could make a second publisher. */
    @Test
    void aClaimWhoseAnswerWasLostIsNotClaimedAgain() {
        List<Boolean> later = theFirstClaimFails(true);

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(false), later);
        assertEquals(List.of(), owners);
        assertEquals("publishing", rowOf(held).state());
        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
    }

    /** The publisher may have pushed. */
    @Test
    void nothingIsTriedAgainOnceAPublisherWasAskedFor() {
        fixture.builds.registry = new RunRegistry() {
            @Override
            public void forget(String runId) {
                super.forget(runId);
                throw new IllegalStateException("TEST after the publisher");
            }
        };

        assertThrows(IllegalStateException.class, () -> fixture.builds.publish(permit));

        assertEquals(List.of(leases.ownerId()), owners);
        assertEquals(List.of(), waits);
        assertEquals(List.of(held.runId() + " (its answer is not sent)"), fixture.builds.hand.names());
    }

    /** A check, a next step or a recovery may take the build meanwhile. */
    @Test
    void theRunIsNotActiveBetweenTwoTries() {
        List<Boolean> active = new CopyOnWriteArrayList<>();
        theFirstClaimFails(false);
        fixture.builds.handBacks.pause = wait -> active.add(fixture.builds.active.contains(held.runId()));

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(false), active);
        assertPublishedHere();
    }

    /** Done while the permit still waits. {@link PermitsOnTheControlChannelTest} proves that a thread is free for it. */
    @Test
    void aCancelDuringTheWaitIsDoneAtOnceAndEndsThePermit() {
        theFirstListFails();
        RunControlListener cancels = controlOf(fixture);
        cancels.runtime = fixture.runtime;
        cancels.registry = fixture.builds.registry;
        cancels.claims = claims;
        fixture.builds.handBacks.pause = wait -> {
            waits.add(wait);
            isDone(() -> cancels.onControl(new RunCommand.CancelRun(held.runId(), "TEST cancellation")));
        };

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitTries.BETWEEN), waits);
        assertEquals(List.of(), owners);
        assertEquals("ready", rowOf(held).state());
    }

    private void isDone(Runnable other) throws InterruptedException {
        try {
            threads.submit(other).get(30, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException failure) {
            throw new AssertionError("the cancel waited for the permit", failure);
        }
    }
}
