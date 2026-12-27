package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What each worker says of where a finished build can be read. The builds are made on host A. */
@QuarkusTest
class HeldPlacesTest extends HeldElsewhereCase {

    private static List<String> placesOf(RunCommand.ExecuteWorkRun build, HostWorker worker) {
        return givenBackBy(worker).stream().map(RunWorkHeldElsewhere.class::cast)
                .filter(said -> said.runId().equals(build.runId())).map(RunWorkHeldElsewhere::place).toList();
    }

    private RunCommand.ExecuteWorkRun onTheDisk() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        execute("UPDATE runworker.work_run SET ready_sent_at=now() WHERE run_id=?", build.runId());
        return build;
    }

    /** A restart of the worker of host A: nothing that it said before is known. */
    private HostWorker restarted() {
        return hostOn(fixture.runtime, TestHosts.APPLICATION);
    }

    private static RunResultReporter broker(List<RunResult> taken, boolean isTaking) {
        return new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                taken.add(result);
                return isTaking;
            }
        };
    }

    /** Under the other name it said that name, and its rows kept the old one. Nobody else would ever correct it. */
    @Test
    void aHostThatGotItsOldNameBackSaysItAgain() throws SQLException {
        RunCommand.ExecuteWorkRun build = onTheDisk();
        HostWorker renamed = hostOn(fixture.runtime, "TEST-new-name");
        renamed.places.sweep();
        assertEquals(List.of("docker:TEST-new-name"), placesOf(build, renamed));

        HostWorker back = restarted();
        back.places.sweep();
        back.places.sweep();

        assertEquals(List.of(HOST_A), placesOf(build, back), "once after a start");
    }

    @Test
    void aPlaceThatTheBrokerDidNotTakeIsSaidAgain() throws SQLException {
        RunCommand.ExecuteWorkRun build = onTheDisk();
        HostWorker worker = restarted();
        RunResultReporter taking = worker.places.results;
        worker.places.results = broker(new java.util.ArrayList<>(), false);
        worker.places.sweep();

        worker.places.results = taking;
        worker.places.sweep();

        assertEquals(List.of(HOST_A), placesOf(build, worker));
    }

    /** The store was silent, so only host A was named. Then its disk was dropped, and host A is gone. */
    @Test
    void aDroppedBuildIsReadByEachHostAndAnyWorkerSaysIt() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        isDropped(build.runId());
        b.arm.listFails = true; // It has no disk to look for.

        b.places.sweep();
        b.places.sweep();

        assertEquals(List.of(ARM), placesOf(build, b), "once after a start");
    }

    /** Whoever says it, and under whatever key it travels: the number tells the orchestrator which look was the later one. */
    @Test
    void eachLaterLookHasAHigherNumber() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        b.gets(stepAfter(build));
        a.places.sweep();
        isDropped(build.runId());
        b.places.sweep();

        List<Long> orders = java.util.stream.Stream.of(b.worker.reported.getFirst(), last(a, build), last(b, build))
                .map(said -> ((RunWorkHeldElsewhere) said).placeOrder()).toList();

        assertEquals(orders.stream().sorted().distinct().toList(), orders);
        assertEquals(3, orders.size());
    }

    private static RunResult last(HostWorker worker, RunCommand.ExecuteWorkRun build) {
        return worker.worker.reported.stream().filter(said -> said.runId().equals(build.runId())).reduce((first, second) -> second)
                .orElseThrow();
    }

    /**
     * Host B could not read the object once, and leaves each later permit to host A. With the wide place one would go to host B
     * alone while host A is away, and nobody would answer it.
     */
    @Test
    void aBuildWhosePermitsAreLeftToItsHostKeepsThatPlaceUntilTheDiskIsGone() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        a.places.sweep();
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        b.worker.builds.publish(permitOf(build));

        a.places.sweep();
        HostWorker back = restarted();
        back.places.sweep();
        assertEquals(List.of(ARM, HOST_A), placesOf(build, a), "what it said before is not true any more");
        assertEquals(List.of(HOST_A), placesOf(build, back));

        isDropped(build.runId());
        back.places.sweep();
        assertEquals(List.of(HOST_A, ARM), placesOf(build, back));
    }

    /** Else each sweep of one worker would write over what the other one said. */
    @Test
    void twoHostsNeverSayTwoThingsAboutOneBuild() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        for (HostWorker worker : List.of(a, b, a, b)) {
            worker.places.sweep();
        }
        assertEquals(List.of(ARM), placesOf(build, a), "host B reads it from the store, also while the disk is here");
        assertEquals(List.of(), placesOf(build, b));

        isDropped(build.runId());
        for (HostWorker worker : List.of(a, b, a, b)) {
            worker.places.sweep();
        }
        assertEquals(List.of(ARM, ARM), placesOf(build, a), "once more after the drop, in case a host named fewer hosts since");
        assertEquals(List.of(ARM), placesOf(build, b), "it repairs a place that got narrow meanwhile");
    }
}
