package dev.codespire.runworker;

import static dev.codespire.contract.event.RunWorkStoreUnavailable.PUBLISHER_IMAGE_PULL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand.ExecuteWorkRun;
import dev.codespire.contract.command.RunCommand.HoldWorkRun;
import dev.codespire.contract.command.RunCommand.PublishWorkRun;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.runtime.PublisherImages.Presence;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Preflight and recovery for held builds whose publisher image can be pruned. */
@QuarkusTest
class StoredPublisherImageTest extends StoredPublisherImageCase {
    @Test
    void sixMinutesOfWaitingLeaveTheLaneFreeAndOnlyAFreshClaimPublishes() throws Exception {
        RunResult.RunWorkReady ready = rowOf(build).ready();
        returned(first);
        until(() -> !fetched.isEmpty());
        PublishWorkRun current = first;
        for (int minute = 1; minute <= 6; minute++) {
            current = nextMinute(current);
            returned(current);
        }
        assertFalse(first.permit().validAt(deliveryClock.instant()));
        assertEquals(ready, rowOf(build).ready());
        assertEquals(List.of(rowOf(build).unit().publisher().image()), fetched);
        assertTrue(fixture.events.isEmpty());
        assertTrue(fixture.reported.stream().allMatch(RunWorkStoreUnavailable.class::isInstance));
        unrelatedDelivery();
        release.countDown();
        until(background::isEmpty);
        worker.publish(first);
        worker.publish(current);
        worker.publish(expired());
        assertEquals("ready", rowOf(build).state());
        PublishWorkRun fresh = later(current);
        worker.publish(fresh);
        worker.publish(fresh);
        assertEquals(ready.head(), rowOf(build).permit().permit().head());
        assertEquals(fresh, rowOf(build).permit());
        RunResult.RunFinished done = assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals(ready.tokenUsage(), done.tokenUsage());
        assertEquals(List.of(true, true), host.marks); // One unrelated delivery and this one.
        assertEquals(1, fetched.size());
    }

    private PublishWorkRun expired() {
        WorkPublicationPermit permit = first.permit();
        Instant end = Instant.now().minusSeconds(600);
        return first.withPermit(new WorkPublicationPermit(permit.work(), permit.deliveryAttemptId(), permit.head(),
                end.minus(Duration.ofMinutes(5)), end, permit.protectedPaths()));
    }

