package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A stopping worker whose database does not take a lease back at once (artyomsv/code-spire#679). A lease that stays fresh keeps
 * every living worker away from the publication for minutes.
 */
@QuarkusTest
class LeaseHandBackTest extends TwoWorkersPublicationCase {

    @Inject
    HeldObjects objects;

    private RunCommand.ExecuteWorkRun left;

    @BeforeEach
    void aPublicationOfADeadWorker() {
        left = waiting();
        assertTrue(publications.claim(permitOf(left)));
        leases.preserve(left.runId());
        fixture.builds.deadline = new StopDeadline();
        fixture.builds.deadline.budget = Duration.ofSeconds(30);
    }

    /** @param isDatabaseBack asked before each lease is given back */
    private void givesLeasesBackWhen(BooleanSupplier isDatabaseBack) {
        WorkspaceLeases own = new WorkspaceLeases() {
            @Override
            public boolean preserve(String runId) {
                return isDatabaseBack.getAsBoolean() && super.preserve(runId);
            }
        };
        own.dataSource = dataSource;
        WorkRunStore store = new WorkRunStore();
        store.dataSource = dataSource;
        store.mapper = mapper;
        store.encryption = encryption;
        store.leases = own; // The owner of the takeover is the one that gives the lease back.
        store.host = TestHosts.of(fixture.runtime, TestHosts.APPLICATION);
        store.objects = objects;
        fixture.builds.leases = own;
        fixture.builds.store = store;
    }

    private boolean isLeaseBack() {
        return leases.find(left.runId()).orElseThrow().preserved();
    }

    private void theArmFailsBeforeAPublisher() {
        fixture.runtime.beforeTheMark = () -> { throw new IllegalStateException("TEST daemon away"); };
    }

    @Test
    void aStopTriesAgainUntilTheLeaseIsBack() {
        int[] refusals = {Integer.MAX_VALUE};
        givesLeasesBackWhen(() -> refusals[0]-- <= 0);
        theArmFailsBeforeAPublisher();
        fixture.builds.recover();
        assertFalse(isLeaseBack(), "the case this test is for");
        refusals[0] = 3;
        fixture.builds.registry.stop();

        fixture.builds.awaitHandBacks(null);

        assertTrue(isLeaseBack());
        fixture.runtime.beforeTheMark = () -> { };
        other.worker.builds.recover();
        assertEquals(List.of(other.leases.ownerId()), owners);
    }

    /** A permit can be in the runtime for the whole time of the stop, and says nothing of the lease of another run. */
    @Test
    void aStopTriesALeaseAlsoWhileAPermitIsOpen() {
        boolean[] isBack = {false};
        givesLeasesBackWhen(() -> isBack[0]);
        theArmFailsBeforeAPublisher();
        fixture.builds.recover();
        assertFalse(isLeaseBack(), "the case this test is for");
        isBack[0] = true;
        fixture.builds.handBacks.begins(new Object());
        fixture.builds.deadline.budget = Duration.ofSeconds(1);
        fixture.builds.registry.stop();

        fixture.builds.awaitHandBacks(null);

        assertTrue(isLeaseBack());
    }

    /** A database that hangs holds up each try for seconds, and the process has only so many. */
    @Test
    void aStopWhoseTimeIsOverTriesNoLeaseMore() {
        int[] tries = {0};
        givesLeasesBackWhen(() -> tries[0]++ < 0);
        theArmFailsBeforeAPublisher();
        fixture.builds.recover();
        fixture.builds.registry.stop();
        fixture.builds.deadline.budget = Duration.ZERO;
        tries[0] = 0;

        fixture.builds.awaitHandBacks(null);

        assertEquals(0, tries[0]);
    }

    /** The same worker took the publication over once more, and its publisher may push. */
    @Test
    void aStopLeavesTheLeaseOfAPublisherAtWork() {
        boolean[] isBack = {false};
        givesLeasesBackWhen(() -> isBack[0]);
        theArmFailsBeforeAPublisher();
        fixture.builds.recover();
        isBack[0] = true;
        fixture.runtime.beforeTheMark = () -> { };
        boolean[] isLeaseBackInTheStop = {true};
        fixture.runtime.duringPublication = () -> {
            fixture.builds.registry.stop();
            fixture.builds.awaitHandBacks(null);
            isLeaseBackInTheStop[0] = isLeaseBack();
        };

        fixture.builds.recover();

        assertFalse(isLeaseBackInTheStop[0], "another worker could take over what this one still publishes");
    }
}
