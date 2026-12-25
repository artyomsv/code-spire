package dev.codespire.orchestrator.work;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.attention.AttentionQueries;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.FactoryRunProjection.QueuedRun;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The bell's rows for runs that are open after the slot limit. */
@QuarkusTest
@TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
class FactoryQueueAttentionRowsTest {

    private static final int LISTED = 5;

    private static final String WORKER = "TEST-bell-worker";

    private static final String NEWER = "TEST-bell-newer";

    @Inject javax.sql.DataSource dataSource;
    @Inject FactoryRunProjection runs;
    @Inject FactoryQueueAttentionRows attention;
    @Inject AttentionQueries queries;

    private final Set<String> made = new HashSet<>();

    @AfterEach
    void clean() throws SQLException {
        execute("DELETE FROM run_worker WHERE worker_id=?", WORKER);
        execute("DELETE FROM run_worker WHERE worker_id=?", NEWER);
        for (String run : made) {
            execute("DELETE FROM factory_run WHERE run_id=?", run);
        }
    }

    private void execute(String sql, String run) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, run);
            ps.executeUpdate();
        }
    }

    private String overdue(String subject) throws SQLException {
        String id = "run::github:TEST-WS/TEST-REPO:" + subject + "-" + UUID.randomUUID() + ":1";
        made.add(id);
        assertTrue(runs.queued(new QueuedRun(id, "codex", "TEST-MODEL", "main", "a".repeat(40), "TEST-branch", "TEST-bot", null), null, null));
        execute("UPDATE factory_run SET started_at=now()-interval '91 minutes' WHERE run_id=?", id);
        return id;
    }

    private List<AttentionView> rows() throws SQLException {
        List<AttentionView> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            attention.collect(c, rows);
        }
        return rows.stream().filter(row -> FactoryQueueAttentionRows.LIMIT_CODE.equals(row.code())).toList();
    }

    @Test
    void moreThanFiveRunsAreListedAsFiveAndOneSummary() throws SQLException {
        for (int n = 0; n <= LISTED; n++) {
            overdue("TEST-overdue");
        }

        List<AttentionView> rows = rows();

        assertEquals(LISTED + 1, rows.size());
        Set<String> named = new HashSet<>();
        rows.subList(0, LISTED).forEach(row -> named.add(row.subject()));
        assertEquals(LISTED, named.size());
        assertFalse(named.contains(null));
        AttentionView summary = rows.getLast();
        assertNull(summary.subject());
        assertNull(summary.dismiss(), "it stands for runs it does not name, so it cannot be dismissed");
    }

    /** Its thread is taken, so it still counts, and the row says that it does not. */
    @Test
    void aRunThatAWorkerStillListsHasNoRow() throws SQLException {
        String run = overdue("TEST-listed");
        execute("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at) VALUES (?,'DOCKER',1,1,now())", WORKER);
        execute("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) VALUES ('" + WORKER + "',?,true,now())", run);
        assertFalse(isInTheBell(run));

        for (String gone : List.of("seen_at=now()-interval '91 seconds'", "seen_at=now(),is_stopped=true")) {
            execute("UPDATE run_worker SET " + gone + " WHERE worker_id=?", WORKER);
            assertTrue(isInTheBell(run), gone);
        }
        execute("UPDATE run_worker SET is_stopped=false WHERE worker_id=?", WORKER);
        execute("UPDATE run_worker_hold SET is_held=false,seen_at=now()-interval '1 minute' WHERE hold_id=?", run);
        assertFalse(isInTheBell(run), "it left the list a moment ago, so it keeps its slot for its result");
        execute("UPDATE run_worker_hold SET seen_at=now()-interval '3 minutes' WHERE hold_id=?", run);
        assertTrue(isInTheBell(run), "its slot was given back");
    }

    /** The worker was killed, and its last status still counts for 90 s. The slot was given back already, so the row must say so. */
    @Test
    void aRunOfAWorkerWhosePartitionsMovedHasARow() throws SQLException {
        String run = overdue("TEST-moved");
        execute("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions)"
                + " VALUES (?,'DOCKER',1,1,now()-interval '50 seconds','{0}')", WORKER);
        execute("INSERT INTO run_worker_hold(worker_id,hold_id,is_held,seen_at) VALUES ('" + WORKER + "',?,true,now())", run);
        assertFalse(isInTheBell(run));

        execute("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions) VALUES (?,'DOCKER',1,1,now(),'{0}')", NEWER);
        assertTrue(isInTheBell(run));

        attention.dismiss(run);
        assertFalse(isInTheBell(run), "the row that is shown can be dismissed");
    }

    private boolean isInTheBell(String run) throws SQLException {
        return rows().stream().anyMatch(row -> run.equals(row.subject()));
    }

    /** A fix run's id holds the forge's own thread reference, and the dashboard calls the address as it is. */
    @Test
    void theRowOfARunWithAnOpaqueIdCanBeDismissed() throws SQLException {
        String run = overdue("TEST#42?a=b/c %2F");
        AttentionView row = rows().stream().filter(candidate -> run.equals(candidate.subject())).findFirst().orElseThrow();
        assertFalse(row.message().contains("other work"), "nobody knows whether another run took the slot");

        given().urlEncodingEnabled(false).when().post(row.dismiss()).then().statusCode(204);

        assertTrue(rows().stream().noneMatch(candidate -> run.equals(candidate.subject())));
        assertNull(acknowledgedAt("attention_ack_at", run), "a refused push has its own dismissal");
    }

    /** The run ended with a refused push while the dismissal of its slot row was on its way. */
    @Test
    void aLateDismissalHidesNoRefusedPush() throws SQLException {
        String run = overdue("TEST-late");
        String dismiss = rows().stream().filter(row -> run.equals(row.subject())).findFirst().orElseThrow().dismiss();
        execute("UPDATE factory_run SET status='push_gate_refused',blocked_changes='[]',ended_at=now() WHERE run_id=?", run);

        given().urlEncodingEnabled(false).when().post(dismiss).then().statusCode(204);

        assertNull(acknowledgedAt("slot_ack_at", run));
        assertTrue(queries.collect().stream().anyMatch(row -> run.equals(row.subject())), "the refusal is still in the bell");
    }

    /** Nobody saw a row about this run, so there is nothing to dismiss. */
    @Test
    void aRunInsideItsLimitIsNotDismissed() throws SQLException {
        String run = overdue("TEST-inside");
        execute("UPDATE factory_run SET agent_started_at=now() WHERE run_id=?", run);

        attention.dismiss(run);

        assertNull(acknowledgedAt("slot_ack_at", run));
    }

    @Test
    void aRunThatDoesNotExistIsNotFound() {
        given().when().post("/api/runs/TEST-none/slot-limit-ack").then().statusCode(404);
    }

    private Timestamp acknowledgedAt(String column, String run) throws SQLException {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT " + column + " FROM factory_run WHERE run_id=?")) {
            ps.setString(1, run);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getTimestamp(1);
            }
        }
    }
}
