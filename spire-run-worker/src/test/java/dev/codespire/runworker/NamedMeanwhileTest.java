package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.runworker.PublicationPlaces.Place;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The row of a publication names no host, so a worker of host B lists it. Then the row gets the name of host A, which has the
 * publisher. Whatever B does after that must see the name.
 */
@QuarkusTest
class NamedMeanwhileTest extends HeldBuildCase {

    /** As {@link HeldHosts} writes it. */
    private static final String NAME = """
            UPDATE runworker.work_run SET held_on='docker:TEST-host-a',
                published_on=CASE WHEN state='publishing' THEN 'docker:TEST-host-a' ELSE published_on END WHERE run_id=?
            """;

    @Inject
    ObjectMapper mapper;

    @Inject
    EncryptionService encryption;

    private HostWorker b;
    /** Its owner id is not that of the worker that claimed the permit and is gone. */
    private HostWorker newOnA;
    private RunCommand.ExecuteWorkRun build;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aClaimedPermitWithoutAHost() throws SQLException {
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
        execute("UPDATE runworker.work_run SET held_on=NULL,published_on=NULL WHERE run_id=?", build.runId());
    }

    /** Its worker is gone. */
    private void isStarted() {
        places.once(build.runId(), () -> Place.DISK);
        assertTrue(places.starts(permit, () -> true));
        leases.preserve(build.runId());
    }

    private void getsItsHost() {
        try {
            execute(NAME, build.runId());
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Instant horizon() {
        return Instant.now().minusSeconds(60);
    }

    private boolean isListedBy(HostWorker worker) {
        return worker.stores.runs.unfinished(horizon()).stream().anyMatch(held -> held.execution().runId().equals(build.runId()));
    }

    private void isListedByHostB() {
        assertTrue(isListedBy(b), "the case this test is for");
    }

    private boolean isClaimedBy(HostWorker worker) {
        return worker.stores.runs.claimPublicationRecovery(build.runId(), horizon());
    }

    @Test
    void aRowThatGotItsHostAfterTheListIsClaimedOnlyThere() {
        isStarted();
        isListedByHostB();

        getsItsHost();

        assertFalse(isClaimedBy(b));
        assertTrue(isClaimedBy(newOnA));
    }

    /** Host B may end such a row after a long silence. It may not take it over: that could make a second publisher. */
    @Test
    void aLongSilenceDoesNotLetAnotherHostClaimIt() throws SQLException {
        isStarted();
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '13 minutes' WHERE run_id=?", build.runId());
        execute("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '13 minutes' WHERE run_id=?", build.runId());
        isListedByHostB();

        getsItsHost();

        assertFalse(isClaimedBy(b));
        assertTrue(isListedBy(b), "only to end it");
        assertTrue(isClaimedBy(newOnA));
    }

    /** The name is written and not committed. A claim that did not wait for the row would read that it has none. */
    @Test
    void aClaimDoesNotPassANameThatIsBeingWritten() throws SQLException {
        isStarted();
        try (Connection naming = dataSource.getConnection()) {
            naming.setAutoCommit(false);
            try (PreparedStatement name = naming.prepareStatement(NAME)) {
                name.setString(1, build.runId());
                assertEquals(1, name.executeUpdate());
            }

            assertFalse(isClaimedBy(b));

            naming.commit();
        }

        assertFalse(isClaimedBy(b));
        assertTrue(isClaimedBy(newOnA));
    }

    @Test
    void aRowWithoutAHostIsStillClaimed() {
        isStarted();

        assertTrue(isClaimedBy(b));
    }

    /** Host B has the lease already, and finds no publisher. It gives the lease back, and host A reads what was pushed. */
    @Test
    void aNameAfterTheClaimStopsTheEnd() {
        isStarted();
        b.arm.beforeThePublisherIsLookedFor = this::getsItsHost;

        b.worker.builds.recover();

        assertEquals("publishing", rowOf(build).state());
        newOnA.worker.builds.recover();
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    /** Older than the time after which nobody waits any more. Such a row names nobody only until its host is back. */
    private void isOld() throws SQLException {
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '13 minutes' WHERE run_id=?", build.runId());
        execute("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '13 minutes' WHERE run_id=?", build.runId());
    }

    /** Host A can still read that its publisher pushed. */
    @Test
    void aNameAfterTheClaimStopsTheEndOfAnOldRowToo() throws SQLException {
        isStarted();
        isOld();
        b.arm.beforeThePublisherIsLookedFor = this::getsItsHost;

        b.worker.builds.recover();

        assertEquals("publishing", rowOf(build).state());
        newOnA.worker.builds.recover();
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    @Test
    void anOldUnstartedPublicationIsNotEndedByAHostThatIsNotItsOwn() throws SQLException {
        leases.preserve(build.runId());
        isOld();
        isListedByHostB();
        getsItsHost();
        byte[] end = runs.encode(build.runId(), "final", superseded(build));

        assertFalse(b.worker.builds.places.endsUnstarted(permit, end, horizon()));

        assertTrue(newOnA.worker.builds.places.endsUnstarted(permit, end, horizon()));
    }

    /** Else it takes the lease again in each pass, and its drain waits until host A comes. */
    @Test
    void aHostThatMayNotEndItLetsGoOfIt() {
        isStarted();
        b.arm.beforeThePublisherIsLookedFor = this::getsItsHost;

        b.worker.builds.recover();

        assertFalse(isListedBy(b));
        assertFalse(b.stores.runs.isUnsent(build.runId()));
        assertTrue(b.worker.builds.hand.names().stream().noneMatch(name -> name.contains(build.runId())));
        assertTrue(isListedBy(newOnA));
    }

    /** The clock of the worker is an hour ahead. By that clock a row of 13 minutes would be silent for long. */
    @Test
    void theEndReadsTheClockOfTheDatabase() throws SQLException {
        isStarted();
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '13 minutes' WHERE run_id=?", build.runId());
        b.worker.builds.leases = new WorkspaceLeases() {
            @Override public Optional<Instant> staleBefore(Duration staleAfter) {
                return Optional.of(Instant.now().minus(Duration.ofHours(1)));
            }
        };
        b.worker.builds.leases.dataSource = dataSource;
        b.arm.beforeThePublisherIsLookedFor = this::getsItsHost;

        b.worker.builds.recover();

        assertEquals("publishing", rowOf(build).state());
    }

    /** Nothing was pushed, so host A can give the permit back, and the build waits again. */
    @Test
    void anUnstartedPublicationIsNotEndedByAHostThatIsNotItsOwn() {
        leases.preserve(build.runId());
        isListedByHostB();
        getsItsHost();
        byte[] end = runs.encode(build.runId(), "final", superseded(build));

        assertFalse(b.worker.builds.places.endsUnstarted(permit, end, horizon()));

        assertEquals("publishing", rowOf(build).state());
        assertTrue(newOnA.worker.builds.places.endsUnstarted(permit, end, horizon()));
    }

    /** Host B found no publisher. When the row forgot the permit, nobody would remove the one on host A. */
    @Test
    void aPermitThatWasGivenBackIsNotForgottenByAHostThatIsNotItsOwn() {
        assertTrue(declined.giveBack(permit, null));

        b.worker.builds.declined.clearGivenBack(build.runId(), (binding, attempt) -> getsItsHost());

        assertTrue(newOnA.worker.builds.declined.leftHere().stream().anyMatch(left -> left.runId().equals(build.runId())));
    }
}
