package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.runtime.RunUnitSpec;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** A permit that reaches a worker at its end, and a sibling that lives (artyomsv/code-spire#679). */
@QuarkusTest
class PermitHandBackTest extends PermitCase {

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

    /**
     * What the last permit left must go before the next one is claimed. A stopping worker may not be able to remove it, and
     * then the permit is declined at once, for everybody. So it asks for nothing before a sibling had its time.
     */
    @Test
    void aStoppingWorkerThatCannotClearTheLastPermitStillWaitsForItsSibling() {
        assertTrue(publications.claim(permit));
        assertTrue(declined.giveBack(permit, null));
        RunCommand.PublishWorkRun next = later(permit);
        fixture.runtime.takesBack = attempt -> {
            throw new IllegalStateException("TEST the arm was interrupted");
        };
        fixture.builds.handBacks.pause = wait -> {
            fixture.runtime.takesBack = attempt -> { };
            assertTheSiblingPublishes(next);
        };
        stops();

        controlOf(fixture).onControl(next);

        assertFalse(declined.isDeclined(next));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** What comes before the claim asks a build store and the runtime. */
    @Test
    void aStopBeforeTheClaimClaimsNothing() {
        List<String> claimed = new CopyOnWriteArrayList<>();
        fixture.builds.stored = new FakeStoredBuilds() {
            @Override boolean learn(String runId, SealedBuildStore... sent) {
                stops();
                return true;
            }
        };
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override public boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
                claimed.add(request.runId());
                return publications.claim(request, tries);
            }
        };

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(), claimed);
        assertGivenBack();
    }

    /** At once: to prepare a publisher asks the build store for its link, and that can take what is left of the stop. */
    @Test
    void aStopDuringTheClaimGivesThePermitBack() {
        List<String> prepared = new CopyOnWriteArrayList<>();
        whileThePublisherIsPrepared(() -> prepared.add(held.runId()));
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override public boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
                boolean isClaimed = publications.claim(request, tries);
                stops();
                return isClaimed;
            }
        };

        controlOf(fixture).onControl(permit);

        assertEquals(List.of(), prepared);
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

    /** It has no four seconds left. */
    @Test
    void aThreadThatIsAlreadyInterruptedDoesNotWait() {
        List<Duration> waits = new CopyOnWriteArrayList<>();
        fixture.builds.handBacks.pause = waits::add;
        stops();
        Thread.currentThread().interrupt();

        controlOf(fixture).onControl(permit);

        assertTrue(Thread.interrupted(), "whoever interrupted it must still be seen");
        assertEquals(List.of(), waits);
        assertTrue(declined.isDeclined(permit));
        other.worker.builds.flushResults();
        assertGivenBack();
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
}