    private void unrelatedDelivery() throws Exception {
        ExecuteWorkRun other = fixture.waiting();
        host.isWhole = true;
        threads.submit(() -> worker.publish(permitOf(other))).get(5, TimeUnit.SECONDS);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(other).terminal());
        host.isWhole = false;
    }

    @Test
    void aWholeDiskSkipsPreflightButAllowsTheStorePublisherToPull() {
        host.isWhole = true;
        worker.publish(first);
        assertTrue(inspected.isEmpty());
        assertEquals(1, publisherCalls);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    @Test
    void losingTheDiskBeforeClaimReturnsThePermitWhenTheImageIsMissing() {
        host.isWhole = true;
        pruned = true;
        worker.publications = new WorkPublicationClaims() {
            @Override boolean claim(PublishWorkRun request, PermitTries tries) {
                StoredPublisherImageTest.this.host.isWhole = false;
                return publications.claim(request, tries);
            }
        };
        worker.publish(first);
        assertTrue(inspected.isEmpty());
        assertEquals(1, publisherCalls);
        assertTrue(declined.isDeclined(first));
        assertEquals("ready", rowOf(build).state());
        assertTrue(host.marks.isEmpty());
    }

    @Test
    void aPermitOutsideTheWorkerClockStillReachesDatabaseEligibility() {
        worker.publish(expired());
        assertEquals(List.of("TEST-image"), inspected);
        assertTrue(worker.pulls.current(first, "TEST-image").isEmpty());
        assertTrue(fetched.isEmpty());
        assertEquals("ready", rowOf(build).state());
    }

    @Test
    void anotherWorkerRetriesTheExactDeclineUntilAccepted() {
        worker.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                fixture.reported.add(result);
                return false;
            }
        };
        worker.publish(first);
        RunWorkStoreUnavailable expected = FakeDeclinedPermits.reportOf(first, PUBLISHER_IMAGE_PULL);
        assertEquals(List.of(expected), fixture.reported);
        HeldBuildFixture restarted = new HeldBuildFixture(runs, verifies, host);
        restarted.builds.declined = declined;
        restarted.builds.answers.sendOf(first.runId());
        restarted.builds.answers.sendOf(first.runId());
        assertEquals(List.of(expected), restarted.reported);
        assertTrue(declined.unreported(UnsentRows.of(List.of(first.runId()))).isEmpty());
    }

    @Test
    void aReplacementBetweenClaimAndReloadCannotBePublishedByTheOldHandler() {
        host.presence = Presence.PRESENT;
        PublishWorkRun replacement = later(first);
        worker.publications = new WorkPublicationClaims() {
            @Override boolean claim(PublishWorkRun request, PermitTries tries) {
                assertTrue(publications.claim(request, tries));
                assertTrue(declined.giveBackUnstarted(request));
                assertTrue(publications.claim(replacement));
                return true;
            }
        };
        worker.publish(first);
        assertEquals(replacement, rowOf(build).permit());
        assertEquals("publishing", rowOf(build).state());
        assertEquals(0, publisherCalls);
        assertTrue(host.marks.isEmpty());
    }

    @Test
    void aFreshPermitObservesItsExistingPublisherEvenAfterTheTagWasPruned() {
        host.isPublisherGone = false;
        host.isPublisherHere = true;
        worker.publish(first);
        assertEquals(first, rowOf(build).permit());
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals(1, publisherCalls);
        assertTrue(host.marks.isEmpty());
        assertTrue(inspected.isEmpty());
        assertTrue(fetched.isEmpty());
    }

    @Test
    void cancellationDuringInspectionPreventsReservationAndDecline() {
        inspecting = () -> assertTrue(claims.claim(build.runId(), RunDispatcher.CANCEL_SLOT));
        worker.publish(first);
        assertEquals(List.of("TEST-image"), inspected);
        assertEquals("ready", rowOf(build).state());
        assertFalse(declined.isDeclined(first));
        assertTrue(worker.pulls.current(first, "TEST-image").isEmpty());
        assertTrue(fetched.isEmpty());
        assertEquals(0, publisherCalls);
    }

    @Test
    void aClaimThatWinsDuringInspectionPreventsDeclineAndFetch() {
        inspecting = () -> assertTrue(publications.claim(first));
        worker.publish(first);
        assertEquals("publishing", rowOf(build).state());
        assertFalse(declined.isDeclined(first));
        assertTrue(fetched.isEmpty());
        assertTrue(host.marks.isEmpty());
    }

    @Test
    void cancellationAndRevocationDuringThePullBarTheNextPermit() throws Exception {
        returned(first);
        ExecuteWorkRun revoked = fixture.waiting();
        PublishWorkRun second = permitOf(revoked);
        worker.publish(second);
        until(() -> !fetched.isEmpty());
        claims.claim(build.runId(), RunDispatcher.CANCEL_SLOT);
        runs.revoke(new HoldWorkRun(revoked.runId(), revoked.work()));
        release.countDown();
        until(background::isEmpty);
        worker.publish(later(first));
        worker.publish(later(second));
        assertTrue(host.marks.isEmpty());
        assertEquals(1, fetched.size());
    }

    @Test
    void aPresentImageCannotOverrideARefusedClaim() {
        host.presence = Presence.PRESENT;
        inspecting = () -> runs.revoke(new HoldWorkRun(build.runId(), build.work()));
        worker.publish(first);
        assertEquals(1, inspected.size());
        assertTrue(fetched.isEmpty());
        assertTrue(host.marks.isEmpty());
        assertEquals("ready", rowOf(build).state());
        assertFalse(declined.isDeclined(first));
    }

    @Test
    void aPruneAfterInspectionReturnsOnlyAnUnstartedPermit() {
        host.presence = Presence.PRESENT;
        pruned = true;
        worker.publish(first);
        assertFalse(LiveSecrets.holds(build.runId() + WorkRunWorker.PUBLICATION_SECRETS));
        assertEquals("ready", rowOf(build).state());
        assertTrue(declined.isDeclined(first));
        assertTrue(fetched.isEmpty());
        assertTrue(host.marks.isEmpty());
    }

    @Test
    void recoveryOfAPrunedStartedPublisherCannotFetchOrRecreateIt() {
        assertTrue(publications.claim(first));
        places.once(build.runId(), () -> PublicationPlaces.Place.STORE);
        assertTrue(places.starts(first, () -> true));
        worker.publish(first);
        new HeldPublication(worker, host).recover(rowOf(build), new RunHandle(build.runId(), build.runId()));
        assertTrue(failureOf(build).detail().contains("PUBLICATION_UNKNOWN"));
        assertNull(failureOf(build).facts().pushed());
        assertTrue(inspected.isEmpty());
        assertTrue(fetched.isEmpty());
        assertTrue(host.marks.isEmpty());
    }
}
