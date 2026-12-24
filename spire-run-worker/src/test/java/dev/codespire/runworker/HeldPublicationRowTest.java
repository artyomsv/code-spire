package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.runworker.PublicationPlaces.Chosen;
import dev.codespire.runworker.PublicationPlaces.Place;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the row of a publication lets nobody write or read: its place and its mark belong to one permit. */
@QuarkusTest
class HeldPublicationRowTest extends HeldBuildCase {
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aClaimedPermit() {
        held = fixture.waiting();
        permit = permitOf(held);
        assertTrue(publications.claim(permit));
    }

    private RunCommand.PublishWorkRun ofAnotherDelivery() {
        WorkPublicationPermit own = permit.permit();
        return permit.withPermit(new WorkPublicationPermit(own.work(), UUID.randomUUID(), own.head(), own.issuedAt(),
                own.expiresAt(), own.protectedPaths()));
    }

    @Test
    void anotherDeliveryOfTheSameMomentHasNoPlaceAndNoMark() {
        places.once(held.runId(), () -> Place.STORE);

        assertEquals(Optional.empty(), places.of(ofAnotherDelivery()));
        assertFalse(places.starts(ofAnotherDelivery()));
    }

    /** Two workers can observe one permit. The second one must read where the first one reads. */
    @Test
    void thePlaceThatWasWrittenMeanwhileWins() {
        Place chosen = places.once(held.runId(), () -> {
            places.once(held.runId(), () -> Place.DISK);
            return Place.STORE;
        });

        assertEquals(Place.DISK, chosen);
        assertEquals(Optional.of(new Chosen(Place.DISK, false)), places.of(permit));
    }

    @Test
    void aBuildThatWaitsAgainHasNoPlaceToReadAndCannotBeMarked() {
        places.once(held.runId(), () -> Place.STORE);
        assertTrue(declined.giveBack(permit));

        assertThrows(IllegalStateException.class, () -> places.once(held.runId(), () -> Place.STORE));
        assertFalse(places.starts(permit));
    }

    /** It wrote no time of the permit, and its publications go on after the upgrade. */
    @Test
    void theClaimOfAnOlderWorkerCanBeGivenBack() throws SQLException {
        execute("UPDATE runworker.work_run SET permit_issued_at=NULL WHERE run_id=?", held.runId());

        assertTrue(declined.giveBack(permit));

        assertEquals("ready", rowOf(held).state());
    }

    @Test
    void theTableTakesNoOtherPlaceAndNoMarkWithoutOne() {
        assertThrows(SQLException.class,
                () -> execute("UPDATE runworker.work_run SET publish_from='TEST' WHERE run_id=?", held.runId()));
        assertThrows(SQLException.class,
                () -> execute("UPDATE runworker.work_run SET publisher_started_at=now() WHERE run_id=?", held.runId()));
    }
}
