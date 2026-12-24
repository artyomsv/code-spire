package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runworker.PublicationPlaces.Chosen;
import dev.codespire.runworker.PublicationPlaces.Place;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a recovery makes of a publication that was cut, on an arm that keeps no mark: the row says where the publisher read
 * and that it was started. A publisher that may have pushed is never made twice.
 */
@QuarkusTest
class HeldPublicationRecoveryTest extends HeldBuildCase {
    private static final String CANCELLED = "{\"event\":\"failed\",\"cause\":\"PUBLICATION_CANCELLED\",\"detail\":\"TEST\"}";

    @Inject
    HeldObjects objects;

    private final List<Boolean> mayStart = new ArrayList<>();
    private final List<String> inHand = new ArrayList<>();
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aClaimedPermit() {
        held = fixture.waiting();
        permit = permitOf(held);
        fixture.runtime.isUnitKept = false;
        fixture.runtime.takesBack = attempt -> { };
        fixture.runtime.publisher = allowed -> {
            mayStart.add(allowed);
            inHand.addAll(fixture.builds.hand.names());
            return HeldBuildFixture.PUSHED;
        };
        assertTrue(publications.claim(permit));
    }

    private void cutAfter(Place place) {
        assertEquals(place, places.once(held.runId(), () -> place));
    }

    private void recover() {
        new HeldPublication(fixture.builds, fixture.runtime).publish(rowOf(held), new RunHandle(held.runId(), held.runId()));
    }

    private void assertPublished(boolean wasAllowedToStart) {
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals(List.of(wasAllowedToStart), mayStart);
    }

    private void assertNobodyKnows() {
        assertEquals("PUBLISHER_FAILED", failureOf(held).cause());
        assertTrue(failureOf(held).detail().contains("PUBLICATION_UNKNOWN"), failureOf(held).detail());
        assertNull(failureOf(held).facts().pushed(), "the page must not say that nothing was pushed");
    }

    @Test
    void aDrainWaitsForARecoveryThatPublishes() {
        recover();

        assertEquals(List.of(held.runId()), inHand);
    }

    @Test
    void aPublicationThatChoseNoPlaceStarts() {
        fixture.runtime.isWhole = false;

        recover();

        assertPublished(true);
    }

    @Test
    void aPublisherOfTheStoreThatWasNeverStartedStartsAndIsMarked() {
        cutAfter(Place.STORE);

        recover();

        assertPublished(true);
        assertEquals(List.of(true), fixture.runtime.marks);
        assertEquals(Optional.of(new Chosen(Place.STORE, true)), places.of(permit));
    }

    @Test
    void aPublisherOfTheStoreThatWasStartedIsOnlyRead() {
        cutAfter(Place.STORE);
        assertTrue(places.starts(permit));

        recover();

        assertPublished(false);
        assertEquals(List.of(), fixture.runtime.marks);
    }

    @Test
    void aStartedPublisherThatIsGoneIsNeverMadeAgain() {
        cutAfter(Place.STORE);
        assertTrue(places.starts(permit));
        fixture.runtime.isPublisherGone = true;

        recover();

        assertNobodyKnows();
        assertEquals(List.of(), mayStart, "the arm was not asked to publish");
    }

    /** It can go between the question and the look at it. */
    @Test
    void aStartedPublisherThatGoesWhileItIsReadIsNeverMadeAgain() {
        cutAfter(Place.STORE);
        assertTrue(places.starts(permit));
        fixture.runtime.publisher = allowed -> {
            fixture.runtime.isPublisherGone = true;
            return CANCELLED;
        };

        recover();

        assertNobodyKnows();
    }

    /** The mark is written right before the start, so a worker can die between the two. */
    @Test
    void aMarkedPublisherThatNeverStartedGivesThePermitBack() {
        cutAfter(Place.STORE);
        assertTrue(places.starts(permit));
        fixture.runtime.publisher = allowed -> CANCELLED;

        recover();

        assertEquals("ready", rowOf(held).state());
        assertTrue(declined.isDeclined(permit));
    }

    @Test
    void aWholeDiskIsPublishedAsBefore() {
        cutAfter(Place.DISK);

        recover();

        assertPublished(true);
    }

    @Test
    void aPublisherOfADiskThatIsCutIsOnlyRead() {
        cutAfter(Place.DISK);
        fixture.runtime.isWhole = false;

        recover();

        assertPublished(false);
    }

    @Test
    void aDiskThatIsCutWithItsStartedPublisherIsNeverPublishedFromTheStore() {
        cutAfter(Place.DISK);
        assertTrue(places.starts(permit));
        fixture.runtime.isWhole = false;
        fixture.runtime.isPublisherGone = true;

        recover();

        assertNobodyKnows();
        assertEquals(List.of(), mayStart);
    }

