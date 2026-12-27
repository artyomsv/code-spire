package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Which finished builds the retention sweep is given, against a real database. Every row here is a TEST row. */
@QuarkusTest
class WorkRunStoreRetentionTest {
    private static final Duration WEEK = Duration.ofDays(7);

    @Inject
    WorkRunStore store;

    @Inject
    HeldReleases releases;

    @Inject
    DataSource dataSource;

    @Inject
    RunRuntime runtime;

    private final List<String> ids = new ArrayList<>();

    @AfterEach
    void deleteExactFixtures() throws Exception {
        try (Connection c = dataSource.getConnection()) {
            for (String id : ids) {
                for (String table : List.of("work_run", "run_claim", "run_lease")) {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM runworker." + table + " WHERE run_id=?")) {
                        ps.setString(1, id);
                        ps.executeUpdate();
                    }
                }
            }
        }
    }

    private RunCommand.ExecuteRun execution() {
        String id = "TEST-retention-" + UUID.randomUUID();
        ids.add(id);
        return new RunCommand.ExecuteRun(id, new RepoRef("TEST-workspace", "TEST-repo"),
                "https://example.invalid/TEST/repo.git", "main", "a".repeat(40), "spire/TEST-build", "TEST-prompt",
                "TEST-harness", "TEST-model", "TEST-agent-image", List.of(), 60, "TEST-scm-ciphertext",
                "TEST-harness-ciphertext");
    }

    private static RunCommand.ExecuteWorkRun build(RunCommand.ExecuteRun execution) {
        return new RunCommand.ExecuteWorkRun(execution, new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)));
    }

    /** A build that was claimed and whose unit was about to be created. */
    private String building(RunCommand.ExecuteWorkRun command) {
        ContainerSpec part = new ContainerSpec("TEST-image", List.of("TEST-command"), Map.of(), List.of());
        assertTrue(store.claim(command).isClaimed());
        store.saveUnit(command.runId(), new RunUnitSpec(command.runId(), part, part, part, EnterpriseEnvironment.NONE,
                EgressPolicy.OFF, 64 * 1024 * 1024, 500_000_000, 16 * 1024 * 1024, Duration.ofSeconds(60)));
        return command.runId();
    }

    /** A build that failed, so its work can no longer be published, and that ended {@code ago}. */
    private String failed(Duration ago) throws Exception {
        String id = building(build(execution()));
        store.terminal(new RunResult.RunFailed(id, "PUBLISHER_FAILED", "TEST no checkpoint", false, null, List.of()));
        set(id, "updated_at=now() - (" + ago.toSeconds() + " * interval '1 second')");
        return id;
    }

    private void set(String id, String assignment) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE runworker.work_run SET " + assignment + " WHERE run_id=?")) {
            ps.setString(1, id);
            assertEquals(1, ps.executeUpdate());
        }
    }

    private String text(String id, String column) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT " + column + "::text FROM runworker.work_run WHERE run_id=?")) {
            ps.setString(1, id);
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                return row.getString(1);
            }
        }
    }

    /** Only this test's rows: the database may hold others. */
    private List<String> due() {
        return releases.due(WEEK).stream().map(held -> held.execution().runId()).filter(ids::contains).toList();
    }

    @Test
    void aClaimSaysWhichArmHoldsTheBuildAndWhatItStartsFrom() throws Exception {
        String first = building(build(execution()));
        String retried = building(build(execution().fromCheckpoint(first, "b".repeat(40))));

        assertEquals(runtime.type().name(), text(first, "held_by"));
        assertNull(text(first, "start_from_run_id"));
        assertEquals(first, text(retried, "start_from_run_id"));
    }

    @Test
    void onlyAFinishedBuildOlderThanTheRetentionIsDue() throws Exception {
        String old = failed(WEEK.plusHours(1));
        String young = failed(WEEK.minusHours(1));
        String building = building(build(execution()));
        set(building, "updated_at=now() - interval '30 days'");

        assertEquals(List.of(old), due());
        assertNotNull(text(old, "release_checked_at"), "a row that was looked at says so");
        assertNull(text(young, "release_checked_at"));
    }

    @Test
    void aBuildThatWaitsForAPersonIsNeverDueHoweverOldItIs() throws Exception {
        RunCommand.ExecuteWorkRun command = build(execution());
        String ready = building(command);
        store.buildResult(new RunResult.RunWorkReady(ready, command.work(), "b".repeat(40), List.of("TEST-file"),
                Map.of("INPUT", 7L), 12));
        set(ready, "updated_at=now() - interval '30 days'");

        assertEquals(List.of(), due());
    }

    @Test
    void aBuildThatNeverGotAsFarAsAUnitIsNeverDue() throws Exception {
        RunCommand.ExecuteWorkRun command = build(execution());
        assertTrue(store.claim(command).isClaimed());
        store.terminal(new RunResult.RunFailed(command.runId(), "CANCELLED", "TEST before the start", false, null, List.of()));
        set(command.runId(), "updated_at=now() - interval '30 days'");

        assertEquals(List.of(), due());
    }

    /** The retry reads the bundles of the run it starts from, for as long as it builds. */
    @Test
    void theWorkABuildInProgressStartsFromIsKeptAndIsDueOnceThatBuildHasEnded() throws Exception {
        String old = failed(WEEK.plusHours(1));
        String retry = building(build(execution().fromCheckpoint(old, "b".repeat(40))));

        assertEquals(List.of(), due());

        store.terminal(new RunResult.RunFailed(retry, "PUBLISHER_FAILED", "TEST no checkpoint", false, null, List.of()));

        assertEquals(List.of(old), due());
    }

    @Test
    void aReleasedBuildAndOneThatAwaitsItsRemovalAreNotDue() throws Exception {
        String released = failed(WEEK.plusHours(1));
        String pending = failed(WEEK.plusHours(1));
        store.released(released);
        set(pending, "release_pending=true");

        assertEquals(List.of(), due());
        assertNotNull(text(released, "released_at"));
    }

    /**
     * Rows nobody could release must not keep the rows behind them waiting for ever. A sweep takes 20: after 20 older
     * rows were looked at and stayed, a newer row that was never looked at is still in the next sweep.
     */
    @Test
    void aRowThatWasNeverLookedAtComesBeforeRowsThatWere() throws Exception {
        for (int i = 0; i < 20; i++) {
            failed(WEEK.plusDays(3));
        }
        assertEquals(20, due().size());
        String never = failed(WEEK.plusHours(1));

        assertTrue(due().contains(never), "the sweep took 20 rows it had looked at before, and not the new one");
    }

    /** Another arm's worker cannot see the unit: the row is neither given to it nor recorded as gone by it. */
    @Test
    void aBuildAnotherArmHoldsIsNeitherDueHereNorCalledGoneFromHere() throws Exception {
        String elsewhere = failed(WEEK.plusHours(1));
        set(elsewhere, "held_by='TEST-another-arm',held_on='test-another-arm:TEST-host'");

        assertEquals(List.of(), due());
        assertFalse(store.released(elsewhere));
        assertNull(text(elsewhere, "released_at"));
    }

    /** An owed removal is of the arm that holds the unit: another arm's worker would find nothing and call it done. */
    @Test
    void anOwedRemovalIsGivenOnlyToTheArmThatHoldsTheUnit() throws Exception {
        // Old, so both are among the first 20 owed removals whatever else the database holds.
        String here = failed(Duration.ofDays(400));
        String elsewhere = failed(Duration.ofDays(400));
        set(here, "release_pending=true");
        set(elsewhere, "release_pending=true,held_by='TEST-another-arm',held_on='test-another-arm:TEST-host'");

        List<String> owed = store.awaitingRelease().stream().map(held -> held.execution().runId()).filter(ids::contains)
                .toList();

        assertEquals(List.of(here), owed);
    }

    /** The sweep asks again for each row just before it removes the work: a retry may have started meanwhile. */
    @Test
    void aRowIsNoLongerDueOnceABuildStartsFromItOrItIsReleased() throws Exception {
        String old = failed(WEEK.plusHours(1));
        String released = failed(WEEK.plusHours(1));
        assertTrue(releases.stillDue(old));

        building(build(execution().fromCheckpoint(old, "b".repeat(40))));
        store.released(released);

        assertFalse(releases.stillDue(old));
        assertFalse(releases.stillDue(released));
    }

    @Test
    void aBuildOfThisArmWhoseUnitIsGoneIsRecordedAndIsNotDueAgain() throws Exception {
        String gone = failed(WEEK.plusHours(1));

        assertTrue(store.released(gone));

        assertNotNull(text(gone, "released_at"));
        assertEquals(List.of(), due());
    }
}
