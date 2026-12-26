package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * What a stop waits for, and what fails in it (artyomsv/code-spire#679). With nothing else in hand the stop would be over
 * first, and its database closed.
 */
@QuarkusTest
class PermitDuringTheStopTest extends PermitCase {

    private final CountDownLatch begun = new CountDownLatch(1);

    private final CountDownLatch isOver = new CountDownLatch(1);

    private void waitsInHand() {
        begun.countDown();
        HeldBuildFixture.await(isOver);
    }

    /** The permit is at the step that calls {@link #waitsInHand}, and the stop ends only after it was given back and reported. */
    private void assertTheStopWaits() throws Exception {
        fixture.builds.deadline = new StopDeadline();
        fixture.builds.deadline.budget = Duration.ofSeconds(30);
        Future<?> goingBack = threads.submit(() -> controlOf(fixture).onControl(permit));
        HeldBuildFixture.await(begun);

        Future<?> stop = threads.submit(() -> fixture.builds.awaitHandBacks(null));
        try {
            assertThrows(TimeoutException.class, () -> stop.get(500, TimeUnit.MILLISECONDS));
        } finally {
            isOver.countDown();
        }
        stop.get(30, TimeUnit.SECONDS);
        assertTrue(declined.isDeclined(permit));
        assertEquals(List.of(returned(permit)), reportedOf(held));

        goingBack.get(30, TimeUnit.SECONDS);
        assertGivenBack();
    }

    /** After a drain nothing but the hand-back itself says that the permit is in hand. */
    @Test
    void theStopWaitsForAPermitThatIsGoingBack() throws Exception {
        fixture.builds.handBacks.pause = wait -> waitsInHand();
        isDrained();

        assertTheStopWaits();
    }

    /** The worker did not stop yet when it looked, and an arm can be slow to list its units. */
    @Test
    void theStopWaitsForAPermitWhoseUnitIsStillLookedFor() throws Exception {
        inTheFirstList(() -> {
            stops();
            waitsInHand();
        });

        assertTheStopWaits();
    }

    /** Else the orchestrator hears of it only from a later worker. */
    @Test
    void theStopWaitsForTheReportToo() throws Exception {
        RunResultReporter sent = fixture.builds.results;
        fixture.builds.results = new RunResultReporter() {
            @Override
            public boolean report(RunResult result) {
                waitsInHand();
                return sent.report(result);
            }
        };
        isDrained();

        assertTheStopWaits();
    }

    /** Once: the hand-back asks for the unit again. */
    private void inTheFirstList(Runnable step) {
        fixture.runtime.duringTheList = () -> {
            fixture.runtime.duringTheList = () -> { };
            step.run();
        };
    }

    @Test
    void aLookForTheUnitThatFailsInTheStopStillGivesThePermitBack() {
        inTheFirstList(() -> {
            stops();
            throw new IllegalStateException("TEST the arm was interrupted");
        });

        controlOf(fixture).onControl(permit);

        assertGivenBackAfterAFault();
    }

    /** The claim is committed, and the arm was not asked. */
    @Test
    void aFailureAfterTheClaimStillGivesThePermitBack() {
        fixture.builds.registry = new RunRegistry() {
            @Override
            public void register(String runId, String harness, RunHandle handle, RunNotes notes) {
                assertEquals("publishing", rowOf(held).state(), "the case this test is for");
                stop();
                throw new IllegalStateException("TEST interrupted");
            }
        };

        controlOf(fixture).onControl(permit);

        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        assertGivenBack();
    }

    /** The last moment: every look before it said that this worker goes on. */
    @Test
    void aStopJustBeforeTheArmIsAskedStillGivesThePermitBack() {
        fixture.builds.registry = stopsJustBeforeTheArmIsAsked();

        controlOf(fixture).onControl(permit);

        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        assertGivenBack();
    }

    /** An arm can wait long before it makes a publisher, for an old network policy to go for example. */
    @Test
    void aStopWhileTheArmHasNoPublisherYetGivesThePermitBack() {
        fixture.runtime.beforeTheMark = this::stops;

        controlOf(fixture).onControl(permit);

        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        assertEquals(List.of(), owners, "no publisher may start in a stop");
        assertGivenBack();
    }

    @Test
    void anArmThatFailsInTheStopBeforeThereIsAPublisherGivesThePermitBack() {
        fixture.runtime.beforeTheMark = () -> {
            fixture.runtime.beforeTheMark = () -> { }; // The sibling has the same arm.
            stops();
            throw new IllegalStateException("TEST the arm was interrupted");
        };

        controlOf(fixture).onControl(permit);

        assertGivenBack();
    }

    @Test
    void aStopBeforeTheMarkInTheRowGivesThePermitBack() {
        theMarkIsInTheRow();
        fixture.runtime.beforeTheMark = this::stops;

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(false), fixture.runtime.marks);
        assertGivenBack();
    }

    /** Nothing was started, because the arm starts a publisher only after its mark. */
    @Test
    void aMarkThatFailsInTheStopGivesThePermitBack() {
        theMarkIsInTheRow();
        fixture.builds.places = new PublicationPlaces() {
            @Override
            boolean starts(RunCommand.PublishWorkRun request, BooleanSupplier mayStart) {
                stops();
                throw new IllegalStateException("TEST database away");
            }
        };
        fixture.builds.places.dataSource = dataSource;
        fixture.builds.places.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);

        controlOf(fixture).onControl(permit);

        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        assertGivenBack();
    }

    /** The permit stays claimed then, and its lease must not keep the living workers away. */
    @Test
    void aGiveBackThatFailsLeavesTheClaimToALivingWorker() {
        fixture.builds.declined = new DeclinedPermits() {
            @Override
            boolean giveBackOwn(RunCommand.PublishWorkRun request, String ownerId, String cause) {
                throw new IllegalStateException("TEST database away");
            }
        };
        fixture.builds.declined.dataSource = dataSource;
        fixture.builds.declined.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        theClaimFailsInTheStop(true);

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(held.runId() + " (its answer is not sent)"), fixture.builds.hand.names());
        assertTheSiblingRecovers();
    }

    private void theClaimFailsInTheStop(boolean isCommitted) {
        theClaimFails(isCommitted, this::stops);
    }

    /** Once: a living worker makes the claim again. */
    private void theClaimFails(boolean isCommitted, Runnable then) {
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override
            public boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
                fixture.builds.publications = publications;
                assertTrue(!isCommitted || publications.claim(request, tries), "the case this test is for");
                then.run();
                throw new IllegalStateException("TEST database away");
            }
        };
    }

    /** The row says "publishing", and nobody else would look at it before the lease is stale. */
    @Test
    void aClaimWhoseAnswerWasLostInTheStopGoesBackToo() {
        theClaimFailsInTheStop(true);

        controlOf(fixture).onControl(permit);

        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        assertGivenBack();
    }

    /** Its row says "publishing", so only a recovery goes on, and no worker may wait for the stale time before that. */
    private void assertTheSiblingRecovers() {
        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(permit));
        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");

        other.worker.builds.recover();

        assertEquals(List.of(other.leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    @Test
    void aClaimWhoseAnswerWasLostWithNoStopGivesItsLeaseBack() {
        theClaimFails(true, () -> { });

        fixture.builds.publish(permit);

        assertTheSiblingRecovers();
    }

    /**
     * The run is not entered as active any more, so a recovery of this worker may have asked the arm already, under the same
     * owner. The permit must not go back, or the next one could make a second publisher.
     */
    @Test
    void aStopAfterAClaimWasLetGoGivesNoPermitBack() {
        theClaimFails(true, () -> { });
        fixture.builds.registry = new RunRegistry() {
            @Override
            public void forget(String runId) {
                super.forget(runId);
                stop();
            }
        };

        fixture.builds.publish(permit);

        assertTrue(fixture.builds.registry.isStopping(), "the case this test is for");
        assertTheSiblingRecovers();
    }

    @Test
    void aClaimThatFailedInTheStopLeavesNoPermitWithoutAnAnswer() {
        theClaimFailsInTheStop(false);

        controlOf(fixture).onControl(permit);

        assertGivenBackAfterAFault();
    }
}
