package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The query an operator runs before an update, as docs/HISTORY.md prints it ("Upgrading from v0.4.0"). It must count every
 * work that can go on without a person, and nothing that rests for ever: else the operator updates too early, or never.
 *
 * <p>Other tests leave rows in this database, so each count is compared with the one from before this test's own rows.
 */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryDrainQueryIT extends FactoryQueueFixture {

    private static final Pattern QUERY = Pattern.compile("## Upgrading from v0\\.4\\.0\\n.*?```sql\\n(.*?)```", Pattern.DOTALL);
    private static final Pattern LITERAL = Pattern.compile("'([a-z_]+)'");
    private static final Set<String> NOTHING = Set.of();

    private final Map<String, Long> before = new LinkedHashMap<>();
    private String query;
    private String item;
    private String run;

    /** One item with a row in every effect table, and nothing left to do. */
    @BeforeEach
    void anItemThatIsDone() throws Exception {
        Matcher found = QUERY.matcher(Files.readString(repositoryRoot().resolve("docs/HISTORY.md")).replace("\r\n", "\n"));
        assertTrue(found.find(), "docs/HISTORY.md has no query under Upgrading from v0.4.0");
        query = found.group(1);
        before.putAll(counts());

        buildsWait(1);
        item = items.getFirst();
        assertEquals(Set.of("builds"), open(), "a build that waits for its first pass");
        queue.pass();
        assertEquals(Set.of("runs"), open(), "a build that was sent");
        run = heldCommands.getFirst().runId();
        UUID attempt = attempt(item);
        executeWith("UPDATE factory_run SET status='cancelled',ended_at=now() WHERE run_id=?", run);
        executeWith("UPDATE work_run_effect SET ready_payload='x',ready_processed=true,result_payload='x',result_processed=true WHERE run_id=?", run);
        executeWith("INSERT INTO work_verify_effect(attempt_id,work_item_id,generation,run_id,head,state,outcome,result)"
                + " VALUES (?,?,1,?,?,'applied','PASSED','x')", attempt, item, run, "b".repeat(40));
        executeWith("INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state,permit,permit_expires_at,request)"
                + " VALUES (?,?,1,?,'delivered','x',now(),'x')", attempt, item, run);
        executeWith("INSERT INTO work_prepare_effect(attempt_id,work_item_id,generation,kind,state) VALUES (?,?,1,'PLAN','done')", attempt, item);
        executeWith("INSERT INTO work_land_effect(effect_id,work_item_id,generation,item_revision,pr_number,approved_head,state)"
                + " VALUES (?,?,1,1,901,?,'fixing')", attempt, item, "b".repeat(40));
        itemIs("complete", "completed", "all_phases_completed");
    }

    @Test
    void onlyAnOutstandingCloseSendNeedsDraining() throws Exception {
        String history = Files.readString(repositoryRoot().resolve("docs/HISTORY.md")).replace("\r\n", "\n");
        String section = history.substring(history.indexOf("### Draining restart requests after V166"));
        query = section.split("```sql\n")[1].split("```")[0];
        before.putAll(counts());
        executeWith("""
                INSERT INTO work_restart_close(work_item_id,generation,revision,repository_id,review_id,pr_number,
                    target_digest,source_branch,target_branch,head,choice,binding,requested_by,note,state)
                VALUES (?,1,1,?,?,901,'TEST-digest','TEST-work','main',?,'START_OVER','TEST-binding','TEST-admin','x','sending')
                """, item, UUID.randomUUID(), "TEST-review-" + item, "b".repeat(40));
        assertEquals(Set.of("restart closes"), open());
        assertEquals(Set.of("sending", "uncertain", "closed", "applied"), states("work_restart_close", "state"));
        for (String state : Set.of("uncertain", "closed", "applied")) {
            executeWith("UPDATE work_restart_close SET state=? WHERE work_item_id=?", state, item);
            assertEquals(NOTHING, open());
        }
    }

    @Test
    void anOldFixThatLandedCountsNothing() throws Exception {
        assertEquals(NOTHING, open());
    }

    /** The states come from the constraint of the table, so a new one fails here until somebody decides. */
    @Test
    void everyStateOfAnEffectIsDecided() throws Exception {
        itemIs("land", "active", "phase_started");
        everyState("work_prepare_effect", new Decided("drafts", Set.of("pending", "uncertain", "sent"),
                Set.of("done", "refused")));
        everyState("work_verify_effect", new Decided("checks", Set.of("pending", "uncertain", "sent", "reported"),
                Set.of("applied", "refused")));
        everyState("work_delivery_effect", new Decided("deliveries", Set.of("pending", "publishing", "pushed", "proposing"),
                Set.of("delivered", "refused")));
        everyState("work_land_effect", new Decided("lands", Set.of("pending", "checking", "waiting_checks", "merging", "uncertain"),
                Set.of("merged", "cleaning", "done", "handed", "fixing", "closed", "refused")));
        executeWith("UPDATE work_run_effect SET result_payload=NULL WHERE run_id=?", run);
        everyState("work_run_effect", new Decided("builds", Set.of("pending", "uncertain"),
                Set.of("sent", "refused")));
    }

    /** The states of one table: the ones that the row {@code name} of the query counts, and the ones that rest. */
    private record Decided(String name, Set<String> counted, Set<String> resting) {

        Set<String> all() {
            Set<String> all = new TreeSet<>(counted);
            all.addAll(resting);
            return all;
        }
    }

    private void everyState(String table, Decided decided) throws SQLException {
        assertEquals(decided.all(), states(table, "state"), table);
        for (String state : decided.all()) {
            executeWith("UPDATE " + table + " SET state=? WHERE work_item_id=?", state, item);
            assertEquals(decided.counted().contains(state) ? Set.of(decided.name()) : NOTHING, open(), table + " " + state);
        }
        executeWith("UPDATE " + table + " SET state='refused' WHERE work_item_id=?", item);
    }

    @Test
    void everyStatusOfARunIsDecided() throws Exception {
        Set<String> counted = Set.of("queued", "running", "dispatch_uncertain");
        Set<String> known = states("factory_run", "status");
        assertTrue(known.containsAll(counted), known.toString());
        // A failed run must name its cause, and a refused one its changes.
        executeWith("UPDATE factory_run SET failure_cause='AGENT_FAILED',blocked_changes='[]',pushed_ref=NULL WHERE run_id=?", run);
        for (String status : known) {
            boolean isOpen = counted.contains(status) || "awaiting_delivery".equals(status);
            executeWith("UPDATE factory_run SET status=?,ended_at=" + (isOpen ? "NULL" : "now()") + " WHERE run_id=?", status, run);
            assertEquals(counted.contains(status) ? Set.of("runs") : NOTHING, open(), status);
        }
    }

    /** The result of a build comes in steps, and its item does not go on before the last one. */
    @Test
    void aBuildWhoseResultIsNotAppliedCounts() throws Exception {
        executeWith("UPDATE work_run_effect SET ready_payload=NULL,ready_processed=false,result_payload=NULL WHERE run_id=?", run);
        assertEquals(NOTHING, open(), "a run that ended with nothing to apply");
        executeWith("UPDATE factory_run SET status='awaiting_delivery',ended_at=NULL WHERE run_id=?", run);
        assertEquals(Set.of("builds"), open(), "ended, and its result is not stored yet");

        executeWith("UPDATE factory_run SET status='cancelled',ended_at=now() WHERE run_id=?", run);
        executeWith("UPDATE work_run_effect SET ready_payload='x' WHERE run_id=?", run);
        assertEquals(Set.of("builds"), open(), "stored, and it is applied also when the run was cancelled since");
    }

    @Test
    void whatAPersonTookOverCountsNothing() throws Exception {
        executeWith("UPDATE work_delivery_effect SET state='proposing' WHERE work_item_id=?", item);
        executeWith("UPDATE work_land_effect SET state='uncertain' WHERE work_item_id=?", item);
        for (String status : Set.of("suspended", "retired")) {
            itemIs("land", status, "TEST-taken-over");
            assertEquals(NOTHING, open(), status);
        }
        itemIs("deliver", "active", "phase_started");
        assertEquals(Set.of("deliveries"), open());
    }

    @Test
    void aTicketThatIsPreparedByItselfCounts() throws Exception {
        preparedAs("composed", "specification_required", Set.of("tickets to prepare"));
        preparedAs("generated", "specification_to_write", Set.of("tickets to prepare"));
        preparedAs("generated", "plan_to_write", Set.of("tickets to prepare"));
        preparedAs("generated", "specification_required", NOTHING);
        preparedAs("composed", "plan_to_write", NOTHING);

        preparedAs("composed", "specification_required", Set.of("tickets to prepare"));
        executeWith("INSERT INTO work_item_preparation_attempt(work_item_id,generation,reason,attempts,retry_after)"
                + " VALUES (?,1,'TEST-refused',4,now())", item);
        assertEquals(Set.of("tickets to prepare"), open());
        executeWith("UPDATE work_item_preparation_attempt SET attempts=5 WHERE work_item_id=?", item);
        assertEquals(NOTHING, open(), "a repository with no build setup is refused for ever");
    }

    private void preparedAs(String mode, String reason, Set<String> expected) throws SQLException {
        itemIs("spec", "awaiting_input", reason);
        executeWith("UPDATE work_item SET preparation_mode=? WHERE id=?", mode, item);
        assertEquals(expected, open(), mode + " " + reason);
    }

    @Test
    void aReviewThatCanStartAFixCounts() throws Exception {
        for (String reason : Set.of("review_in_progress", "review_waits_on_conflict", "review_fix_waits_for_manual_fix")) {
            reviewIs(reason, "2 hours", Set.of("reviews"));
        }
        for (String reason : Set.of("phase_started", "review_result_pending", "review_skipped", "review_failed")) {
            reviewIs(reason, "1 minute", Set.of("reviews"));
            reviewIs(reason, "2 hours", NOTHING);
        }
        reviewIs("review_blockers_open", "1 minute", NOTHING);
        itemIs("review", "awaiting_input", "review_in_progress");
        assertEquals(NOTHING, open(), "a person has it");
    }

    private void reviewIs(String reason, String age, Set<String> expected) throws SQLException {
        itemIs("review", "active", reason);
        executeWith("UPDATE work_item SET updated_at=now()-?::interval WHERE id=?", age, item);
        assertEquals(expected, open(), reason + " " + age);
    }

    private void itemIs(String phase, String status, String reason) throws SQLException {
        executeWith("UPDATE work_item SET phase=?,workflow_status=?,reason=?,updated_at=now() WHERE id=?", phase, status, reason, item);
    }

    /** The rows of the query that count more than before this test. */
    private Set<String> open() throws SQLException {
        Set<String> open = new TreeSet<>();
        counts().forEach((name, count) -> {
            if (count > before.get(name)) {
                open.add(name);
            }
        });
        return open;
    }

    private Map<String, Long> counts() throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        try (Connection c = dataSource.getConnection(); Statement statement = c.createStatement()) {
            assertFalse(statement.execute(query), "the first statement sets the schema");
            assertTrue(statement.getMoreResults(), "the second one is the query");
            try (ResultSet rs = statement.getResultSet()) {
                while (rs.next()) {
                    counts.put(rs.getString(1), rs.getLong(2));
                }
            }
        }
        return counts;
    }

    /** What the constraint on this column alone allows; one over two columns names only some of the values. */
    private Set<String> states(String table, String column) throws SQLException {
        Set<String> states = new TreeSet<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT pg_get_constraintdef(k.oid) FROM pg_constraint k JOIN pg_attribute a ON a.attrelid=k.conrelid AND k.conkey=ARRAY[a.attnum]"
                        + " WHERE k.conrelid=?::regclass AND k.contype='c' AND a.attname=?")) {
            ps.setString(1, table);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LITERAL.matcher(rs.getString(1)).results().forEach(literal -> states.add(literal.group(1)));
                }
            }
        }
        return states;
    }

    private static Path repositoryRoot() throws IOException {
        Path candidate = Path.of("").toRealPath();
        while (candidate != null && !Files.exists(candidate.resolve("docs/HISTORY.md"))) {
            candidate = candidate.getParent();
        }
        if (candidate == null) {
            throw new IllegalStateException("No docs/HISTORY.md above " + Path.of("").toRealPath());
        }
        return candidate;
    }
}
