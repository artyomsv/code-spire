package dev.codespire.orchestrator.work;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;

/** Publish only committed cost changes. A failed NOTIFY rolls back the dequeue with it. */
@ApplicationScoped
public class WorkCostPublisher {
    @Inject DataSource dataSource;

    // Resolve charge recipients after commit, locking runs in order through publication.
    // A later reassignment queues both owners itself, including on attach or detach.
    static final String PUBLISH = """
            WITH changes AS (
                DELETE FROM work_cost_change WHERE id IN (
                    SELECT id FROM work_cost_change ORDER BY id LIMIT 500 FOR UPDATE SKIP LOCKED
                ) RETURNING item_id, run_id
            ), owners AS (
                SELECT work_item_id FROM factory_run
                 WHERE run_id IN (SELECT run_id FROM changes)
                 ORDER BY run_id FOR SHARE
            ), recipients AS (
                SELECT item_id FROM changes UNION SELECT work_item_id FROM owners
            )
            SELECT pg_notify('work_item_changed', item_id) FROM recipients WHERE item_id IS NOT NULL
            """;

    @Scheduled(every = "${spire.work-cost-change-interval:1s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    public void publish() throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(PUBLISH);
        }
    }
}
