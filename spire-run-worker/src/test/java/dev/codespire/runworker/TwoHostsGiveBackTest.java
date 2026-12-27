package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a publisher left on host A, while host B works on the same rows. */
@QuarkusTest
class TwoHostsGiveBackTest extends TwoHostsCase {

    private final List<UUID> takenOnA = new CopyOnWriteArrayList<>();
    private final List<UUID> takenOnB = new CopyOnWriteArrayList<>();

    /** Host A gave the permit back, and its worker died before it removed the publisher. */
    private RunCommand.PublishWorkRun givenBackOnA(RunCommand.ExecuteWorkRun build) {
        fixture.runtime.takesBack = takenOnA::add;
        b.arm.takesBack = takenOnB::add;
        RunCommand.PublishWorkRun permit = permitOf(build);
        assertTrue(a.stores.publications.claim(permit));
        assertTrue(declined.giveBack(permit, null));
        return permit;
    }

    private void clearOn(HostWorker host, String runId) {
        host.worker.builds.declined.clearGivenBack(runId, (binding, attempt) -> host.arm.takesBack.accept(attempt));
    }

    /**
     * Host B, with a worker of v0.6.1, claimed the permit after host A gave one back. It pushed, and was stopped before it
     * recorded that. With the name of host A in the row, that host would find no publisher and end the delivery at once.
     */
    @Test
    void aClaimOfAnOlderWorkerAfterAGiveBackNamesNoHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        givenBackOnA(build);
        assertEquals(HOST_A, text("given_back_on", build.runId()));
        execute("UPDATE runworker.work_run SET state='publishing',publish_from='STORE',publisher_started_at=now() WHERE run_id=?",
                build.runId());
        a.stores.leases.preserve(build.runId());
        fixture.runtime.isPublisherGone = true;

        a.worker.builds.recover();
        assertEquals("publishing", rowOf(build).state());

        b.arm.isPublisherHere = true;
        b.worker.builds.recover();
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    /** The next permit has the same id. With the publisher still there it would start that one, whose time is over. */
    @Test
    void onlyTheHostOfThePublisherForgetsItsPermit() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        UUID attempt = givenBackOnA(build).permit().deliveryAttemptId();

        clearOn(b, build.runId());

        assertEquals(List.of(), takenOnB);
        assertEquals(attempt.toString(), text("permit_id", build.runId()), "host A must still find what it left");

        clearOn(a, build.runId());

