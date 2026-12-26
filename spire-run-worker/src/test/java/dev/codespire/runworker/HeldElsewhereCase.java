package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import java.sql.SQLException;
import java.util.List;

/** Commands about a build of host A, and what a worker that gives one back must not have done. */
abstract class HeldElsewhereCase extends TwoHostsCase {

    /** A next plan step. Without its checkpoint it fails, where a retry starts from the base. */
    RunCommand.ExecuteWorkRun stepAfter(RunCommand.ExecuteWorkRun build) {
        return fixture.retryOf(build).allowingEmpty().requiringCheckpoint();
    }

    static RunResult answerTo(RunCommand command, RunCommand.ExecuteWorkRun build, String place) {
        return command instanceof RunCommand.VerifyWork check
                ? new RunWorkHeldElsewhere(check.runId(), check.attemptId(), build.runId(), place, check.expiresAt())
                : new RunWorkHeldElsewhere(command.runId(), ((RunCommand.ExecuteWorkRun) command).work().buildAttemptId(),
                        build.runId(), place, null).toSendOf(((RunCommand.ExecuteWorkRun) command).dispatchedAt());
    }

    /** What the broker took of this host, without the numbers of the looks: those are of the whole database. */
    static List<RunResult> saidBy(HostWorker host) {
        return host.worker.reported.stream()
                .map(said -> said instanceof RunWorkHeldElsewhere place ? place.inOrder(null) : said).toList();
    }

    static String slotOf(RunCommand command) {
        return command instanceof RunCommand.VerifyWork check ? WorkVerifyStore.slot(check.attemptId())
                : RunDispatcher.EXECUTE_SLOT;
    }

    static List<RunResult> givenBackBy(HostWorker host) {
        return saidBy(host).stream().filter(RunWorkHeldElsewhere.class::isInstance).toList();
    }

    /** Host B gives it back, and nothing is left of it there. */
    void assertGivenBack(RunCommand command, RunCommand.ExecuteWorkRun build, String place) throws SQLException {
        b.worker.reported.clear();

        RunDispatcherTest.Delivery delivery = b.gets(command);

        assertEquals(List.of(answerTo(command, build, place)), saidBy(b));
        assertTrue(delivery.acked);
        assertNull(delivery.nacked);
        assertFalse(claims.taken(command.runId(), slotOf(command)), "claimed, so no host could ever do it");
        assertEquals(List.of(), texts("SELECT run_id FROM runworker.work_verify WHERE run_id=?", command.runId()));
        assertEquals(command instanceof RunCommand.VerifyWork, runs.find(command.runId()).isPresent(), "only a check has a build's row");
        assertEquals(List.of(), b.arm.events);
        assertTrue(b.worker.checked.isEmpty());
        assertTrue(b.dispatcher.hand.isEmpty());
        assertEquals("ready", rowOf(build).state());
    }

    /** Host A does the same command. */
    void assertDoneOnA(RunCommand command) {
        if (command instanceof RunCommand.VerifyWork check) {
            a.arm.passes.add(check.attemptId());
            a.gets(check);
            assertTrue(a.worker.checked.containsKey(check.attemptId()));
        } else {
            a.gets(command);
            assertEquals("ready", rowOf((RunCommand.ExecuteWorkRun) command).state());
        }
        assertEquals(List.of(), givenBackBy(a));
    }
}
