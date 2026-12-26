package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.runworker.PublicationPlaces.Place;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Host A started the publisher of a build, and its worker died. A worker of host B does not find that publisher, whatever
 * became of it.
 */
@QuarkusTest
class OtherHostsPublicationTest extends HeldBuildCase {

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    private HostWorker b;
    /** A new worker on host A. The lease of the publication names the one before it, or that alone would let it settle the row. */
    private HostWorker newOnA;
    private RunCommand.ExecuteWorkRun build;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aClaimedPermitOnHostA() {
        fixture.runtime.isUnitKept = false;
        fixture.runtime.isPublisherHere = true;
        HeldBuildArm empty = new HeldBuildArm(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>());
        empty.isUnitKept = false;
        empty.isHeld = false;
        empty.isWhole = false;
        empty.isPublisherGone = true;
        b = new HostWorker(HostWorker.tables(dataSource, mapper, encryption), empty, TestHosts.of(empty, "TEST-host-b"));
        newOnA = new HostWorker(HostWorker.tables(dataSource, mapper, encryption), fixture.runtime,
                TestHosts.of(fixture.runtime, TestHosts.APPLICATION));
        build = fixture.waiting();
        permit = permitOf(build);
        assertTrue(publications.claim(permit));
    }

    /** Its publisher was started, and the worker that did it is gone. */
    private void isStartedFrom(Place place) {
        places.once(build.runId(), () -> place);
        assertTrue(places.starts(permit, () -> true));
        leases.preserve(build.runId());
    }

    private void isInAStore() throws SQLException {
        execute("""
                UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-object',data_key='TEST-key'::bytea,
                    stored_at=now(),stored_bytes=1,ready_sent_at=now() WHERE run_id=?
                """, build.runId());
    }

    /** One stale time is a minute here, so another host waits for 12 minutes. */
    private void isSilentFor(int rowMinutes, int leaseMinutes) throws SQLException {
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '" + rowMinutes + " minutes' WHERE run_id=?", build.runId());
        execute("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '" + leaseMinutes + " minutes' WHERE run_id=?",
                build.runId());
    }

    private static Instant horizon() {
        return Instant.now().minusSeconds(60);
    }

    private boolean isSettledBy(WorkRunStore store) {
        return store.unfinished(horizon()).stream().anyMatch(held -> held.execution().runId().equals(build.runId()));
    }

    private void assertThatHostBCallsItUnknown() {
        b.worker.builds.recover();
        assertTrue(failureOf(build).detail().contains("PUBLICATION_UNKNOWN"), failureOf(build).detail());
    }

