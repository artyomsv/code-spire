package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runworker.PublicationPlaces.Place;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A worker died after it chose the disk and before the mark, and then the containers of the build were pruned. No publisher
 * ran, and the store still has the build.
 */
@QuarkusTest
class HeldUnstartedPublicationTest extends HeldBuildCase {
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aPublicationThatWasCutBeforeItsStart() {
        held = fixture.waiting();
        permit = permitOf(held);
        fixture.runtime.isUnitKept = false;
        fixture.runtime.takesBack = attempt -> { };
        fixture.runtime.isWhole = false;
        fixture.runtime.isPublisherGone = true;
        assertTrue(publications.claim(permit));
        assertEquals(Place.DISK, places.once(held.runId(), () -> Place.DISK));
    }

    private void recover() {
        new HeldPublication(fixture.builds, fixture.runtime).publish(rowOf(held), new RunHandle(held.runId(), held.runId()));
    }

    private void assertNoPublisherWasAskedFor() {
        assertEquals(List.of(), fixture.runtime.mayBeMade);
        assertNull(rowOf(held).terminal());
    }

    @Test
    void theNextPermitMayPublishTheBuild() {
        recover();

        assertNoPublisherWasAskedFor();
        assertEquals("ready", rowOf(held).state());
        assertTrue(declined.isDeclined(permit));
        assertTrue(declined.unreported().contains(
                FakeDeclinedPermits.reportOf(permit, RunWorkStoreUnavailable.PUBLISHER_NOT_READY)), "nobody asked the store");
        assertTrue(publications.claim(later(permit)));
    }

    /** A thread of the last worker marked it after this worker had read the row. The next recovery reads the mark. */
    @Test
    void aMarkThatComesMeanwhileKeepsTheClaim() {
        fixture.runtime.beforeThePublisherIsLookedFor = () -> assertTrue(places.starts(permit, () -> true));

        recover();

        assertNoPublisherWasAskedFor();
        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(permit));
    }
}
