package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.runworker.PublicationPlaces.Place;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the clean-up pass of a worker does for builds that only a build store has, and what it leaves alone. */
@QuarkusTest
class HeldPassWithoutUnitTest extends HeldBuildCase {
    private final List<UUID> removed = new CopyOnWriteArrayList<>();
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aBuildThatOnlyTheStoreHas() {
        held = fixture.waiting();
        permit = permitOf(held);
        fixture.runtime.isUnitKept = false;
        fixture.runtime.isListed = false;
        fixture.runtime.isWhole = false;
        fixture.runtime.takesBack = removed::add;
        ((FakeStoredBuilds) fixture.builds.stored).isConfirmed = true;
    }

    private void isGivenBack() {
        assertTrue(publications.claim(permit));
        assertTrue(declined.giveBack(permit, null));
    }

    private void passOverTheLeft() {
        new LeftPublishers(fixture.builds, fixture.runtime).remove();
    }

    /** No list has it, so without its row it would stay 'publishing' until the permit ends, and the item would stop. */
    @Test
    void aPublicationThatWasCutIsRecovered() {
        assertTrue(publications.claim(permit));
        places.once(held.runId(), () -> Place.STORE);
        leases.preserve(held.runId());

        fixture.builds.recover();

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** A publisher without a link finds nothing, and nothing was started, so nobody has to ask what was pushed. */
    @Test
    void withoutALinkAPublicationThatNeverBeganIsGivenBack() {
        fixture.runtime.isPublisherGone = true;
        fixture.runtime.publisher = mayStart -> "{\"event\":\"failed\",\"cause\":\"PUBLICATION_CANCELLED\",\"detail\":\"TEST\"}";
        fixture.linkFailure = UnitNotStartedException.runtime("the build store's link could not be made (TEST)");

        fixture.builds.publish(permit);

        assertEquals("ready", rowOf(held).state());
        assertTrue(declined.isDeclined(permit));
    }

    /** A cut disk says nothing about a publication that was to read the store. */
    @Test
    void aPublicationFromTheStoreStartsAlsoWithACutDisk() {
        assertTrue(publications.claim(permit));
        places.once(held.runId(), () -> Place.STORE);
        leases.preserve(held.runId());

        fixture.builds.recover();

        assertEquals(List.of(true), fixture.runtime.marks);
    }

    @Test
    void whatIsLeftOfACheckThatWasCutIsRemoved() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        verifies.claim(check);

        fixture.checks.recover();

        assertTrue(fixture.runtime.removals.contains(check.attemptId()));
        assertEquals(List.of(), owedChecks(held));
    }

    @Test
    void anArmThatKeepsItsUnitsIsNotAskedForPublishersThatWereLeft() {
        isGivenBack();
        fixture.runtime.isUnitKept = true;

        passOverTheLeft();

        assertEquals(List.of(), removed);
    }

    @Test
    void aPublisherOnAnotherArmIsLeftToItsWorker() throws SQLException {
        isGivenBack();
        execute("UPDATE runworker.work_run SET held_by='KUBERNETES' WHERE run_id=?", held.runId());

        passOverTheLeft();

        assertEquals(List.of(), removed);
    }

    @Test
    void aStoppingWorkerRemovesNoPublisher() {
        isGivenBack();
        fixture.builds.registry.stop();

        passOverTheLeft();

        assertEquals(List.of(), removed);
    }

    /** The next pass sends the next reports, so this one has an end. */
    @Test
    void aPassThatTookItsTimeRemovesNoFurtherPublisher() {
        isGivenBack();
        fixture.builds.stored.passLimit = Duration.ZERO;

        passOverTheLeft();

        assertEquals(List.of(), removed);
    }

    /** The next permit takes the same lock, so its publisher cannot be the one that goes. */
    @Test
    void aRemovalWaitsForWhoeverHasTheBuild() throws Exception {
        isGivenBack();
        Future<?> pass;
        try (LockHolder next = new LockHolder(held)) {
            pass = threads.submit(this::passOverTheLeft);
            until(() -> next.waiting() == 1 || !removed.isEmpty());
            assertEquals(List.of(), removed);
        }
        pass.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(permit.permit().deliveryAttemptId()), removed);
    }

    /** In a fixed order one publisher whose removal fails would hold up the same others for ever. */
    @Test
    void thePublishersThatWereLeftChangeTheirPlaces() {
        for (int build = 0; build < 5; build++) {
            RunCommand.PublishWorkRun other = permitOf(fixture.waiting());
            assertTrue(publications.claim(other));
            assertTrue(declined.giveBack(other, null));
        }
        Set<List<DeclinedPermits.Left>> orders = new HashSet<>();
        for (int pass = 0; pass < 20; pass++) {
            orders.add(declined.leftOn("DOCKER").stream().filter(left -> fixture.ids.contains(left.runId())).toList());
        }
        assertTrue(orders.size() > 1, "the same order in each pass");
    }

    /** A removal can take minutes, and the orchestrator waits for a result only while its permit lives. */
    @Test
    void aResultOfThisPassIsSentBeforeAPublisherIsRemoved() {
        isGivenBack();
        RunCommand.ExecuteWorkRun stopped = fixture.waiting();
        claims.claim(stopped.runId(), RunDispatcher.CANCEL_SLOT);
        List<Boolean> wasSent = new CopyOnWriteArrayList<>();
        fixture.runtime.takesBack = attempt -> wasSent.add(fixture.reported.stream().anyMatch(
                result -> result instanceof RunResult.RunFailed && result.runId().equals(stopped.runId())));

        fixture.builds.recover();

        assertEquals(List.of(true), wasSent);
    }

    @Test
    void publishersThatCannotBeReadDoNotEndThePass() {
        fixture.builds.declined = new FakeDeclinedPermits() {
            @Override List<Left> leftOn(String arm) {
                throw new IllegalStateException("TEST the list could not be read");
            }
        };

        assertDoesNotThrow(fixture.builds::recover);
    }

    /** There a hold finds the build in the list or not at all. */
    @Test
    void anArmThatKeepsItsUnitsCancelsNothingThatItDoesNotList() {
        fixture.runtime.isUnitKept = true;

        fixture.builds.hold(new RunCommand.HoldWorkRun(held.runId(), held.work()));

        assertEquals(List.of(), fixture.runtime.cancelled);
    }
}
