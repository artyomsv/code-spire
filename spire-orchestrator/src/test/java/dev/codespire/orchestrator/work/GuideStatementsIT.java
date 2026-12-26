package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The statements that the documents give to an operator, read from the documents and run as {@code psql} does: one after the
 * other, and without the search path of the service. A trigger function that names its tables without a schema fails there
 * and nowhere else, so every other test passed while the guide did not work (artyomsv/code-spire#680).
 *
 * <p>The tables of the run worker are made here from its own migrations: they are in one database with these in use.
 */
@QuarkusTest
class GuideStatementsIT {

    private static final String LOST = "docker:TEST-lost";
    private static final String OTHER = "docker:TEST-other";
    private static final Pattern BLOCK = Pattern.compile("^ *```sql\\n(.*?)^ *```$", Pattern.MULTILINE | Pattern.DOTALL);
    private static final Pattern WRITE = Pattern.compile("^\\s*(UPDATE|INSERT|DELETE)\\b.*", Pattern.DOTALL);

    @Inject
    DataSource dataSource;

    private String readme;
    private List<String> lostHost;

    @BeforeEach
    void readsTheGuide() throws Exception {
        Path root = repositoryRoot();
        Flyway.configure().dataSource(dataSource).schemas("runworker").defaultSchema("runworker")
                .locations("filesystem:" + root.resolve("spire-run-worker/src/main/resources/db/migration")).load().migrate();
        readme = textOf(root.resolve("deploy/README.md"));
        lostHost = blocks(part("**A host that will never come back.**", "#### Back to one host"));
        assertEquals(4, lostHost.size(), "look, repair, list and end");
        execute("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,host) VALUES ('TEST-guide-lost','DOCKER',1,1,now(),?)", LOST);
        execute("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,host) VALUES ('TEST-guide-other','DOCKER',1,1,now(),?)", OTHER);
    }

    @AfterEach
    void removesItsRows() throws SQLException {
        execute("DELETE FROM factory_run WHERE run_id LIKE 'TEST-guide-%'");
        execute("DELETE FROM run_worker WHERE worker_id LIKE 'TEST-guide-%'");
        execute("DROP SCHEMA runworker CASCADE");
    }

    /** A block that is new must be run by a test here too. */
    @Test
    void everyWritingBlockOfTheGuideIsRunHere() {
        List<String> writing = blocks(readme).stream()
                .filter(block -> statements(block).stream().anyMatch(one -> WRITE.matcher(one).matches())).toList();
        assertEquals(List.of(hostNames().getFirst(), hostNames().get(2), lostHost.get(1), lostHost.get(3)), writing);
    }

    @Test
    void theListHasOnlyTheRunsOfAWorkerThatIsGone() throws SQLException {
        String onTheLostHost = taken("held", "running", "TEST-guide-lost");
        String silent = run("silent", "running");
        execute("INSERT INTO runworker.run_claim(run_id,slot) VALUES (?,'execute')", silent);
        execute("INSERT INTO runworker.run_lease(run_id,owner_id,heartbeat_at) VALUES (?,'TEST-owner',now()-interval '11 minutes')", silent);
        String atWork = taken("at-work", "running", "TEST-guide-other");
        execute("INSERT INTO runworker.run_lease(run_id,owner_id) VALUES (?,'TEST-owner')", atWork);
        run("in-the-line", "queued");
        // A worker lists a command before it claims it. When it dies between the two, the broker gives the command to another one.
        hold(run("listed-and-not-claimed", "queued"), "TEST-guide-lost");

        List<String> listed = rows(lostHost.get(2)).stream().filter(run -> run.startsWith("TEST-guide-")).sorted().toList();

        assertEquals(List.of(onTheLostHost, silent), listed);
    }

    @Test
    void aRunOfTheLostHostIsEndedOnce() throws SQLException {
        String lost = taken("held", "running", "TEST-guide-lost");
        String end = lostHost.get(3).replace("<run>", lost);

        assertEquals(List.of(1), psql(end));
        assertEquals("failed SANDBOX_LOST", text("SELECT status || ' ' || failure_cause FROM factory_run WHERE run_id=?", lost));
        assertEquals(List.of(0), psql(end), "it has ended");
    }

    @Test
    void aRunThatNoWorkerTookIsNotEnded() throws SQLException {
        String waiting = run("in-the-line", "queued");
        assertEquals(List.of(0), psql(lostHost.get(3).replace("<run>", waiting)));
        assertEquals("queued", text("SELECT status FROM factory_run WHERE run_id=?", waiting));
    }

    @Test
    void theRepairTakesOnlyTheBuildsOfTheLostHost() throws SQLException {
        String onDisk = build("on-disk", LOST);
        String stored = build("stored", LOST);
        execute("UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-key',data_key='x',stored_at=now(),stored_bytes=1"
                + " WHERE run_id=?", stored);
        String ofTheOther = build("other", OTHER);
        execute("INSERT INTO runworker.work_guest(host,run_id) VALUES (?,?)", LOST, ofTheOther);
        assertEquals(List.of(onDisk, stored), rows(lostHost.get(0)).stream().sorted().toList());

        assertEquals(List.of(1, 1, 1, 2), psql(lostHost.get(1)));
        assertEquals(List.of(stored), rows(lostHost.get(0)));
        assertEquals("true false", text("SELECT (handoff_dropped_at IS NOT NULL) || ' ' || (released_at IS NOT NULL)"
                + " FROM runworker.work_run WHERE run_id=?", stored));
        assertEquals("false false", text("SELECT (handoff_dropped_at IS NOT NULL) || ' ' || (released_at IS NOT NULL)"
                + " FROM runworker.work_run WHERE run_id=?", ofTheOther));
        assertEquals(OTHER, text("SELECT held_host FROM factory_run WHERE run_id=?", ofTheOther));
    }

    @Test
    void aHostGetsItsNewName() throws SQLException {
        String build = build("renamed", LOST);
        execute("UPDATE runworker.work_run SET published_on=?,given_back_on=? WHERE run_id=?", LOST, LOST, build);
        execute("INSERT INTO runworker.work_verify(attempt_id,run_id,command,state,ran_on) VALUES (?::uuid,?,'x','running',?)",
                UUID.randomUUID().toString(), build, LOST);
        execute("INSERT INTO runworker.work_guest(host,run_id) VALUES (?,?)", LOST, build);

        assertEquals(List.of(1, 1, 1, 1, 1, 1, 1), psql(hostNames().getFirst().replace("<old>", LOST).replace("<new>", OTHER)));

        assertEquals(OTHER, text("SELECT held_host FROM factory_run WHERE run_id=?", build));
    }

    /** One of a worker of v0.6.1, of which only a volume is left. Any host closes one whose disk was dropped. */
    @Test
    void aBuildWithoutAHostIsListedAndGetsOne() throws SQLException {
        String unnamed = build("unnamed", null);
        execute("UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-key',data_key='x',stored_at=now(),stored_bytes=1,"
                + "handoff_dropped_at=now() WHERE run_id=?", build("dropped", null));
        execute("UPDATE runworker.work_run SET unit_spec='x' WHERE run_id<>?", build("without-a-unit", null));
        assertEquals(List.of(unnamed), rows(hostNames().get(1)));
        String naming = hostNames().get(2).replace("<host>", LOST).replace("<run_id>", unnamed);
        assertEquals(List.of(1), psql(naming));
        assertEquals(List.of(0), psql(naming), "it has a host");
        assertEquals(LOST, text("SELECT held_on FROM runworker.work_run WHERE run_id=?", unnamed));
    }

    /** docs/HISTORY.md, the way back from the version that hides tickets without a factory label. */
    @Test
    void theHiddenItemsAreShownAgain() throws Exception {
        Matcher found = Pattern.compile("`([^`]*UPDATE work_item SET left_out[^`]*)`")
                .matcher(textOf(repositoryRoot().resolve("docs/HISTORY.md")));
        assertTrue(found.find(), "docs/HISTORY.md does not say how the hidden items come back");
        assertEquals(1, psql(found.group(1)).size());
    }

    /** The statements for a new name, the list of the builds without a host, and the one that gives such a build a host. */
    private List<String> hostNames() {
        return blocks(part("### The name of the host", "### Several run workers"));
    }

    private String part(String from, String to) {
        int start = readme.indexOf(from);
        int end = readme.indexOf(to, start);
        assertTrue(start >= 0 && end > start, "deploy/README.md has no part from \"" + from + "\" to \"" + to + "\"");
        return readme.substring(start, end);
    }

    /** With the names of this test in the place of {@code <lost>}. */
    private static List<String> blocks(String text) {
        return BLOCK.matcher(text).results().map(block -> block.group(1).replace("<lost>", LOST)).toList();
    }

    private static List<String> statements(String block) {
        String code = String.join("\n", block.lines().filter(line -> !line.strip().startsWith("--")).toList());
        return Arrays.stream(code.split(";")).map(String::strip).filter(one -> !one.isEmpty()).toList();
    }

    /** The interface of the work on a connection with the search path of {@code psql}. */
    private interface Session<T> {
        T on(Statement statement) throws SQLException;
    }

    /** The path goes back with the connection, because the pool gives it to the next test as it is. */
    private <T> T asPsql(Session<T> session) throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement statement = c.createStatement()) {
            statement.execute("SET search_path TO \"$user\", public");
            try {
                return session.on(statement);
            } finally {
                statement.execute("ROLLBACK");
                statement.execute("SET search_path TO orchestrator");
            }
        }
    }

    /** @return how many rows each write changed; the other statements of the block are run and not counted */
    private List<Integer> psql(String block) throws SQLException {
        return asPsql(statement -> {
            List<Integer> changed = new ArrayList<>();
            for (String one : statements(block)) {
                statement.execute(one);
                if (WRITE.matcher(one).matches()) {
                    changed.add(statement.getUpdateCount());
                }
            }
            return changed;
        });
    }

    /** The first column of a query. */
    private List<String> rows(String query) throws SQLException {
        return asPsql(statement -> {
            List<String> found = new ArrayList<>();
            try (ResultSet rs = statement.executeQuery(query)) {
                while (rs.next()) {
                    found.add(rs.getString(1));
                }
            }
            return found;
        });
    }

    private String run(String name, String status) throws SQLException {
        String runId = "TEST-guide-" + name;
        execute("""
                INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status, harness, model,
                                         base_branch, base_commit, branch)
                VALUES (?, 'github', 'TEST-guide', 'TEST-REPO', 'TEST-SUBJECT', 1, ?, 'TEST-harness', 'TEST-MODEL',
                        'TEST-base', 'TEST-commit', 'TEST-branch')
                """, runId, status);
        return runId;
    }

    private String taken(String name, String status, String worker) throws SQLException {
        String runId = run(name, status);
        execute("INSERT INTO runworker.run_claim(run_id,slot) VALUES (?,'execute')", runId);
        hold(runId, worker);
        return runId;
    }

    private void hold(String runId, String worker) throws SQLException {
        execute("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) VALUES (?,?,true,now())", worker, runId);
    }

    /** A finished build that waits, in the tables of both services. */
    private String build(String name, String host) throws SQLException {
        String runId = run(name, "awaiting_delivery");
        execute("UPDATE factory_run SET held_host=? WHERE run_id=?", host, runId);
        execute("INSERT INTO runworker.work_run(run_id,binding,execution,state,ready_result,held_by,held_on)"
                + " VALUES (?,repeat('a',64),'x','ready','x','DOCKER',?)", runId, host);
        return runId;
    }

    private void execute(String sql, String... values) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, values);
            ps.executeUpdate();
        }
    }

    private String text(String sql, String... values) throws SQLException {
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

    private static String textOf(Path file) throws IOException {
        return Files.readString(file).replace("\r\n", "\n");
    }

    private static Path repositoryRoot() throws IOException {
        Path candidate = Path.of("").toRealPath();
        while (candidate != null && !Files.exists(candidate.resolve("deploy/README.md"))) {
            candidate = candidate.getParent();
        }
        if (candidate == null) {
            throw new IllegalStateException("No deploy/README.md above " + Path.of("").toRealPath());
        }
        return candidate;
    }
}
