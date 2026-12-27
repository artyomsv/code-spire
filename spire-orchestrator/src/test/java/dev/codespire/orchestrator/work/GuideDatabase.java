package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/**
 * The tables of both services, for the statements that the documents give to an operator. Those of the run worker are made
 * from its own migrations: they are in one database with these in use.
 */
final class GuideDatabase {

    static final String LOST = "docker:TEST-lost";
    static final String OTHER = "docker:TEST-other";

    /** On {@link #LOST}, and silent for longer than the two hours of the guide. */
    static final String LOST_WORKER = "TEST-guide-lost";
    static final String OTHER_WORKER = "TEST-guide-other";

    private static final Pattern WRITE = Pattern.compile("^\\s*(UPDATE|INSERT|DELETE)\\b.*", Pattern.DOTALL);

    private final DataSource dataSource;

    GuideDatabase(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    static boolean isWrite(String statement) {
        return WRITE.matcher(statement).matches();
    }

    void open() throws Exception {
        Flyway.configure().dataSource(dataSource).schemas("runworker").defaultSchema("runworker")
                .locations("filesystem:" + GuideText.repositoryRoot().resolve("spire-run-worker/src/main/resources/db/migration")).load().migrate();
        worker(LOST_WORKER, LOST, "3 hours");
        worker(OTHER_WORKER, OTHER, "0 seconds");
    }

    void close() throws SQLException {
        execute("DELETE FROM factory_run WHERE run_id LIKE 'TEST-guide-%'");
        execute("DELETE FROM run_worker WHERE worker_id LIKE 'TEST-guide-%'");
        execute("DROP SCHEMA runworker CASCADE");
    }

    private void worker(String id, String host, String silence) throws SQLException {
        execute("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,host) VALUES (?,'DOCKER',1,1,now()-?::interval,?)",
                id, silence, host);
        execute("INSERT INTO runworker.run_host(host,arm,seen_at) VALUES (?,'DOCKER',now()-?::interval)", host, silence);
    }

    /** The interface of the work on a connection with the search path of {@code psql}. */
    private interface Session<T> {
        T on(Statement statement) throws SQLException;
    }

    /** The path and the views go back with the connection, because the pool gives it to the next test as it is. */
    private <T> T asPsql(Session<T> session) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement statement = c.createStatement()) {
            statement.execute("SET search_path TO \"$user\", public");
            try {
                return session.on(statement);
            } finally {
                statement.execute("ROLLBACK");
                statement.execute("DISCARD TEMP");
                statement.execute("SET search_path TO orchestrator");
            }
        }
    }

    /** @return how many rows each write changed; the other statements of the block are run and not counted */
    List<Integer> psql(String block) throws SQLException {
        return asPsql(statement -> {
            List<Integer> changed = new ArrayList<>();
            for (String one : GuideText.statements(block)) {
                statement.execute(one);
                if (isWrite(one)) {
                    changed.add(statement.getUpdateCount());
                }
            }
            return changed;
        });
    }

    /** The first column of the query at the end of the block. */
    List<String> rows(String block) throws SQLException {
        return asPsql(statement -> {
            for (String one : GuideText.statements(block)) {
                statement.execute(one);
            }
            List<String> found = new ArrayList<>();
            try (ResultSet rs = statement.getResultSet()) {
                while (rs.next()) {
                    found.add(rs.getString(1));
                }
            }
            return found;
        });
    }

    String run(String name, String status) throws SQLException {
        String runId = "TEST-guide-" + name;
        execute("""
                INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status, harness, model,
                                         base_branch, base_commit, branch)
                VALUES (?, 'github', 'TEST-guide', 'TEST-REPO', 'TEST-SUBJECT', 1, ?, 'TEST-harness', 'TEST-MODEL',
                        'TEST-base', 'TEST-commit', 'TEST-branch')
                """, runId, status);
        return runId;
    }

    /** A run that a worker claimed some time ago. */
    String claimed(String name, String status) throws SQLException {
        String runId = run(name, status);
        claim(runId, "20 minutes");
        return runId;
    }

    void claim(String runId, String age) throws SQLException {
        execute("INSERT INTO runworker.run_claim(run_id,slot,claimed_at) VALUES (?,'execute',now()-?::interval)", runId, age);
    }

    /** The worker said that it has the run in its hands. */
    void hold(String runId, String worker) throws SQLException {
        execute("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) VALUES (?,?,true,now())", worker, runId);
    }

    void lease(String runId, String age) throws SQLException {
        execute("INSERT INTO runworker.run_lease(run_id,owner_id,heartbeat_at) VALUES (?,'TEST-owner',now()-?::interval)", runId, age);
    }

    /** A check that has not ended. */
    void check(String runId, String host) throws SQLException {
        execute("INSERT INTO runworker.work_verify(attempt_id,run_id,command,state,ran_on) VALUES (?::uuid,?,'x','running',?)",
                UUID.randomUUID().toString(), runId, host);
    }

    /** A finished build that waits, in the tables of both services. */
    String build(String name, String host) throws SQLException {
        String runId = run(name, "awaiting_delivery");
        execute("UPDATE factory_run SET held_host=? WHERE run_id=?", host, runId);
        execute("INSERT INTO runworker.work_run(run_id,binding,execution,state,ready_result,held_by,held_on)"
                + " VALUES (?,repeat('a',64),'x','ready','x','DOCKER',?)", runId, host);
        return runId;
    }

    void execute(String sql, String... values) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, values);
            ps.executeUpdate();
        }
    }

    String text(String sql, String... values) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, values);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private static void bind(PreparedStatement ps, String... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            ps.setString(i + 1, values[i]);
        }
    }
}