    @Test
    void onlyTheHostOfTheDiskReadsItsPublisher() {
        isStartedFrom(Place.DISK);

        b.worker.builds.recover();
        assertEquals("publishing", rowOf(build).state());

        newOnA.worker.builds.recover();
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    /** The claim of an older worker. A newer one writes its host, and {@link TwoHostsPublicationTest} has that. */
    private void namesNoHostOfThePermit() throws SQLException {
        execute("UPDATE runworker.work_run SET published_on=NULL WHERE run_id=?", build.runId());
    }

    /** Its publisher can be on any host, and only the one that has it can say what it did. The host of the disk cannot. */
    @Test
    void aPublicationFromAStoreThatNamesNoHostIsReadWhereItsPublisherIs() throws SQLException {
        isInAStore();
        isStartedFrom(Place.STORE);
        namesNoHostOfThePermit();
        execute("UPDATE runworker.work_run SET held_on='docker:TEST-host-b' WHERE run_id=?", build.runId());

        b.worker.builds.recover();
        assertEquals("publishing", rowOf(build).state());

        newOnA.worker.builds.recover();
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    @Test
    void aLongSilenceEndsAPublicationFromAStoreThatNamesNoHost() throws SQLException {
        isInAStore();
        isStartedFrom(Place.STORE);
        namesNoHostOfThePermit();
        isSilentFor(13, 13);

        assertThatHostBCallsItUnknown();
    }

    /** The store has the build, and its publisher reads the disk all the same. */
    @Test
    void aPublicationFromTheDiskOfAStoredBuildIsLeftToItsHost() throws SQLException {
        isInAStore();
        isStartedFrom(Place.DISK);

        assertFalse(isSettledBy(b.stores.runs));
        assertTrue(isSettledBy(newOnA.stores.runs));
    }

    /** An older worker claimed its permit, also after a rollback. The disk still says where its publisher is. */
    @Test
    void aPublicationFromTheDiskThatNamesNoHostIsLeftToTheHostOfTheBuild() throws SQLException {
        isStartedFrom(Place.DISK);
        namesNoHostOfThePermit();

        for (int[] minutes : new int[][] {{0, 0}, {11, 11}, {13, 11}, {11, 13}}) {
            isSilentFor(minutes[0], minutes[1]);
            assertFalse(isSettledBy(b.stores.runs), minutes[0] + " and " + minutes[1] + " minutes");
            assertTrue(isSettledBy(newOnA.stores.runs));
        }
        b.worker.builds.recover();
        assertEquals("publishing", rowOf(build).state());

        newOnA.worker.builds.recover();

        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    @Test
    void aLongSilenceEndsAPublicationThatNamesNoHost() throws SQLException {
        isStartedFrom(Place.DISK);
        namesNoHostOfThePermit();
        isSilentFor(13, 13);

        assertThatHostBCallsItUnknown();
    }

    @Test
    void aStoredBuildThatIsPublishedFromTheDiskAndNamesNoHostIsLeftToItsHost() throws SQLException {
        isInAStore();
        isStartedFrom(Place.DISK);
        namesNoHostOfThePermit();

        assertFalse(isSettledBy(b.stores.runs));
        assertTrue(isSettledBy(newOnA.stores.runs));
    }

    /** Its item must not wait for ever. */
    @Test
    void aLongSilenceEndsThePublicationOfALostHost() throws SQLException {
        isStartedFrom(Place.DISK);
        isSilentFor(13, 13);

        assertThatHostBCallsItUnknown();
    }

    /** Neither the row nor the lease alone is enough. */
    @Test
    void aShorterSilenceEndsNothing() throws SQLException {
        isStartedFrom(Place.DISK);

        for (int[] minutes : new int[][] {{11, 11}, {13, 11}, {11, 13}}) {
            isSilentFor(minutes[0], minutes[1]);
            assertFalse(isSettledBy(b.stores.runs), minutes[0] + " and " + minutes[1] + " minutes");
        }
    }

    @Test
    void aBuildWithoutAHostIsSettledByItsArmAfterALongSilence() throws SQLException {
        execute("UPDATE runworker.work_run SET held_on=NULL,published_on=NULL WHERE run_id=?", build.runId());
        isStartedFrom(Place.DISK);
        b.worker.builds.recover();
        assertEquals("publishing", rowOf(build).state(), "it may be on a host that has not started yet");

        isSilentFor(13, 13);

        assertThatHostBCallsItUnknown();
    }

    /** Host B took it over, and could not write its end. Its own lease is fresh now. */
    @Test
    void aPublicationThatAWorkerTookOverStaysItsOwn() throws SQLException {
        isStartedFrom(Place.DISK);
        namesNoHostOfThePermit();
        isSilentFor(13, 13);

        assertTrue(b.stores.runs.claimPublicationRecovery(build.runId(), horizon()));

        assertTrue(isSettledBy(b.stores.runs));
        assertFalse(isSettledBy(runs), "a living worker has it");
    }

    private boolean isLeftFor(DeclinedPermits asking) {
        return asking.leftHere().stream().anyMatch(left -> left.runId().equals(build.runId()));
    }

    /** Host B would find no publisher, and the row would forget the one on host A. */
    @Test
    void aPermitThatWasGivenBackIsClearedOnTheHostOfTheDisk() {
        assertTrue(declined.giveBack(permit, null));
        DeclinedPermits onB = b.worker.builds.declined;

        assertFalse(isLeftFor(onB));
        onB.clearGivenBack(build.runId(), (binding, attempt) -> fail("its publisher is on another host"));

        assertTrue(isLeftFor(declined));
        List<UUID> takenBack = new ArrayList<>();
        declined.clearGivenBack(build.runId(), (binding, attempt) -> takenBack.add(attempt));
        assertEquals(List.of(permit.permit().deliveryAttemptId()), takenBack);
    }

    @Test
    void aPermitOfAStoredBuildThatWasGivenBackIsClearedOnTheHostThatHadIt() throws SQLException {
        isInAStore();
        execute("UPDATE runworker.work_run SET published_on='docker:TEST-host-b' WHERE run_id=?", build.runId());
        assertTrue(declined.giveBack(permit, null));

        assertTrue(isLeftFor(b.worker.builds.declined));
        assertFalse(isLeftFor(declined));
    }
}