        assertEquals(List.of(attempt), takenOnA);
        assertNull(text("permit_id", build.runId()));
    }

    @Test
    void aPassListsOnlyWhatItsOwnHostLeft() {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        UUID attempt = givenBackOnA(build).permit().deliveryAttemptId();
        DeclinedPermits.Left left = new DeclinedPermits.Left(build.runId(), attempt);

        assertFalse(b.worker.builds.declined.leftHere().contains(left));
        assertTrue(a.worker.builds.declined.leftHere().contains(left));
    }

    /** As a worker of v0.6.1 left it: the disk is on host A, and no row says who has the publisher. */
    @Test
    void aPublicationOfAnOlderWorkerIsNotEndedByAnotherHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        RunCommand.PublishWorkRun permit = permitOf(build);
        assertTrue(a.stores.publications.claim(permit));
        assertTrue(places.starts(permit, () -> true));
        a.stores.leases.preserve(build.runId());
        execute("UPDATE runworker.work_run SET held_on=NULL,published_on=NULL WHERE run_id=?", build.runId());

        a.hosts.nameOldRows();

        assertEquals(HOST_A, text("published_on", build.runId()));
        assertFalse(isListedOn(b, build), "it would find no container and say that the build may be pushed");
        assertTrue(isListedOn(a, build));
    }

    /** A worker of v0.6.1 claimed the permit of a build in a store, and stopped before it started a publisher. */
    private RunCommand.ExecuteWorkRun claimedByAnOlderWorker() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        assertTrue(a.stores.publications.claim(permitOf(build)));
        a.stores.leases.preserve(build.runId());
        execute("UPDATE runworker.work_run SET held_on=NULL,published_on=NULL WHERE run_id=?", build.runId());
        execute("DELETE FROM runworker.work_guest WHERE run_id=?", build.runId());
        return build;
    }

    private boolean isTakenOverByB(RunCommand.ExecuteWorkRun build) {
        return b.stores.runs.claimPublicationRecovery(build.runId(), Instant.now().minusSeconds(60));
    }

    /** Else host A gets the row, finds no publisher, and says that the build may be pushed. */
    @Test
    void aRecoveryThatMakesThePublisherNamesItsHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = claimedByAnOlderWorker();

        assertTrue(isTakenOverByB(build));
        a.hosts.nameOldRows();

        assertEquals(HOST_A, text("held_on", build.runId()));
        assertEquals(HOST_B, text("published_on", build.runId()));
        assertEquals(List.of(HOST_B), hostsOfGuests(build.runId()), "it removes the publisher");
    }

    /** The row names this host already, and nothing says yet that a publisher comes. */
    @Test
    void aRecoveryOfARowThatTheStartNamedExpectsItsPublisher() throws SQLException {
        RunCommand.ExecuteWorkRun build = claimedByAnOlderWorker();
        execute("UPDATE runworker.work_run SET held_on='docker:TEST-host-a',published_on='docker:TEST-host-a' WHERE run_id=?",
                build.runId());
        assertEquals(List.of(), hostsOfGuests(build.runId()), "the case this test is for");

        assertTrue(a.stores.runs.claimPublicationRecovery(build.runId(), Instant.now().minusSeconds(60)));

        assertEquals(List.of(HOST_A), hostsOfGuests(build.runId()), "it removes the publisher");
    }

    /** The publisher may be on another host, or only another host has the disk that it reads. */
    @ParameterizedTest
    @ValueSource(strings = {"publish_from='STORE',publisher_started_at=now()", "publish_from='DISK'", "permit_issued_at=NULL"})
    void aRecoveryThatCannotMakeThePublisherNamesNoHost(String earlier) throws SQLException {
        RunCommand.ExecuteWorkRun build = claimedByAnOlderWorker();
        execute("UPDATE runworker.work_run SET " + earlier + " WHERE run_id=?", build.runId());

        assertTrue(isTakenOverByB(build));

        assertNull(text("published_on", build.runId()));
        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    /**
     * Its publisher can be on a host that has not started yet. With the name of this one it would be ended here and never read.
     * Host A names all rows when it is alone, and else those whose disk it has.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aStartDoesNotSayWhereAPublisherThatReadsAStoreIs(boolean isAlone) throws SQLException {
        RunCommand.ExecuteWorkRun build = claimedByAnOlderWorker();
        execute("UPDATE runworker.work_run SET publish_from='STORE',publisher_started_at=now() WHERE run_id=?", build.runId());
        if (!isAlone) {
            execute("UPDATE runworker.work_run SET held_on='docker:TEST-host-b' WHERE run_id=?", fixture.waiting().runId());
        }

        a.hosts.nameOldRows();

        assertEquals(HOST_A, text("held_on", build.runId()));
        assertNull(text("published_on", build.runId()));
        assertEquals(0, a.hosts.nameOldRows(), "it is named, and no pass names it again");
    }

    /** In a namespace the publisher is always beside its build. */
    @Test
    void aStartNamesThePublisherWhereNoOtherHostPublishesItsBuilds() throws SQLException {
        RunCommand.ExecuteWorkRun build = claimedByAnOlderWorker();
        execute("UPDATE runworker.work_run SET publish_from='STORE',publisher_started_at=now() WHERE run_id=?", build.runId());
        fixture.runtime.isUnitKept = true;

        a.hosts.nameOldRows();

        assertEquals(HOST_A, text("published_on", build.runId()));
    }

    /** Host A gave its permit back, and host B the next one. The row names host B only. */
    private RunCommand.PublishWorkRun givenBackOnBoth(RunCommand.ExecuteWorkRun build) {
        RunCommand.PublishWorkRun second = later(givenBackOnA(build));
        assertTrue(b.stores.publications.claim(second));
        assertTrue(declined.giveBack(second, null));
        return second;
    }

    /** The arm finds a publisher by its delivery, and would start that old one, whose time is over. */
    @Test
    void theOldPublisherOfThisHostGoesBeforeItsNextOneIsMade() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun third = later(givenBackOnBoth(build));
        List<UUID> goneBefore = new CopyOnWriteArrayList<>();
        fixture.runtime.duringPublication = () -> goneBefore.addAll(takenOnA);

        a.worker.builds.publish(third);

        assertEquals(List.of(third.permit().deliveryAttemptId()), goneBefore);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    @Test
    void aPermitIsNotClaimedWhileTheOldPublisherOfThisHostStays() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun third = later(givenBackOnBoth(build));
        fixture.runtime.takesBack = attempt -> {
            throw new IllegalStateException("TEST daemon refused");
        };

        a.worker.builds.publish(third);

        assertEquals("ready", rowOf(build).state());
        assertTrue(declined.isDeclined(third));
    }

    /** Nobody has read what the publisher of an open permit did. The row still says that host B gave the one before it back. */
    @Test
    void thePublisherOfAnOpenPermitIsNeverTakenAway() throws SQLException {
        RunCommand.PublishWorkRun third = later(givenBackOnBoth(stored()));
        assertTrue(a.stores.publications.claim(third));

        a.worker.builds.declined.clearEarlier(later(third), (binding, attempt) -> fail("it may have pushed"));
    }

    private static boolean isListedOn(HostWorker host, RunCommand.ExecuteWorkRun build) {
        return host.stores.runs.unfinished(Instant.now().minusSeconds(60)).stream()
                .anyMatch(held -> held.execution().runId().equals(build.runId()));
    }
}
