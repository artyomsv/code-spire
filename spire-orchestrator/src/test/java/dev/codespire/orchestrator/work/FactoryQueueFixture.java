package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.factory.RunResultSaga;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Prepared items whose builds wait, numbered from 81, and the real queue. */
abstract class FactoryQueueFixture extends WorkPreparedFixture {

    @Inject FactoryQueue queue;
    @Inject RunResultSaga saga;

    final List<String> items = new ArrayList<>();

    void buildsWait(int count) throws Exception {
        for (int n = 0; n < count; n++) {
            String id = admit("autonomous", 81 + items.size());
            register(id);
            items.add(id);
        }
    }

    UUID attempt(String id) {
        return store.load(id).progress().attemptId();
    }

    long runsOfTheTest() throws SQLException {
        return count("SELECT count(*) FROM factory_run WHERE repository_id=?", repository);
    }

    String effect(String table, UUID attempt) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT state FROM " + table + " WHERE attempt_id=?")) {
            ps.setObject(1, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    void checkpoint(RunCommand.ExecuteWorkRun build) {
        saga.on(new RunResult.RunWorkReady(build.runId(), build.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9));
    }
}
