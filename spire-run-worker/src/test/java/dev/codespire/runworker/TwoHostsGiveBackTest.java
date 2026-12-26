package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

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

    private static boolean isListedOn(HostWorker host, RunCommand.ExecuteWorkRun build) {
        return host.stores.runs.unfinished(Instant.now().minusSeconds(60)).stream()
                .anyMatch(held -> held.execution().runId().equals(build.runId()));
    }
}
