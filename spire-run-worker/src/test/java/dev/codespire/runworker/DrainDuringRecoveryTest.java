package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** What holds a drain open besides a command: a recovery, and an answer that the broker has not taken. */
@QuarkusTest
class DrainDuringRecoveryTest extends HeldBuildCase {

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    @Inject
    HeldObjects objects;

    /** Whether the broker takes the answers of {@link #published}. */
    private boolean isBrokerThere;

    /** A build of which this worker pushes the commits, while the broker takes no answer. */
    private RunCommand.ExecuteWorkRun published() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.acknowledged(HeldBuildFixture.ready(held)); // Long ago, or nobody would have given a permit for it.
        fixture.builds.results = new RunResultReporter() {
            @Override
            public boolean report(RunResult result) {
                return isBrokerThere || !result.runId().equals(held.runId());
            }
        };
        fixture.builds.publish(permitOf(held));
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        return held;
    }

    private static List<String> unsent(RunCommand.ExecuteWorkRun build) {
        return List.of(build.runId() + " (its answer is not sent)");
    }

    /** Else the stop follows, and the orchestrator waits for the next worker to hear of a push that is done. */
    @Test
    void aDrainWaitsForAPublicationWhoseAnswerTheBrokerDidNotTake() {
        RunCommand.ExecuteWorkRun held = published();
        assertEquals(unsent(held), fixture.builds.hand.names());

        fixture.builds.recover();
        assertEquals(unsent(held), fixture.builds.hand.names(), "the broker is still away");

        isBrokerThere = true;
        fixture.builds.recover();
        assertTrue(fixture.builds.hand.isEmpty(), "a drain would never end");
    }

    /** The end when the broker stays away for the whole time of the drain: the row keeps the answer, and any worker sends it. */
    @Test
    void anAnswerThatAnotherWorkerSentHoldsNoDrainOpen() {
        RunCommand.ExecuteWorkRun held = published();
        HeldBuildFixture next = new HeldBuildFixture(runs, verifies, fixture.runtime);

        next.builds.flushResults();
        assertTrue(next.reported.stream().anyMatch(result -> result instanceof RunResult.RunFinished
                && result.runId().equals(held.runId())));
        fixture.builds.flushResults();

        assertTrue(fixture.builds.hand.isEmpty(), "this worker asks a broker that is away for what is sent already");
    }

    @Test
    void aPermitThatWentBackHoldsADrainOpenUntilThatIsSent() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.acknowledged(HeldBuildFixture.ready(held));
        RunCommand.PublishWorkRun permit = permitOf(held);
        assertTrue(declined.decline(permit));
        fixture.builds.results = new RunResultReporter() {
            @Override
            public boolean report(RunResult result) {
                return isBrokerThere || !result.runId().equals(held.runId());
            }
        };
        UnsentAnswers answers = new UnsentAnswers(fixture.builds, new ActiveWork<>());

        answers.sendOf(held.runId());
        assertEquals(unsent(held), fixture.builds.hand.names());

        isBrokerThere = true;
        answers.sendOf(held.runId());
        assertTrue(fixture.builds.hand.isEmpty());
    }

    /** Its publisher may have pushed, and only the recovery of this worker finds out before the time of its lease is over. */
    @Test
    void aDrainWaitsForAPublicationOfWhichNobodyKnowsTheEnd() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.acknowledged(HeldBuildFixture.ready(held));
        fixture.runtime.duringPublication = () -> { throw new IllegalStateException("TEST daemon away"); };
        fixture.builds.publish(permitOf(held));
        assertEquals("publishing", rowOf(held).state());
        assertEquals(unsent(held), fixture.builds.hand.names());

        fixture.builds.recover();
        assertEquals(unsent(held), fixture.builds.hand.names(), "the daemon is still away");

        fixture.runtime.duringPublication = () -> { };
        fixture.builds.recover();
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertTrue(fixture.builds.hand.isEmpty(), "a drain would never end");
    }

    /** Its lease is this worker's own, and nothing else marks it as over: the heartbeat would keep it fresh for ever. */
    @Test
    void aDrainWaitsForAPublicationThatFailedAfterItsClaim() throws Exception {
        RunCommand.ExecuteWorkRun held = failedAfterItsClaim();
        assertEquals(unsent(held), fixture.builds.hand.names());

        fixture.builds.recover();

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertTrue(fixture.builds.hand.isEmpty(), "a drain would never end");
    }

    /** The recovery had just made the lease its own and fresh. It goes back with no stop too: that can come before the next pass. */
    @Test
    void aRecoveryThatFailedAfterItTookTheLeaseGivesItBack() throws Exception {
        RunCommand.ExecuteWorkRun held = failedAfterItsClaim();
        fixture.builds.store = awayAfterTheFirstTake();

        fixture.builds.recover();
        assertEquals("publishing", rowOf(held).state());
        assertEquals(leases.ownerId(), leases.find(held.runId()).orElseThrow().ownerId(), "the case this test is for");
        assertTrue(leases.find(held.runId()).orElseThrow().preserved(), "it would keep every living worker away");
        assertEquals(unsent(held), fixture.builds.hand.names());

        fixture.builds.recover();
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertTrue(fixture.builds.hand.isEmpty(), "a drain would never end");
    }

    /** It takes the lease, and then no row can be read until the next take. */
    private WorkRunStore awayAfterTheFirstTake() {
        WorkRunStore store = new WorkRunStore() {
            private int takes;

            @Override
            public boolean claimPublicationRecovery(String runId, Instant staleBefore) {
                boolean isTaken = super.claimPublicationRecovery(runId, staleBefore);
                takes += isTaken ? 1 : 0;
                return isTaken;
            }

            @Override
            public Optional<Held> find(String runId) {
                if (takes == 1) {
                    throw new IllegalStateException("TEST database away");
                }
                return super.find(runId);
            }
        };
        store.dataSource = dataSource;
        store.mapper = mapper;
        store.encryption = encryption;
        store.leases = leases;
        store.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        store.objects = objects;
        return store;
    }

    /**
     * What the stop interrupted may still make the publisher that is not there now. So the next worker says that nobody
     * knows its end, once the lease is old, and not this one a moment after its stop.
     */
    @Test
    void aStoppingWorkerDoesNotSayThatAPublisherIsGone() throws Exception {
        RunCommand.ExecuteWorkRun held = failedAfterItsClaim();
        fixture.runtime.isUnitKept = false;
        fixture.runtime.isPublisherGone = true;
        assertTrue(places.starts(rowOf(held).permit(), () -> true));
        fixture.builds.registry.stop();

        fixture.builds.recover();

        assertEquals("publishing", rowOf(held).state());
        assertNull(rowOf(held).terminal());
        assertFalse(leases.find(held.runId()).orElseThrow().preserved());
    }

    /** The claim is committed, its answer does not come back, and the database is away for the give-back of the lease too. */
    private RunCommand.ExecuteWorkRun failedAfterItsClaim() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.acknowledged(HeldBuildFixture.ready(held));
        WorkPublicationClaims real = fixture.builds.publications;
        fixture.builds.publications = new WorkPublicationClaims() {
            @Override
            public boolean claim(RunCommand.PublishWorkRun request, PermitTries tries) {
                fixture.builds.publications = real; // The worker claims again, and the row refuses it.
                assertTrue(publications.claim(request, tries));
                throw new IllegalStateException("TEST database away");
            }
        };

        fixture.builds.publish(permitOf(held));
        assertEquals("publishing", rowOf(held).state());
        execute("UPDATE runworker.run_lease SET preserved_at=NULL WHERE run_id=?", held.runId());
        return held;
    }

    @Test
    void aPublicationThatAnotherWorkerTookOverHoldsNoDrainOpen() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.acknowledged(HeldBuildFixture.ready(held));
        fixture.runtime.duringPublication = () -> { throw new IllegalStateException("TEST daemon away"); };
        fixture.builds.publish(permitOf(held));
        execute("UPDATE runworker.run_lease SET owner_id='TEST-other-worker' WHERE run_id=?", held.runId());

        fixture.builds.flushResults();

        assertTrue(fixture.builds.hand.isEmpty(), "that worker reports it");
    }

    @Test
    void whatAnotherOwesIsNotPaidHere() {
        fixture.builds.hand.owe("TEST-other-run");

        fixture.builds.flushResults();
        fixture.checks.flush();

        assertEquals(List.of("TEST-other-run (its answer is not sent)"), fixture.builds.hand.names());
    }

    /** A database that gives no answer says nothing about the broker. */
    @Test
    void anAnswerWhoseRowCannotBeReadCountsAsUnsent() {
        fixture.builds.store = new WorkRunStore() {
            @Override
            boolean isUnsent(String runId) {
                throw new IllegalStateException("TEST database away");
            }
        };

        new UnsentAnswers(fixture.builds, new ActiveWork<>()).keep("TEST-run");

        assertEquals(List.of("TEST-run (its answer is not sent)"), fixture.builds.hand.names());
    }

    @Test
    void aDrainWaitsForARecoveryUntilItsAnswerIsSent() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        fixture.runtime.isUnitKept = false;
        fixture.runtime.takesBack = attempt -> { };
        assertTrue(publications.claim(permitOf(held)));
        leases.preserve(held.runId()); // As a worker leaves it that is gone.
        List<List<String>> whilePublished = new CopyOnWriteArrayList<>();
        List<List<String>> whileSent = new CopyOnWriteArrayList<>();
        fixture.runtime.duringPublication = () -> whilePublished.add(fixture.builds.hand.names());
        fixture.builds.results = new RunResultReporter() {
            @Override
            public boolean report(RunResult result) {
                if (result instanceof RunResult.RunFinished && result.runId().equals(held.runId())) {
                    whileSent.add(fixture.builds.hand.names());
                }
                return true;
            }
        };

        fixture.builds.recover();

        assertEquals(List.of(List.of(held.runId())), whilePublished);
        assertEquals(List.of(List.of(held.runId())), whileSent, "a stop that comes now would lose the report");
        assertTrue(fixture.builds.hand.isEmpty(), "a drain would never end");
    }
}
