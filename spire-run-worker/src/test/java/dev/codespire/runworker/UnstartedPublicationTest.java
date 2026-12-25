package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A claimed permit whose build was pruned before its publisher was started: when its publication is over, and when not. */
@QuarkusTest
class UnstartedPublicationTest extends HeldBuildCase {
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aClaimedPermitOfABuildThatIsGone() {
        held = fixture.waiting();
        permit = permitOf(held);
        fixture.runtime.isUnitKept = false;
        fixture.runtime.isListed = false;
        assertTrue(publications.claim(permit));
        leases.preserve(held.runId());
    }

    /** A time at which the permit has ended long ago. */
    private static Instant longAfterThePermit() {
        return Instant.now().plus(Duration.ofHours(1));
    }

    private void isOver(WorkRunStore.Held row) {
        new UnstartedPublication(fixture.builds, fixture.runtime).endWhenOver(row, longAfterThePermit());
    }

    private void assertLeft() {
        assertEquals("publishing", rowOf(held).state());
    }

    /** The row is finished then, and the retention releases only finished builds. */
    @Test
    void itEndsWithAReportWhenItsPermitIsOver() {
        WorkspaceLeases later = new WorkspaceLeases() {
            @Override public Optional<Instant> staleBefore(Duration staleAfter) {
                return Optional.of(longAfterThePermit());
            }
        };
        later.dataSource = dataSource;
        fixture.builds.leases = later;

        fixture.builds.recover();

        assertItsEndIsReported();
    }

    /** The answer to its claim did not come, so nothing marked this worker's own lease as over. */
    @Test
    void itEndsAlsoWhenThisWorkerHoldsItsLease() throws SQLException {
        execute("UPDATE runworker.run_lease SET preserved_at=NULL,heartbeat_at=now()+interval '2 days' WHERE run_id=?",
                held.runId());
        fixture.builds.leases = new WorkspaceLeases() {
            @Override public Optional<Instant> staleBefore(Duration staleAfter) {
                return Optional.of(longAfterThePermit());
            }

            @Override public boolean preserve(String runId) {
                return leases.preserve(runId); // The lease is of the worker that claimed the permit, and that is this one.
            }
        };

        fixture.builds.recover();

        assertItsEndIsReported();
    }

    private void assertItsEndIsReported() {
        assertEquals("finished", rowOf(held).state());
        assertEquals("PUBLISHER_FAILED", failureOf(held).cause());
        assertEquals(Boolean.FALSE, failureOf(held).facts().pushed(), "no publisher was started, so a person may be told that");
        assertEquals(Map.of("INPUT", 7L), failureOf(held).tokenUsage(), "the build was paid for");
        assertEquals(List.of(), fixture.runtime.mayBeMade, "no publisher was asked for");
        assertTrue(fixture.reported.stream().anyMatch(
                result -> result instanceof RunResult.RunFailed && result.runId().equals(held.runId())));
    }

    @Test
    void noPublisherStartsAfterIt() {
        isOver(rowOf(held));

        assertFalse(places.starts(permit, () -> true));
    }

    /** A late thread of its worker marked it after the pass had read the row. */
    @Test
    void aPublisherThatMayHaveStartedIsNotEnded() {
        WorkRunStore.Held read = rowOf(held);
        assertTrue(places.starts(permit, () -> true));

        isOver(read);

        assertLeft();
    }

    @Test
    void aPublicationThatALivingWorkerHasIsNotEnded() throws SQLException {
        execute("UPDATE runworker.run_lease SET preserved_at=NULL,heartbeat_at=now()+interval '2 days' WHERE run_id=?",
                held.runId());

        isOver(rowOf(held));

        assertLeft();
    }

    /** It wrote no mark, so nobody knows whether it started a publisher. */
    @Test
    void aPublicationOfAnOlderWorkerIsNotEnded() throws SQLException {
        execute("UPDATE runworker.work_run SET permit_issued_at=NULL WHERE run_id=?", held.runId());

        isOver(rowOf(held));

        assertLeft();
    }

    /** Its next permit may publish it. The row still names the permit that was given back. */
    @Test
    void aBuildThatWaitsAgainIsNotEnded() {
        WorkRunStore.Held read = rowOf(held);
        assertTrue(declined.giveBack(permit, null));

        isOver(read);

        assertEquals("ready", rowOf(held).state());
    }

    /** One delivery gets several permits, and the pass had read the row before the next one was claimed. */
    @Test
    void theNextPermitIsNotEndedForTheLastOne() {
        WorkRunStore.Held read = rowOf(held);
        assertTrue(declined.giveBack(permit, null));
        assertTrue(publications.claim(later(permit)));

        isOver(read);

        assertLeft();
    }

    /** Such an arm keeps the mark on the unit, and a unit that it does not list says nothing. */
    @Test
    void anArmThatKeepsItsUnitsEndsNothing() {
        fixture.runtime.isUnitKept = true;

        isOver(rowOf(held));

        assertLeft();
    }
}
