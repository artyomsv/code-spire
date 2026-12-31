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
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.PublisherImages.Fetch;
import dev.codespire.runtime.PublisherImages.Presence;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real claims, decline outbox and pull reservations. The store and Docker daemon are stand-ins. */
@QuarkusTest
class StoredPublisherImageTest extends HeldBuildCase {
    private final CountDownLatch release = new CountDownLatch(1);
    private final List<String> fetched = new CopyOnWriteArrayList<>();
    private final List<String> inspected = new CopyOnWriteArrayList<>();
    private final WorkInHand background = new WorkInHand();
    private ExecuteWorkRun build;
    private PublishWorkRun first;
    private Host host;
    private Clock deliveryClock;
    private WorkRunWorker worker;
    private Fetch outcome = Fetch.READY;
    private Runnable inspecting = () -> { };
    private boolean pruned;

    private final class Host extends HeldBuildArm implements PublisherImages {
        volatile Presence presence = Presence.ABSENT;

        Host() {
            super(fixture.ids, fixture.events);
            freesDisks = true;
            isUnitKept = false;
            isListed = false;
            isWhole = false;
            isPublisherGone = true;
            takesBack = ignored -> { };
        }

        @Override public Presence inspectPublisherImage(String image) {
            inspected.add(image);
            inspecting.run();
            return presence;
        }

        @Override public Fetch fetchPublisherImage(String image) {
            fetched.add(image);
            HeldBuildFixture.await(release);
            if (outcome == Fetch.READY) presence = Presence.PRESENT;
            return outcome;
        }

        @Override public Finalization publishHeld(RunHandle run, HeldPublish publish) {
            assertEquals(HeldPublish.StoredImage.LOCAL_ONLY, publish.storedImage());
            if (pruned) throw new PublisherImages.Missing();
            return super.publishHeld(run, publish);
        }
    }

    @BeforeEach
    void storedOnly() {
        build = fixture.waiting();
        PublishWorkRun issued = permitOf(build);
        WorkPublicationPermit permit = issued.permit();
        deliveryClock = Clock.fixed(permit.issuedAt(), ZoneOffset.UTC);
        first = issued.withPermit(new WorkPublicationPermit(permit.work(), permit.deliveryAttemptId(), permit.head(),
                permit.issuedAt(), permit.issuedAt().plus(Duration.ofMinutes(5)), permit.protectedPaths()));
        runs.acknowledged(rowOf(build).ready());
        host = new Host();
        worker = fixture.builds;
        worker.runtime = host;
        worker.pulls = new PublisherPulls(dataSource, background);
        FakeStoredBuilds stored = (FakeStoredBuilds) worker.stored;
        stored.isConfirmed = true;
        stored.answer = StoreAnswer.THERE;
    }

    @AfterEach
    void finishFetch() throws InterruptedException {
        release.countDown();
        worker.pulls.stop();
        until(background::isEmpty);
    }

    private void returned(PublishWorkRun permit) throws Exception {
        threads.submit(() -> worker.publish(permit)).get(5, TimeUnit.SECONDS);
        assertEquals("ready", rowOf(build).state());
        assertNull(rowOf(build).permit());
        assertTrue(places.of(permit).isEmpty());
        assertEquals(FakeDeclinedPermits.reportOf(permit, PUBLISHER_IMAGE_PULL), fixture.reported.getLast());
        assertTrue(declined.isDeclined(permit));
        assertFalse(publications.claim(permit));
    }

    /** Advance the durable pull clock one minute at a time. Each issuance is live by the real database clock. */
    private PublishWorkRun nextMinute(PublishWorkRun previous) throws Exception {
        deliveryClock = Clock.offset(deliveryClock, Duration.ofMinutes(1));
        execute("UPDATE runworker.publisher_image_pull SET deadline=deadline-interval '1 minute' WHERE run_id=?", build.runId());
        return later(previous);
    }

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

    @Test
    void aFailedFetchEndsOnlyTheNextClaimWhileStillAbsent() throws Exception {
        outcome = Fetch.PULL_FAILED;
        returned(first);
        release.countDown();
        until(() -> worker.pulls.failure(first, "TEST-image").isPresent());
        worker.publish(later(first));
        RunResult.RunFailed failed = failureOf(build);
        assertEquals("PUBLISHER_FAILED", failed.cause());
        assertTrue(failed.detail().contains("publisher image"));
        assertEquals(Boolean.FALSE, failed.facts().pushed());
        assertEquals(failed, fixture.reported.getLast());
        assertEquals(3, inspected.size());
        assertEquals(1, fetched.size());
        assertTrue(host.marks.isEmpty());
    }
}
