package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunUnitSpec;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A worker that takes over the publication of a dead one, and stops (artyomsv/code-spire#679). As long as it asked for no
 * publisher a third worker must be able to go on at once: the lease of the takeover is fresh, and counts for minutes.
 */
@QuarkusTest
class StopDuringRecoveryTest extends TwoWorkersPublicationCase {

    @Inject
    HeldObjects objects;

    private RunCommand.ExecuteWorkRun left;

    @BeforeEach
    void aPublicationOfADeadWorker() {
        left = waiting();
        assertTrue(publications.claim(permitOf(left)));
        leases.preserve(left.runId());
    }

    private void stops() {
        fixture.builds.registry.stop();
    }

    private void assertAThirdWorkerGoesOnAtOnce() {
        assertEquals("publishing", rowOf(left).state());
        assertEquals(List.of(), owners, "this worker asked for no publisher");
        assertTrue(leases.find(left.runId()).orElseThrow().preserved(), "it would keep every living worker away");
        assertFalse(fixture.builds.registry.isExecuting(left.runId()));

        other.worker.builds.recover();

        assertEquals(List.of(other.leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(left).terminal());
    }

    /** What the store does once it committed the takeover. */
    private void onceTheTakeoverIsThere(Runnable step) {
        uses(new WorkRunStore() {
            @Override
            public boolean claimPublicationRecovery(String runId, Instant staleBefore) {
                assertTrue(super.claimPublicationRecovery(runId, staleBefore), "the case this test is for");
                step.run();
                return true;
            }
        });
    }

    private void uses(WorkRunStore store) {
        store.dataSource = dataSource;
        store.mapper = mapper;
        store.encryption = encryption;
        store.leases = leases;
        store.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        store.objects = objects;
        fixture.builds.store = store;
    }

    private void whileThePublisherIsPrepared(Runnable step) {
        fixture.builds.successors = new HeldUnitSuccessors() {
            @Override
            public RunUnitSpec publication(RunUnitSpec unit, RunCommand.ExecuteWorkRun original,
                    RunCommand.PublishWorkRun request) {
                step.run();
                return unit;
            }
        };
    }

    private void hasThirtySecondsForItsStop() {
        fixture.builds.deadline = new StopDeadline();
        fixture.builds.deadline.budget = Duration.ofSeconds(30);
    }

    /** With nothing else in hand the stop would be over first, and the lease could not go back to a closed database. */
    @Test
    void theStopWaitsForATakeoverThatAskedForNoPublisher() throws Exception {
        hasThirtySecondsForItsStop();
        CountDownLatch prepares = new CountDownLatch(1);
        CountDownLatch goesOn = new CountDownLatch(1);
        whileThePublisherIsPrepared(() -> {
            prepares.countDown();
            HeldBuildFixture.await(goesOn);
        });
        Future<?> pass = threads.submit(() -> fixture.builds.recover());
        HeldBuildFixture.await(prepares);
        stops();

        Future<?> stop = threads.submit(() -> fixture.builds.awaitHandBacks(null));
        try {
            assertThrows(TimeoutException.class, () -> stop.get(500, TimeUnit.MILLISECONDS));
        } finally {
            goesOn.countDown();
        }
        stop.get(30, TimeUnit.SECONDS);
        assertTrue(leases.find(left.runId()).orElseThrow().preserved(), "the stop was over before the lease was back");

        pass.get(30, TimeUnit.SECONDS);
        assertAThirdWorkerGoesOnAtOnce();
    }

    /** That one can take many minutes, and the next worker observes it. */
    @Test
    void theStopDoesNotWaitForThePublisherOfATakeover() {
        hasThirtySecondsForItsStop();
        fixture.runtime.duringPublication = () -> {
            stops();
            fixture.builds.awaitHandBacks(null);
        };

        fixture.builds.recover();

        assertTrue(fixture.builds.deadline.timeLeft().compareTo(Duration.ofSeconds(5)) > 0, "it waited to the end");
    }

    @Test
    void theStopDoesNotWaitForAPublisherThatATakeoverOnlyReads() {
        fixture.runtime.isPublisherHere = true;

        theStopDoesNotWaitForThePublisherOfATakeover();
    }

    /** A stop that is over before the takeover begins did not wait for it, so nothing may be claimed then. */
    @Test
    void aStopJustBeforeTheTakeoverLetsItClaimNothing() {
        fixture.builds.leases = new WorkspaceLeases() {
            @Override
            public boolean preserve(String runId) {
                stops(); // The step before the takeover, after the last look at the stop.
                return true;
            }
        };
        fixture.builds.leases.dataSource = dataSource;
        boolean[] isClaimed = {false};
        onceTheTakeoverIsThere(() -> isClaimed[0] = true);

        fixture.builds.recover();

        assertTrue(fixture.builds.registry.isStopping(), "the case this test is for");
        assertFalse(isClaimed[0]);
        assertAThirdWorkerGoesOnAtOnce();
    }

    /** At once: to prepare a publisher asks the build store for its link, and that can take what is left of the stop. */
    @Test
    void aStopWhileTheTakeoverIsClaimedGivesItsLeaseBack() {
        boolean[] isPrepared = {false};
        whileThePublisherIsPrepared(() -> isPrepared[0] = true);
        onceTheTakeoverIsThere(this::stops);

        fixture.builds.recover();

        assertFalse(isPrepared[0]);
        assertAThirdWorkerGoesOnAtOnce();
    }

    @Test
    void aTakeoverWhoseAnswerWasLostInTheStopGivesItsLeaseBack() {
        onceTheTakeoverIsThere(() -> {
            stops();
            throw new IllegalStateException("TEST database away");
        });

        fixture.builds.recover();

        assertAThirdWorkerGoesOnAtOnce();
    }

    @Test
    void aTakeoverWhoseRowCannotBeReadInTheStopGivesItsLeaseBack() {
        uses(new WorkRunStore() {
            @Override
            public Optional<Held> find(String runId) {
                stops();
                throw new IllegalStateException("TEST database away");
            }
        });

        fixture.builds.recover();

        assertAThirdWorkerGoesOnAtOnce();
    }

    @Test
    void aStopWhileThePublisherIsPreparedGivesItsLeaseBack() {
        whileThePublisherIsPrepared(this::stops);

        fixture.builds.recover();

        assertAThirdWorkerGoesOnAtOnce();
    }

    /** The last moment: every look before it said that this worker goes on. */
    @Test
    void aStopJustBeforeTheArmIsAskedGivesItsLeaseBack() {
        fixture.builds.registry = stopsJustBeforeTheArmIsAsked();

        fixture.builds.recover();

        assertAThirdWorkerGoesOnAtOnce();
    }

    @Test
    void aStopWhileTheArmHasNoPublisherYetGivesItsLeaseBack() {
        fixture.runtime.beforeTheMark = this::stops;

        fixture.builds.recover();

        assertAThirdWorkerGoesOnAtOnce();
    }

    /**
     * A database that never has a connection for an interrupted thread. The real pool refuses one only when it must wait for a
     * connection, and in a test one is idle.
     */
    private DataSource refusingTheInterrupted() {
        return (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, arguments) -> {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new SQLException("TEST interrupted");
                    }
                    return method.invoke(dataSource, arguments);
                });
    }

    /** The end of the process interrupts the thread. */
    @Test
    void anInterruptedTakeoverGivesItsLeaseBackToo() throws Exception {
        WorkRunStore store = new WorkRunStore();
        uses(store);
        store.leases = new WorkspaceLeases(); // The owner of the takeover is the one that gives the lease back.
        store.leases.dataSource = refusingTheInterrupted();
        fixture.builds.leases = store.leases;
        whileThePublisherIsPrepared(() -> {
            stops();
            Thread.currentThread().interrupt();
        });

        Future<?> pass = threads.submit(() -> fixture.builds.recover());
        try {
            pass.get(30, TimeUnit.SECONDS);
        } catch (ExecutionException interrupted) {
            // What comes after it, the reports for example, may fail in an interrupted thread.
            assertInstanceOf(RuntimeException.class, interrupted.getCause());
        }

        assertAThirdWorkerGoesOnAtOnce();
    }
}
