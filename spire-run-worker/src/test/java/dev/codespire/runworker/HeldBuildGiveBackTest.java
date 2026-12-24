package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.UnitNotStartedException;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A claimed permit whose publisher could not get the build from its store, on the real tables: the build waits again. */
@QuarkusTest
class HeldBuildGiveBackTest extends HeldBuildCase {
    private static final String SILENT = failed("STORE_UNAVAILABLE");

    private final List<UUID> takenBack = new ArrayList<>();
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    private static String failed(String cause) {
        return "{\"event\":\"failed\",\"cause\":\"" + cause + "\",\"detail\":\"TEST\"}";
    }

    @BeforeEach
    void aBuildWithAPermit() {
        fixture.runtime.takesBack = takenBack::add;
        fixture.runtime.publisher = mayStart -> SILENT;
        held = fixture.waiting();
        permit = permitOf(held);
    }

    private List<RunWorkStoreUnavailable> reports() {
        return fixture.reported.stream().filter(RunWorkStoreUnavailable.class::isInstance)
                .map(RunWorkStoreUnavailable.class::cast).filter(report -> report.runId().equals(held.runId())).toList();
    }

    private long publications() {
        return fixture.events.stream().filter(event -> event.startsWith("published")).count();
    }

    private void assertWaitsAgain(RunCommand.PublishWorkRun returned) {
        assertEquals("ready", rowOf(held).state());
        assertEquals(FakeDeclinedPermits.reportOf(returned), reports().getLast());
        assertTrue(declined.isDeclined(returned));
    }

    @Test
    void aSilentStoreGivesThePermitBackAndTheNextOnePublishes() {
        fixture.builds.publish(permit);

        assertWaitsAgain(permit);
        assertEquals(1, reports().size());
        assertEquals(List.of(permit.permit().deliveryAttemptId()), takenBack);

        fixture.builds.publish(permit);
        assertEquals(1, publications(), "the same permit again publishes nothing");

        fixture.runtime.publisher = mayStart -> HeldBuildFixture.PUSHED;
        fixture.builds.publish(later(permit));
        assertEquals(2, publications());
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** A crash between the two must leave a build that the next permit can publish. */
    @Test
    void theRowIsReadyBeforeTheArmIsAsked() {
        List<String> seen = new ArrayList<>();
        fixture.runtime.takesBack = attempt -> seen.add(rowOf(held).state() + " " + declined.isDeclined(permit));

        fixture.builds.publish(permit);

        assertEquals(List.of("ready true"), seen);
    }

    private void theArmRefuses() {
        fixture.runtime.takesBack = attempt -> {
            throw new IllegalStateException("TEST cluster refused");
        };
    }

    /** The next permit has the same delivery, so the arm would only read the old end again. */
    @Test
    void whatTheArmKeptGoesBeforeTheNextPermitIsClaimed() {
        theArmRefuses();
        fixture.builds.publish(permit);
        assertWaitsAgain(permit);
        List<String> seen = new ArrayList<>();
        fixture.runtime.takesBack = attempt -> seen.add(attempt + " " + rowOf(held).state());
        fixture.runtime.publisher = mayStart -> HeldBuildFixture.PUSHED;

        fixture.builds.publish(later(permit));

        assertEquals(List.of(permit.permit().deliveryAttemptId() + " ready"), seen);
        assertEquals(2, publications());
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    @Test
    void aPermitIsNotClaimedWhileTheArmKeepsTheLastOne() {
        theArmRefuses();
        fixture.builds.publish(permit);

        fixture.builds.publish(later(permit));

        assertWaitsAgain(later(permit));
        assertEquals(2, reports().size());
        assertEquals(1, publications(), "the second permit reached no publisher");
    }

    /** The report brings the next permit, and that one is lost while this thread has the build in hand. */
    @Test
    void theReportWaitsUntilTheArmIsDone() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch isDone = new CountDownLatch(1);
        fixture.runtime.takesBack = attempt -> {
            asked.countDown();
            HeldBuildFixture.await(isDone);
        };
        Future<?> publishing = threads.submit(() -> fixture.builds.publish(permit));
        try {
            HeldBuildFixture.await(asked);
            assertTrue(declined.isDeclined(permit), "the row is committed already");

            fixture.builds.flushResults();

            assertEquals(List.of(), reports());
        } finally {
            isDone.countDown();
        }
        publishing.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(FakeDeclinedPermits.reportOf(permit)), reports());
    }

    @Test
    void aStopWins() {
        fixture.runtime.duringPublication = () -> claims.claim(held.runId(), RunDispatcher.CANCEL_SLOT);

        fixture.builds.publish(permit);

        assertEquals("CANCELLED", failureOf(held).cause());
        assertEquals(List.of(), reports());
        assertEquals(List.of(), takenBack);
    }

