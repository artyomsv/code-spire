package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** One publication and two living workers: who makes it, and who takes it over (artyomsv/code-spire#679). */
@QuarkusTest
class TwoWorkersPublicationTest extends TwoWorkersCase {

    /** The owner of the build's lease, at each call of the arm for its publisher. */
    private final List<String> owners = new CopyOnWriteArrayList<>();

    private RunCommand.ExecuteWorkRun waiting() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.acknowledged(HeldBuildFixture.ready(held)); // Long ago, or nobody would have given a permit for it.
        fixture.runtime.duringPublication = () -> owners.add(leases.find(held.runId()).orElseThrow().ownerId());
        return held;
    }

    private static RunControlListener controlOf(HeldBuildFixture worker) {
        RunControlListener listener = new RunControlListener();
        listener.hand = worker.builds.hand;
        listener.workRuns = worker.builds;
        return listener;
    }

    /** The first worker drained and said so. */
    private void isDrained() {
        fixture.builds.hand.drain();
        assertTrue(fixture.builds.hand.whenEmpty(() -> true));
    }

    private List<RunResult> reportedOf(RunCommand.ExecuteWorkRun held) {
        return Stream.concat(fixture.reported.stream(), other.worker.reported.stream())
                .filter(result -> result.runId().equals(held.runId())).toList();
    }

    @Test
    void aSiblingTakesAPublicationOverOnlyWhenItsOwnerIsSilent() throws Exception {
        RunCommand.ExecuteWorkRun held = waiting();
        Runnable ownerIsSeen = fixture.runtime.duringPublication;
        CountDownLatch begun = new CountDownLatch(1);
        CountDownLatch isBack = new CountDownLatch(1);
        fixture.runtime.duringPublication = () -> {
            ownerIsSeen.run();
            if (owners.size() == 1) {
                begun.countDown();
                HeldBuildFixture.await(isBack);
            }
        };
        Future<?> first = threads.submit(() -> fixture.builds.publish(permitOf(held)));
        try {
            HeldBuildFixture.await(begun);

            other.worker.builds.recover();
            assertEquals(List.of(leases.ownerId()), owners, "its owner still gives a sign of life");

            change("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '2 days' WHERE run_id=?", held.runId());
            other.worker.builds.recover();
            assertEquals(List.of(leases.ownerId(), other.leases.ownerId()), owners);
            assertEndedOnce(held);

            fixture.runtime.publisher = mayStart -> "TEST the first worker saw no end";
        } finally {
            isBack.countDown();
        }
        first.get(30, TimeUnit.SECONDS);

        assertEndedOnce(held);
    }

    private void assertEndedOnce(RunCommand.ExecuteWorkRun held) {
        RunResult.RunFinished end = assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals("refs/heads/spire/TEST-build", end.pushedRef());
        assertEquals(List.of(end), reportedOf(held));
        assertTrue(leases.find(held.runId()).isEmpty(), "the build is released");
    }

    /** Its stop would cut the publication, and the permit ends before a sibling may take over what was cut. */
    @Test
    void aDrainedWorkerGivesAPermitBackAndASiblingUsesTheNextOne() {
        RunCommand.ExecuteWorkRun held = waiting();
        RunCommand.PublishWorkRun permit = permitOf(held);
        isDrained();

        controlOf(fixture).onControl(permit);
        controlOf(other.worker).onControl(permit);
        assertEquals("ready", rowOf(held).state());
        assertEquals(List.of(new RunWorkStoreUnavailable(held.runId(), permit.permit().deliveryAttemptId(),
                permit.permit().issuedAt(), RunWorkStoreUnavailable.PUBLISHER_NOT_READY)), reportedOf(held));

        RunCommand.PublishWorkRun next = later(permit);
        controlOf(other.worker).onControl(next);
        assertEquals(List.of(other.leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    @Test
    void aDrainedWorkerLeavesThePermitThatASiblingTook() {
        RunCommand.ExecuteWorkRun held = waiting();
        RunCommand.PublishWorkRun permit = permitOf(held);
        assertTrue(other.worker.builds.publications.claim(permit));
        isDrained();

        controlOf(fixture).onControl(permit);

        assertFalse(declined.isDeclined(permit));
        assertEquals("publishing", rowOf(held).state());
    }

    /** It cannot know whether its own arm is the one that has the build, so it says nothing about it. */
    @Test
    void aDrainedWorkerSaysNothingAboutABuildThatItsArmDoesNotHave() {
        RunCommand.ExecuteWorkRun held = waiting();
        RunCommand.PublishWorkRun permit = permitOf(held);
        fixture.runtime.isListed = false;
        isDrained();

        controlOf(fixture).onControl(permit);

        assertFalse(declined.isDeclined(permit));
    }

    @Test
    void aDrainedWorkerTakesNoPublicationOver() {
        RunCommand.ExecuteWorkRun held = waiting();
        assertTrue(publications.claim(permitOf(held)));
        leases.preserve(held.runId()); // As a worker leaves it that is gone.
        isDrained();

        fixture.builds.recover();
        assertEquals(List.of(), owners);
        assertFalse(fixture.builds.active.contains(held.runId()), "a later answer of it would never be sent from here");

        other.worker.builds.recover();
        assertEquals(List.of(other.leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }
}
