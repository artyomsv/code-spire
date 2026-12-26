package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkPublicationPermit;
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

    /** The next list works again, and so do those of the sibling, which has the same arm. */
    private void theFirstListFails() {
        fixture.runtime.duringTheList = () -> {
            fixture.runtime.duringTheList = () -> { };
            throw new IllegalStateException("TEST daemon away");
        };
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
        assertGivenBack();
    }

    @Test
    void aStoppingWorkerGivesThePermitBackAfterAListThatFailed() {
        theFirstListFails();
        stops();

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitTries.BETWEEN, PermitHandBack.SIBLING_FIRST), waits);
        assertGivenBack();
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
        fixture.builds.declined.runtime = fixture.runtime;
        isDrained();

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitHandBack.SIBLING_FIRST, PermitTries.BETWEEN), waits);
        assertGivenBack();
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
        assertGivenBack();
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
        assertGivenBack();
    }

    /** The process would be ended by force, and nothing else of the stop would be done. */
    @Test
    void aStopWhoseTimeIsOverMakesNoSecondTry() {
        fixture.builds.deadline.budget = Duration.ZERO;
        fixture.runtime.listFails = true;
        stops();

        controlOf(fixture).onControl(permit);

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
        WorkPublicationPermit long60 = permit.permit();
        Instant end = Instant.now().plusSeconds(1);
        RunCommand.PublishWorkRun brief = permit.withPermit(new WorkPublicationPermit(long60.work(), long60.deliveryAttemptId(),
                long60.head(), long60.issuedAt(), end, long60.protectedPaths()));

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
            public boolean claim(RunCommand.PublishWorkRun request) {
                if (!isFirst) {
                    boolean isClaimed = publications.claim(request);
                    later.add(isClaimed);
                    return isClaimed;
                }
                isFirst = false;
                assertTrue(!isCommitted || publications.claim(request), "the case this test is for");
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

    /** On a thread of its own, as each control command has: it is done while the permit still waits. */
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
