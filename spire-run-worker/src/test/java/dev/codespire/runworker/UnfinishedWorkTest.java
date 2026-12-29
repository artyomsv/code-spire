package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What a recovery takes up, and in which order (artyomsv/code-spire#679): a publication can take many minutes. */
@QuarkusTest
class UnfinishedWorkTest extends HeldBuildCase {

    /** More than a pass reads of one kind. */
    private static final int MANY = 21;

    private static Instant horizon() {
        return Instant.now().minusSeconds(60);
    }

    private boolean isListed(RunCommand.ExecuteWorkRun build) {
        return runs.unfinished(horizon()).stream().anyMatch(held -> held.execution().runId().equals(build.runId()));
    }

    /** Two lists: many workers can die at once, and each of their builds is older. */
    @Test
    void manyBuildsDoNotHideAPublication() throws SQLException {
        RunCommand.ExecuteWorkRun left = leftWhilePublishing();
        for (int i = 0; i < MANY; i++) {
            oldBuild();
        }

        assertTrue(isListed(left));
    }

    /** Its worker lives and builds, although nothing of the row changed for long. */
    @Test
    void manyLivingBuildsDoNotHideADeadOne() throws SQLException {
        RunCommand.ExecuteWorkRun living = null;
        for (int i = 0; i < MANY; i++) {
            living = oldBuild();
            leaseOfALivingWorker(living);
        }
        RunCommand.ExecuteWorkRun dead = oldBuild();

        assertTrue(isListed(dead));
        assertFalse(isListed(living));
    }

    @Test
    void manyLivingPublicationsDoNotHideADeadOne() throws SQLException {
        RunCommand.ExecuteWorkRun living = null;
        for (int i = 0; i < MANY; i++) {
            living = leftWhilePublishing();
            leaseOfALivingWorker(living);
        }
        RunCommand.ExecuteWorkRun dead = leftWhilePublishing();

        assertTrue(isListed(dead));
        assertFalse(isListed(living));
    }

    @Test
    void unresolvedPublicationsCannotMonopolizeTheNextPage() {
        java.util.Set<String> expected = new java.util.HashSet<>();
        for (int i = 0; i < MANY; i++) expected.add(leftWhilePublishing().runId());

        List<WorkRunStore.Held> first = runs.unfinished(horizon());
        assertEquals(20, first.size());
        first.forEach(row -> expected.remove(row.execution().runId()));
        assertEquals(1, expected.size());
        // All claims remain preserved, as after an inconclusive read.
        runs.unfinished(horizon()).forEach(row -> expected.remove(row.execution().runId()));
        assertTrue(expected.isEmpty());
    }

    /** A fresh lease of a stopping worker would keep every other one away until it is stale. */
    @Test
    void aStopWhileTheUnitIsLookedForTakesNothingOver() {
        RunCommand.ExecuteWorkRun left = leftWhilePublishing();
        fixture.runtime.duringTheList = () -> fixture.builds.registry.stop();

        fixture.builds.recover();

        assertEquals("publishing", rowOf(left).state());
        assertTrue(leases.find(left.runId()).orElseThrow().preserved(), "another worker may take it at once");
        assertEquals(List.of(), fixture.events);
    }

    @Test
    void aStopDuringOneTakeoverIsTheEndOfThem() {
        List<RunCommand.ExecuteWorkRun> left = List.of(leftWhilePublishing(), leftWhilePublishing());
        fixture.runtime.duringPublication = () -> fixture.builds.registry.stop();

        fixture.builds.recover();

        assertEquals(1, left.stream().filter(one -> leases.find(one.runId()).orElseThrow().preserved()).count());
        assertEquals(1, fixture.events.size(), fixture.events.toString());
    }

    /** The answers of the others were offered at the start of the pass. A broker that is away holds up each further one. */
    @Test
    void onlyWhatWasSettledIsSentBeforeAPublication() throws SQLException {
        leftWhilePublishing();
        RunCommand.ExecuteWorkRun dead = oldBuild();
        String waiting = fixture.waiting().runId();
        List<String> offered = new ArrayList<>();
        List<String> offeredBefore = new ArrayList<>();
        fixture.runtime.duringPublication = () -> offeredBefore.addAll(offered);
        fixture.builds.results = new RunResultReporter() {
            @Override
            public boolean report(RunResult result) {
                offered.add(result.runId());
                return !result.runId().equals(waiting);
            }
        };

        fixture.builds.recover();

        assertTrue(offeredBefore.contains(dead.runId()), offeredBefore.toString());
        assertTrue(offeredBefore.stream().filter(waiting::equals).count() <= 1, offeredBefore.toString());
    }

    /** Neither its place in the list nor a result that waits for the end of the pass may hold the report up. */
    @Test
    void aDeadBuildIsReportedBeforeAPublicationIsWaitedFor() throws SQLException {
        RunCommand.ExecuteWorkRun left = leftWhilePublishing();
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '9 days' WHERE run_id=?", left.runId());
        RunCommand.ExecuteWorkRun dead = oldBuild();
        List<RunResult> reportedBefore = new ArrayList<>();
        fixture.runtime.duringPublication = () -> reportedBefore.addAll(fixture.reported);

        fixture.builds.recover();

        assertEquals(1, reportedBefore.stream().filter(result -> result instanceof RunResult.RunFailed
                && result.runId().equals(dead.runId())).count());
        assertInstanceOf(RunResult.RunFinished.class, rowOf(left).terminal());
    }

    /** Many faults have the same class. Where it came from tells them apart, and its text may hold a secret. */
    @Test
    void aFailureIsLoggedWithTheRunAndWhereItCameFrom() {
        RunCommand.ExecuteWorkRun left = leftWhilePublishing();
        fixture.runtime.duringTheList = () -> {
            fixture.runtime.duringTheList = () -> { };
            throw new IllegalStateException("TEST-secret");
        };

        String logged = LoggedText.of(WorkRunWorker.class, fixture.builds::recover);

        assertTrue(logged.contains("retained work recovery deferred") && logged.contains(left.runId()), logged);
        assertTrue(logged.contains("UnfinishedWork.settle"), logged);
        assertFalse(logged.contains("TEST-secret"), logged);
    }

    /** As a worker leaves it that is gone. */
    private RunCommand.ExecuteWorkRun leftWhilePublishing() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        assertTrue(publications.claim(permitOf(held)));
        leases.preserve(held.runId());
        return held;
    }

    private void leaseOfALivingWorker(RunCommand.ExecuteWorkRun build) throws SQLException {
        leases.release(build.runId());
        execute("INSERT INTO runworker.run_lease(run_id,owner_id,heartbeat_at) VALUES (?,'TEST-living-worker',now())", build.runId());
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '9 days' WHERE run_id=?", build.runId());
    }

    private RunCommand.ExecuteWorkRun oldBuild() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.command();
        assertTrue(runs.claim(build).isClaimed());
        runs.saveUnit(build.runId(), HeldBuildFixture.unit(build.runId()));
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '2 days' WHERE run_id=?", build.runId());
        return build;
    }
}
