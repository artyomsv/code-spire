package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runworker.PublicationPlaces.Chosen;
import dev.codespire.runworker.PublicationPlaces.Place;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A publication from the disk that was cut, on an arm that keeps no mark. The container of a publisher that ended can be
 * pruned while the disk stays whole, so the start is in the row, with Disk selected too.
 */
@QuarkusTest
class HeldDiskPublicationRecoveryTest extends HeldBuildCase {
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aClaimedPermit() {
        held = fixture.waiting();
        permit = permitOf(held);
        fixture.runtime.isUnitKept = false;
        fixture.runtime.takesBack = attempt -> { };
        assertTrue(publications.claim(permit));
    }

    private void recover() {
        new HeldPublication(fixture.builds, fixture.runtime).publish(rowOf(held), new RunHandle(held.runId(), held.runId()));
    }

    private void assertNobodyKnows() {
        assertTrue(failureOf(held).detail().contains("PUBLICATION_UNKNOWN"), failureOf(held).detail());
        assertEquals(List.of(), fixture.runtime.mayBeMade, "the arm was not asked to publish");
    }

    @Test
    void theFirstStartIsMarked() {
        recover();

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals(List.of(true), fixture.runtime.marks);
        assertEquals(List.of(true), fixture.runtime.mayBeMade);
        assertEquals(Optional.of(new Chosen(Place.DISK, true)), places.of(permit));
    }

    @Test
    void aStartedPublisherThatIsGoneIsNeverMadeAgain() {
        assertTrue(places.starts(permit, () -> true));
        fixture.runtime.isPublisherGone = true;

        recover();

        assertNobodyKnows();
    }

    /** Everything of the build was pruned, so no list of the daemon has it. */
    private void passOverABuildThatNoListHas() {
        fixture.runtime.isListed = false;
        fixture.runtime.isWhole = false;
        fixture.runtime.isPublisherGone = true;
        leases.preserve(held.runId());
        fixture.builds.recover();
    }

    @Test
    void aStartedPublisherOfABuildThatIsGoneIsReported() {
        assertTrue(places.starts(permit, () -> true));

        passOverABuildThatNoListHas();

        assertNobodyKnows();
        assertTrue(fixture.reported.stream().anyMatch(
                result -> result instanceof RunResult.RunFailed && result.runId().equals(held.runId())));
    }

    /** Nothing was started, and its permit still counts. What ends it is in UnstartedPublicationTest. */
    @Test
    void anUnstartedPublicationOfABuildThatIsGoneIsLeft() {
        passOverABuildThatNoListHas();

        assertEquals("publishing", rowOf(held).state());
        assertEquals(List.of(), fixture.runtime.mayBeMade);
    }

    /** The place was chosen and the worker died before the mark: a row with a place says nothing about a start. */
    @Test
    void aChosenPlaceWithoutAMarkIsLeftToo() {
        places.once(held.runId(), () -> Place.DISK);

        passOverABuildThatNoListHas();

        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(permit));
    }

    /** Such an arm knows its publishers by the unit, and a unit that it does not list says nothing. */
    @Test
    void anArmThatKeepsItsUnitsLeavesOneThatItDoesNotList() {
        assertTrue(places.starts(permit, () -> true));
        fixture.runtime.isUnitKept = true;

        passOverABuildThatNoListHas();

        assertEquals("publishing", rowOf(held).state());
    }

    /** A worker can die between the mark and the start, so the publisher that is here may start. No other one is made. */
    @Test
    void aMarkedPublisherThatIsHereMayStartAndNoOtherOneIsMade() {
        assertTrue(places.starts(permit, () -> true));

        recover();

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals(List.of(true), fixture.runtime.marks);
        assertEquals(List.of(false), fixture.runtime.mayBeMade);
    }

    /** A worker from before the mark says nothing about a start, and a second publisher could push a second time. */
    @Test
    void aPublicationOfAnOlderWorkerWhosePublisherIsGoneIsNotRepeated() throws SQLException {
        execute("UPDATE runworker.work_run SET permit_issued_at=NULL WHERE run_id=?", held.runId());
        assertEquals(Optional.of(new Chosen(Place.DISK, true)), places.of(permit));
        fixture.runtime.isPublisherGone = true;

        recover();

        assertNobodyKnows();
    }

    @Test
    void aPublicationOfAnOlderWorkerWhosePublisherIsHereGoesOn() throws SQLException {
        execute("UPDATE runworker.work_run SET permit_issued_at=NULL WHERE run_id=?", held.runId());

        recover();

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals(List.of(true), fixture.runtime.marks);
        assertEquals(List.of(false), fixture.runtime.mayBeMade);
    }

    /** Its container was made and never started, and its disk is cut since. No link to the store was needed for this answer. */
    @Test
    void aPublisherThatIsOnlyReadAndNeverStartedDoesNotBlameTheStore() {
        assertEquals(Place.DISK, places.once(held.runId(), () -> Place.DISK));
        fixture.runtime.isWhole = false;
        fixture.runtime.publisher = mayStart -> "{\"event\":\"failed\",\"cause\":\"PUBLICATION_CANCELLED\",\"detail\":\"TEST\"}";

        recover();

        assertEquals("ready", rowOf(held).state());
        assertEquals(List.of(), fixture.runtime.marks, "nothing may start it");
        assertTrue(declined.unreported().contains(
                FakeDeclinedPermits.reportOf(permit, RunWorkStoreUnavailable.PUBLISHER_NOT_READY)));
    }

    @Test
    void onlyTheOwnerStartsAPublisherOfTheDisk() {
        assertFalse(places.starts(later(permit), () -> true), "one delivery gets several permits");
        assertFalse(places.starts(permitOf(held), () -> true));

        assertEquals(Optional.empty(), places.of(permit));
    }
}
