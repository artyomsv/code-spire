package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.WorkRunBinding;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;

/** Finished builds in the tables, each with an id of its own, and what is owed for them. */
abstract class HeldObjectCase extends BuildStoreCase {

    @Inject
    HeldObjects objects;

    @Inject
    HeldDisks disks;

    @Inject
    WorkRunStore runs;

    final List<String> ids = new ArrayList<>();

    @AfterEach
    void deleteRuns() throws SQLException {
        for (String id : ids) {
            for (String table : List.of("work_run", "run_claim", "run_lease")) {
                changed("DELETE FROM runworker." + table + " WHERE run_id=?", id); // Not every case fills every table.
            }
        }
    }

    /** Sets up one row. A statement that finds no row would leave the case without what it is about. */
    void execute(String sql, String runId) throws SQLException {
        assertEquals(1, changed(sql, runId), sql);
    }

    private int changed(String sql, String runId) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            return ps.executeUpdate();
        }
    }

    RunCommand.ExecuteWorkRun command(UUID store) {
        String id = "TEST-held-object-" + UUID.randomUUID();
        ids.add(id);
        RunCommand.ExecuteWorkRun plain = new RunCommand.ExecuteWorkRun(new RunCommand.ExecuteRun(id,
                HeldRunLauncherTest.COMMAND.execution().repo(), "https://example.invalid/TEST/repo.git", "main",
                "a".repeat(40), "spire/TEST-build", "TEST-prompt", "TEST-harness", "TEST-model", "TEST-agent-image",
                List.of(), 60, "TEST-scm-ciphertext", "TEST-harness-ciphertext"),
                new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)));
        return store == null ? plain : plain.withStore(new SealedBuildStore(store, 1, "TEST-ciphertext"));
    }

    RunCommand.ExecuteWorkRun ready(UUID store) {
        RunCommand.ExecuteWorkRun build = command(store);
        runs.claim(build);
        runs.saveUnit(build.runId(), HeldBuildFixture.unit(build.runId()));
        runs.buildResult(HeldBuildFixture.ready(build));
        return build;
    }

    RunCommand.ExecuteWorkRun stored(UUID store) throws SQLException {
        RunCommand.ExecuteWorkRun build = ready(store);
        execute("UPDATE runworker.work_run SET stored_at=now(),stored_bytes=1,ready_sent_at=now() WHERE run_id=?", build.runId());
        return build;
    }

    RunCommand.ExecuteWorkRun finished(UUID store) {
        RunCommand.ExecuteWorkRun build = ready(store);
        runs.terminal(new RunResult.RunFailed(build.runId(), "CANCELLED", "TEST", false, null, List.of()));
        return build;
    }

    List<String> ofThisTest(List<String> found) {
        return found.stream().filter(ids::contains).toList();
    }

    List<String> owedDeletes() {
        return ofThisTest(objects.owedDeletes().stream().map(HeldObjects.Owed::runId).toList());
    }
}
