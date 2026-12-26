package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A permit for a stored build of host A whose object cannot be read. It goes to host B too (artyomsv/code-spire#680). */
@QuarkusTest
class HeldElsewherePermitTest extends HeldElsewhereCase {

    private static RunWorkHeldElsewhere placeOf(RunCommand.PublishWorkRun permit) {
        return new RunWorkHeldElsewhere(permit.runId(), permit.permit().deliveryAttemptId(), permit.runId(), HOST_A, null);
    }

    private static RunWorkStoreUnavailable declineOf(RunCommand.PublishWorkRun permit) {
        return FakeDeclinedPermits.reportOf(permit, RunWorkStoreUnavailable.HELD_ELSEWHERE);
    }

    private List<String> declinesOf(String runId) throws SQLException {
        return texts("SELECT cause FROM runworker.work_publication_declined WHERE run_id=?", runId);
    }

    /** As a drained worker does. */
    private static void handsBack(HostWorker host, RunCommand.PublishWorkRun permit) {
        WorkRunWorker builds = host.worker.builds;
        builds.handBacks.handBack(new PermitTries(builds, permit));
    }

    @Test
    void aPermitForSuchABuildIsDeclinedOnceAndThenLeftToItsHost() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = permitOf(build);
        storeOf(b).answer = StoreAnswer.NO_ANSWER;

        b.worker.builds.publish(permit);
        assertEquals(List.of(placeOf(permit), declineOf(permit)), b.worker.reported);
        assertEquals("ready", rowOf(build).state());

        RunCommand.PublishWorkRun next = later(permit);
        b.worker.builds.publish(next);
        assertEquals(2, b.worker.reported.size(), "a second decline would take this one from host A too");
        assertEquals(List.of("held_elsewhere"), declinesOf(build.runId()));

        a.worker.builds.publish(next);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals(List.of(), b.arm.events);
    }

    /** Host B has finished its drain. It would take each permit from host A, whenever that one is slow. */
    @Test
    void aDrainedWorkerLeavesThePermitsOfSuchABuildToItsHostToo() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = permitOf(build);
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        handsBack(b, permit);
        assertEquals(List.of(RunWorkStoreUnavailable.PUBLISHER_NOT_READY), declinesOf(build.runId()), "nobody said it yet");
        b.worker.builds.publish(later(permit));

        handsBack(b, later(later(permit)));

        assertEquals(List.of("held_elsewhere", "publisher_not_ready"), declinesOf(build.runId()).stream().sorted().toList());
    }

    /**
     * Its own host is no other one: when it is drained the permit must go back, or it only ends. Only the row says that here,
     * because the containers of the build were pruned and the daemon does not list it.
     */
    @Test
    void theDrainedHostOfTheBuildStillGivesItsPermitBack() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = permitOf(build);
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        b.worker.builds.publish(permit);
        fixture.runtime.isListed = false;

        handsBack(a, later(permit));

        assertEquals(List.of("held_elsewhere", "publisher_not_ready"), declinesOf(build.runId()).stream().sorted().toList());
    }

    @Test
    void theBuildingHostStillPublishesItFromItsDisk() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        storeOf(a).answer = StoreAnswer.MISSING;

        a.worker.builds.publish(permitOf(build));

        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        assertEquals(List.of(), givenBackBy(a));
    }

    /** The orchestrator would send the next permit and not know where the build is. */
    @Test
    void aPermitIsNotDeclinedBeforeTheBrokerHasThePlace() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        List<List<String>> declinedAtEachTry = new ArrayList<>();
        RunResultReporter broker = b.stores.elsewhere.results;
        b.stores.elsewhere.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                declinedAtEachTry.add(declines(build));
                return declinedAtEachTry.size() > 1 && broker.report(result);
            }
        };
        RunCommand.PublishWorkRun permit = permitOf(build);

        b.worker.builds.publish(permit);

        assertEquals(List.of(List.of(), List.of()), declinedAtEachTry, "one refusal is not the end of the permit");
        assertEquals(List.of(placeOf(permit), declineOf(permit)), b.worker.reported);
        assertEquals("ready", rowOf(build).state());
    }

    private List<String> declines(RunCommand.ExecuteWorkRun build) {
        try {
            return declinesOf(build.runId());
        } catch (SQLException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    /** Host A may be off, so somebody must answer the permit before it ends. */
    @Test
    void aPermitWhosePlaceTheBrokerNeverTakesGoesBackWhenItGetsLate() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        b.stores.elsewhere.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                return false;
            }
        };
        b.worker.builds.handBacks.pause = wait -> TimeUnit.MILLISECONDS.sleep(20);
        RunCommand.PublishWorkRun brief =
                HeldBuildFixture.permitOf(build, permitOf(build).permit().head(), Instant.now().plusSeconds(4));

        b.worker.builds.publish(brief);

        assertEquals(List.of(RunWorkStoreUnavailable.FAULT_BEFORE_THE_CLAIM), declinesOf(build.runId()));
    }

    /** The stop cut the question to the store. The other hosts may read the build, so its place must not get smaller. */
    @Test
    void aStopDuringTheQuestionToTheStoreNamesNoPlace() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        storeOf(b).whenAsked = b.worker.builds.registry::stop;

        b.worker.builds.publish(permitOf(build));

        assertEquals(List.of(), givenBackBy(b));
        assertEquals(List.of(RunWorkStoreUnavailable.PUBLISHER_NOT_READY), declinesOf(build.runId()));
    }

    /** The store has it again, or host A dropped its disk: then host B can publish it. */
    @Test
    void anAnsweredObjectIsPublishedByTheOtherHostAgain() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = permitOf(build);
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        b.worker.builds.publish(permit);
        storeOf(b).answer = StoreAnswer.THERE;

        b.worker.builds.publish(later(permit));

        assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
    }

    /** Host A has claimed the permit. To say where the build is would change nothing. */
    @Test
    void aBuildThatIsBeingPublishedIsNotAnswered() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.PublishWorkRun permit = permitOf(build);
        storeOf(b).answer = StoreAnswer.NO_ANSWER;
        a.stores.publications.claim(permit);

        b.worker.builds.publish(permit);

        assertEquals(List.of(), givenBackBy(b));
        assertEquals("publishing", rowOf(build).state());
    }
}
