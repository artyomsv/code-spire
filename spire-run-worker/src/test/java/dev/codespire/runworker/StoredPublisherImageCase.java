package dev.codespire.runworker;

import static dev.codespire.contract.event.RunWorkStoreUnavailable.PUBLISHER_IMAGE_PULL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand.ExecuteWorkRun;
import dev.codespire.contract.command.RunCommand.PublishWorkRun;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.HarnessPayer;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.PublisherImages.Fetch;
import dev.codespire.runtime.PublisherImages.Presence;
import dev.codespire.runtime.RunHandle;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** Real claims, decline outbox and pull reservations. The store and Docker daemon are stand-ins. */
abstract class StoredPublisherImageCase extends HeldBuildCase {
    @Inject HeldObjects objects;
    @Inject HeldDisks disks;
    @Inject HeldHosts hosts;
    @Inject HeldReleases releases;

    final UUID storeId = UUID.randomUUID();
    final HarnessPayer payer = new HarnessPayer("TEST-pool-member", 3);
    int publisherCalls;
    final CountDownLatch release = new CountDownLatch(1);
    final List<String> fetched = new CopyOnWriteArrayList<>();
    final List<String> inspected = new CopyOnWriteArrayList<>();
    final WorkInHand background = new WorkInHand();
    ExecuteWorkRun build;
    PublishWorkRun first;
    Host host;
    Clock deliveryClock;
    WorkRunWorker worker;
    Fetch outcome = Fetch.READY;
    Runnable inspecting = () -> { };
    boolean pruned;

    final class Host extends HeldBuildArm implements PublisherImages {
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
            if (outcome == Fetch.PULL_FAILED) {
                throw new IllegalStateException("TEST-raw-denial https://TEST-user:TEST-registry-secret@registry.invalid");
            }
            if (outcome == Fetch.READY) presence = Presence.PRESENT;
            return outcome;
        }

        @Override public Finalization publishHeld(RunHandle run, HeldPublish publish) {
            publisherCalls++;
            assertEquals(isWhole ? HeldPublish.StoredImage.ALLOW_PULL : HeldPublish.StoredImage.LOCAL_ONLY,
                    publish.storedImage());
            if (pruned) throw new PublisherImages.Missing();
            return super.publishHeld(run, publish);
        }
    }

    @BeforeEach
    void storedOnly() throws SQLException {
        execute("INSERT INTO runworker.build_store(id,revision,connection) VALUES (?::uuid,1,'TEST'::bytea)",
                storeId.toString());
        ExecuteWorkRun command = fixture.command();
        build = command.withExecution(command.execution().paidWith(payer));
        assertTrue(runs.claim(build.withStore(new SealedBuildStore(storeId, 1, "TEST-ciphertext"))).isClaimed());
        fixture.becomesReady(build);
        assertTrue(objects.stored(build.runId(), 12));
        PublishWorkRun issued = permitOf(build);
        WorkPublicationPermit permit = issued.permit();
        deliveryClock = Clock.fixed(permit.issuedAt(), ZoneOffset.UTC);
        first = issued.withPermit(new WorkPublicationPermit(permit.work(), permit.deliveryAttemptId(), permit.head(),
                permit.issuedAt(), permit.issuedAt().plus(Duration.ofMinutes(5)), permit.protectedPaths()));
        runs.acknowledged(rowOf(build).ready());
        assertTrue(disks.drop(build.runId(), () -> true));
        host = new Host();
        worker = fixture.builds;
        worker.runtime = host;
        worker.pulls = new PublisherPulls(dataSource, background);
        FakeStoredBuilds stored = (FakeStoredBuilds) worker.stored;
        stored.isConfirmed = true;
        stored.answer = StoreAnswer.THERE;
    }

    @AfterEach
    void finishFetch() throws Exception {
        execute("DELETE FROM runworker.build_store WHERE id=?::uuid", storeId.toString());
        release.countDown();
        if (worker == null) return;
        worker.pulls.stop();
        until(background::isEmpty);
    }

    void returned(PublishWorkRun permit) throws Exception {
        threads.submit(() -> worker.publish(permit)).get(5, TimeUnit.SECONDS);
        assertEquals("ready", rowOf(build).state());
        assertNull(rowOf(build).permit());
        assertTrue(places.of(permit).isEmpty());
        assertEquals(FakeDeclinedPermits.reportOf(permit, PUBLISHER_IMAGE_PULL), fixture.reported.getLast());
        assertTrue(declined.isDeclined(permit));
        assertFalse(publications.claim(permit));
    }

    /** Advance the durable pull clock one minute at a time. Each issuance is live by the real database clock. */
    PublishWorkRun nextMinute(PublishWorkRun previous) throws Exception {
        deliveryClock = Clock.offset(deliveryClock, Duration.ofMinutes(1));
        execute("UPDATE runworker.publisher_image_pull SET deadline=deadline-interval '1 minute' WHERE run_id=?", build.runId());
        return later(previous);
    }
}