    @Test
    void aRevokedBuildIsNotGivenBack() {
        fixture.runtime.duringPublication = () -> runs.revoke(new RunCommand.HoldWorkRun(held.runId(), held.work()));

        fixture.builds.publish(permit);

        assertEquals("CANCELLED", failureOf(held).cause());
        assertEquals(List.of(), reports());
    }

    /** Then the mark on the unit is the other permit's, or its publisher may have pushed. */
    @Test
    void aBuildThatIsNoLongerPublishedWithThisPermitTakesNothingBack() {
        fixture.runtime.duringPublication = this::anotherPermitHasTheBuild;

        fixture.builds.publish(permit);

        assertEquals("publishing", rowOf(held).state());
        assertEquals(List.of(), takenBack);
        assertEquals(List.of(), reports());
    }

    private void anotherPermitHasTheBuild() {
        try {
            execute("UPDATE runworker.work_run SET permit_id=gen_random_uuid() WHERE run_id=?", held.runId());
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** With a link only a stop, or a stop that could not be read, keeps a publisher from its start. */
    @Test
    void aPublisherThatWasNotAllowedToStartIsAnEnd() {
        fixture.runtime.publisher = mayStart -> failed("PUBLICATION_CANCELLED");

        fixture.builds.publish(permit);

        assertEquals("CANCELLED", failureOf(held).cause());
        assertEquals(List.of(), takenBack);
        assertEquals(List.of(), reports());
    }

    /** Only this one cause says that nothing was pushed. */
    @Test
    void everyOtherEndStaysAnEnd() {
        for (String cause : List.of("PUBLICATION_UNKNOWN", "CHECKPOINT_MISSING", "PUBLISHER_FAILED")) {
            held = fixture.waiting();
            fixture.runtime.publisher = mayStart -> failed(cause);

            fixture.builds.publish(permitOf(held));

            assertEquals("PUBLISHER_FAILED", failureOf(held).cause(), cause);
            assertEquals(List.of(), reports(), cause);
        }
        assertEquals(List.of(), takenBack);
    }

    /** The arm adds its own cause when it could not read the end, and then the publisher may have pushed after all. */
    @Test
    void aSilentStoreWithAnEndThatNobodyReadIsNotGivenBack() {
        fixture.runtime.publisher = mayStart -> SILENT + "\n" + failed("PUBLICATION_UNKNOWN");

        fixture.builds.publish(permit);

        assertEquals("PUBLISHER_FAILED", failureOf(held).cause());
        assertEquals(List.of(), reports());
        assertEquals(List.of(), takenBack);
    }

    @Test
    void anArmThatTakesNothingBackEndsThePublicationAsBefore() {
        fixture.runtime.takesBack = null;

        fixture.builds.publish(permit);

        assertEquals("PUBLISHER_FAILED", failureOf(held).cause());
        assertTrue(failureOf(held).detail().contains("STORE_UNAVAILABLE"), failureOf(held).detail());
    }

    @Test
    void aPermitThatIsNotBeingPublishedIsNotGivenBack() {
        assertFalse(declined.giveBack(permit), "nobody claimed it");
        assertTrue(publications.claim(permit));
        RunCommand.PublishWorkRun other = permitOf(held);

        assertFalse(declined.giveBack(other), "another delivery has the build");

        assertEquals("publishing", rowOf(held).state());
        assertFalse(declined.isDeclined(other));
    }

    // ---- no link can be made

    private void noLink() {
        fixture.linkFailure = UnitNotStartedException.runtime("the build store's link could not be made (TEST)");
    }

    /** An earlier call may have started a publisher that pushed: that must be found out before anything else. */
    @Test
    void aPublisherThatPushedIsReadWithoutALink() {
        noLink();
        List<Boolean> mayStart = new ArrayList<>();
        fixture.runtime.publisher = asked -> {
            mayStart.add(asked);
            return HeldBuildFixture.PUSHED;
        };

        fixture.builds.publish(permit);

        RunResult.RunFinished finished = assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals("refs/heads/spire/TEST-build", finished.pushedRef());
        assertEquals(List.of(false), mayStart, "a publisher without its build must never start");
    }

    @Test
    void withNoPublisherAndNoLinkThePermitGoesBack() {
        noLink();
        fixture.runtime.publisher = mayStart -> failed("PUBLICATION_CANCELLED");

        fixture.builds.publish(permit);

        assertWaitsAgain(permit);
    }

    @Test
    void aStoppedBuildWithNoLinkIsCancelled() {
        noLink();
        fixture.runtime.publisher = mayStart -> failed("PUBLICATION_CANCELLED");
        fixture.runtime.duringPublication = () -> claims.claim(held.runId(), RunDispatcher.CANCEL_SLOT);

        fixture.builds.publish(permit);

        assertEquals("CANCELLED", failureOf(held).cause());
        assertEquals(List.of(), reports());
    }
}
