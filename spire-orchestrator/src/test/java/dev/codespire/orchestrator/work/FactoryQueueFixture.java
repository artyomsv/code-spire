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

    /**
     * For a test that names its workers and their partitions. What other tests left open can have a partition of its own, 0 for
     * example, and would count for the worker of this test that reads it. Here it is in the list of a worker that takes no more
     * work, so it takes no slot. Call it before the test makes rows: those count as always.
     */
    void theRestIsElsewhere() throws SQLException {
        executeWith("DELETE FROM run_worker");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions) VALUES ('TEST-rest','DOCKER',0,1,now(),'{}')");
        executeWith("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) SELECT 'TEST-rest',run_id,true,now() FROM factory_run"
                + " UNION SELECT 'TEST-rest',attempt_id::text,true,now() FROM work_verify_effect");
    }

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