    /** An arm with a mark of its own asks for none of this. */
    @Test
    void theRowOfAnotherArmIsNotRead() {
        cutAfter(Place.STORE);
        assertTrue(places.starts(permit));
        fixture.runtime.isUnitKept = true;
        fixture.runtime.isPublisherGone = true;

        recover();

        assertPublished(true);
    }

    // ---- the row itself

    @Test
    void thePlaceIsChosenOnce() {
        assertEquals(Optional.empty(), places.of(permit));
        cutAfter(Place.DISK);

        assertEquals(Place.DISK, places.once(held.runId(), () -> {
            throw new AssertionError("the place is known already");
        }));
        assertEquals(Optional.of(new Chosen(Place.DISK, false)), places.of(permit));
    }

    @Test
    void onlyTheOwnerOfThePublicationStarts() {
        cutAfter(Place.STORE);

        assertFalse(places.starts(later(permit)), "one delivery gets several permits");
        assertFalse(places.starts(permitOf(held)));
        assertEquals(Optional.empty(), places.of(later(permit)));
        assertEquals(Optional.of(new Chosen(Place.STORE, false)), places.of(permit));
    }

    @Test
    void theNextPermitChoosesAgain() {
        cutAfter(Place.STORE);
        assertTrue(places.starts(permit));
        assertTrue(declined.giveBack(permit));
        assertThrows(IllegalStateException.class, () -> places.once(fixture.waiting().runId(), () -> Place.STORE),
                "nobody publishes this one");

        assertTrue(publications.claim(later(permit)));

        assertEquals(Optional.empty(), places.of(later(permit)));
        cutAfter(Place.DISK);
    }

    /** Its worker died after the report. The ended container still holds the forge credential, and no other permit may come. */
    @Test
    void thePublisherOfAPermitThatWasGivenBackIsRemovedByALaterPass() {
        List<UUID> removed = new ArrayList<>();
        fixture.runtime.takesBack = removed::add;
        assertTrue(declined.giveBack(permit));

        fixture.builds.recover();

        assertEquals(List.of(permit.permit().deliveryAttemptId()), removed);
        fixture.builds.recover();
        assertEquals(1, removed.size(), "its row left the pass");
    }

    /** The next pass sends the next answers, so a daemon that is silent must not hold this one up for each build. */
    @Test
    void aPassEndsAtTheFirstPublisherThatStays() {
        List<UUID> asked = new ArrayList<>();
        fixture.runtime.takesBack = attempt -> {
            asked.add(attempt);
            throw new IllegalStateException("TEST daemon refused");
        };
        assertTrue(declined.giveBack(permit));
        RunCommand.PublishWorkRun other = permitOf(fixture.waiting());
        assertTrue(publications.claim(other));
        assertTrue(declined.giveBack(other));

        new LeftPublishers(fixture.builds, fixture.runtime).remove();

        assertEquals(1, asked.size());
    }

    /** It may push now, or has pushed and nobody wrote it down. */
    @Test
    void aPassLeavesThePublisherOfAClaimedPermit() {
        List<UUID> removed = new ArrayList<>();
        fixture.runtime.takesBack = removed::add;

        new LeftPublishers(fixture.builds, fixture.runtime).remove();

        assertEquals(List.of(), removed);
    }

    /** A thread of the permit that was given back must not take the next one of the same delivery back too. */
    @Test
    void aLateGiveBackDoesNotTakeTheNextPermit() {
        assertTrue(declined.giveBack(permit));
        assertTrue(publications.claim(later(permit)));

        assertFalse(declined.giveBack(permit));

        assertEquals("publishing", rowOf(held).state());
    }

    @Test
    void onlyAConfirmedBuildOfThisArmIsKeptByTheStore() throws SQLException {
        assertFalse(objects.isKeptBy(held.runId(), RuntimeType.DOCKER));
        execute("UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',data_key='TEST'::bytea,"
                + "stored_at=now(),stored_bytes=1 WHERE run_id=?", held.runId());

        assertTrue(objects.isKeptBy(held.runId(), RuntimeType.DOCKER));
        assertFalse(objects.isKeptBy(held.runId(), RuntimeType.KUBERNETES));
        assertFalse(objects.isKeptBy("TEST-" + UUID.randomUUID(), RuntimeType.DOCKER));
        execute("UPDATE runworker.work_run SET released_at=now() WHERE run_id=?", held.runId());
        assertFalse(objects.isKeptBy(held.runId(), RuntimeType.DOCKER));
    }
}
