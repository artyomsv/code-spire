package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.runtime.RunUnitSpec;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A permit that reaches a worker at its end, and a sibling that lives (artyomsv/code-spire#679). */
@QuarkusTest
class PermitHandBackTest extends TwoWorkersPublicationCase {

    private RunCommand.ExecuteWorkRun held;

    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aPermit() {
        held = waiting();
        permit = permitOf(held);
    }

    private void stops() {
        fixture.builds.registry.stop();
    }

    /** The build waits, nothing was published, and the sibling publishes with the next permit. */
    private void assertGivenBack() {
        assertEquals("ready", rowOf(held).state());
        assertTrue(declined.isDeclined(permit));
        assertEquals(List.of(returned(permit)), reportedOf(held));
        assertEquals(List.of(), owners);
        assertTheSiblingPublishes(later(permit));
    }

    private void assertTheSiblingPublishes(RunCommand.PublishWorkRun one) {
        controlOf(other.worker).onControl(one);
        assertEquals(List.of(other.leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** Both read the permit at the same time, and a declined one is refused to everybody. */
    @Test
    void aLivingSiblingHasTheFirstWord() {
        List<Duration> waits = new CopyOnWriteArrayList<>();
        fixture.builds.handBacks.pause = wait -> {
            waits.add(wait);
            assertTheSiblingPublishes(permit);
        };
        isDrained();

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(PermitHandBack.SIBLING_FIRST), waits);
        assertFalse(declined.isDeclined(permit));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** Nobody asked it for a drain: a node that ends, or a restart. The sibling still has the first word. */
    @Test
    void aStoppingWorkerWaitsForItsSiblingToo() {
        fixture.builds.handBacks.pause = wait -> assertTheSiblingPublishes(permit);
        stops();

        controlOf(fixture).onControl(permit);

        assertFalse(declined.isDeclined(permit));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    @Test
    void aStoppingWorkerGivesAPermitBack() {
        stops();

        controlOf(fixture).onControl(permit);

        assertGivenBack();
    }

    /** What comes before the claim asks a build store and the runtime. */
    @Test
    void aStopBeforeTheClaimClaimsNothing() {
        List<String> claimed = new CopyOnWriteArrayList<>();
        fixture.builds.stored = new FakeStoredBuilds() {
            @Override void learn(String runId, SealedBuildStore... sent) {
                stops();
            }
        };
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override public boolean claim(RunCommand.PublishWorkRun request) {
                claimed.add(request.runId());
                return publications.claim(request);
            }
        };

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(), claimed);
        assertGivenBack();
    }

    @Test
    void aStopDuringTheClaimGivesThePermitBack() {
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override public boolean claim(RunCommand.PublishWorkRun request) {
                boolean isClaimed = publications.claim(request);
                stops();
                return isClaimed;
            }
        };

        controlOf(fixture).onControl(permit);

        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        assertGivenBack();
    }

    /** The way to the build is made after the claim, and a build store can be slow. */
    private void whileThePublisherIsPrepared(Runnable step) {
        fixture.builds.successors = new HeldUnitSuccessors() {
            @Override public RunUnitSpec publication(RunUnitSpec unit, RunCommand.ExecuteWorkRun original,
                    RunCommand.PublishWorkRun request) {
                step.run();
                return unit;
            }
        };
    }

    private void assertStaysClaimed() {
        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(permit));
        assertEquals(List.of(), reportedOf(held));
    }

    @Test
    void aStopWhileThePublisherIsPreparedGivesThePermitBack() {
        whileThePublisherIsPrepared(this::stops);

        controlOf(fixture).onControl(permit);

        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep a living worker away");
        assertFalse(fixture.builds.registry.isExecuting(held.runId()));
        assertGivenBack();
    }

    /** It may have started a publisher already, so this worker's word that there is none counts no more. */
    @Test
    void aPermitThatAnotherWorkerTookOverIsNotGivenBack() {
        whileThePublisherIsPrepared(() -> {
            change("UPDATE runworker.run_lease SET owner_id='TEST-other-worker' WHERE run_id=?", held.runId());
            stops();
        });

        controlOf(fixture).onControl(permit);

        assertStaysClaimed();
    }

    /** The arm was asked: there may be a publisher, and it may push. */
    @Test
    void aStopOnceTheArmWasAskedGivesNothingBack() {
        fixture.runtime.duringPublication = this::stops;

        controlOf(fixture).onControl(permit);

        assertStaysClaimed();
    }

    @Test
    void aStopThatMakesTheArmFailGivesNothingBack() {
        fixture.runtime.duringPublication = () -> {
            stops();
            throw new IllegalStateException("TEST interrupted");
        };

        controlOf(fixture).onControl(permit);

        assertStaysClaimed();
    }

    /** The end of the process: there is no time left, and the connection pool refuses an interrupted thread. */
    @Test
    void anInterruptEndsTheWaitAndThePermitStillGoesBack() {
        fixture.builds.handBacks.pause = wait -> {
            throw new InterruptedException("TEST the process ends");
        };
        stops();

        controlOf(fixture).onControl(permit);

        assertTrue(Thread.interrupted(), "whoever interrupted it must still be seen");
        assertTrue(declined.isDeclined(permit));
        other.worker.builds.flushResults();
        assertGivenBack();
    }

    /** With nothing else in hand the stop would be over first, and its database closed. */
    @Test
    void theStopWaitsForAPermitThatIsGoingBack() throws Exception {
        CountDownLatch begun = new CountDownLatch(1);
        CountDownLatch isOver = new CountDownLatch(1);
        fixture.builds.handBacks.pause = wait -> {
            begun.countDown();
            HeldBuildFixture.await(isOver);
        };
        fixture.builds.deadline = new StopDeadline();
        fixture.builds.deadline.budget = Duration.ofSeconds(30);
        stops();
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

        goingBack.get(30, TimeUnit.SECONDS);
        assertGivenBack();
    }
}
