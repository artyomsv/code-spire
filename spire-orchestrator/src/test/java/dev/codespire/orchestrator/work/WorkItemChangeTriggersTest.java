package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.LandSettings;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The database says which work item changed (spec §4.2): a committed write to a table a work-item screen reads sends
 * that item's id, a table that affects many items sends {@code '*'}, and bookkeeping that no screen shows sends nothing.
 */
@QuarkusTest
@TestSecurity(user = "TEST-operator", roles = "spire-admin")
class WorkItemChangeTriggersTest extends WorkFixture {

    private static final Duration QUIET = Duration.ofMillis(300);
    private static final String HEAD = "0".repeat(40);
    private static final String SHA = "a".repeat(64);
    private static final long GENERATION = 999;
    private static final Timestamp SINCE = Timestamp.from(Instant.parse("2026-01-01T00:00:00Z"));

    @Inject LandSettings landSettings;

    @BeforeEach
    void admitTheItem() throws Exception {
        intake.accept(signed("900123"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"work_item", "work_item_gate", "work_run_effect", "work_land_effect", "work_item_preparation_attempt",
            "work_tracker_outbox", "work_step_summary", "work_item_artifact"})
    void aCommittedWriteToEachItemTableNotifiesItsId(String table) throws Exception {
        ItemRow row = itemRow(table);
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            executeWith(row.insert(), row.insertValues());
            assertEquals(List.of(row.itemId()), tap.drain(QUIET), table + ": insert");
            executeWith(row.update(), row.key());
            assertEquals(List.of(row.itemId()), tap.drain(QUIET), table + ": update of a shown column");
            executeWith(row.delete(), row.key());
            assertEquals(List.of(row.itemId()), tap.drain(QUIET), table + ": delete");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"repository_land_settings", "repository_agent_internet", "repository", "work_source", "work_source_actor", "scm_provider", "repository_account", "work_repository_policy"})
    void aWriteToEachSharedTableNotifiesEveryItem(String table) throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            switch (table) {
                case "repository_land_settings" -> {
                    executeWith("INSERT INTO repository_land_settings(repository_id,merge_method,ticket_rule,fix_attempts,updated_by) VALUES (?,'merge','comment',0,'TEST-operator')", repository);
                    assertTrue(tap.drain(QUIET).contains("*"), "insert");
                    executeWith("UPDATE repository_land_settings SET fix_attempts=1 WHERE repository_id=?", repository);
                }
                case "repository_agent_internet" -> {
                    executeWith("INSERT INTO repository_agent_internet(repository_id,mode,updated_by) VALUES (?,'open','TEST-operator')", repository);
                    assertTrue(tap.drain(QUIET).contains("*"), "insert");
                    executeWith("UPDATE repository_agent_internet SET mode='off' WHERE repository_id=?", repository);
                }
                case "repository" -> executeWith("UPDATE repository SET reviewer_may_approve = NOT reviewer_may_approve WHERE id=?", repository);
                case "work_source" -> executeWith("UPDATE work_source SET name=? WHERE id=?", "TEST-renamed-" + UUID.randomUUID(), source);
                case "work_repository_policy" -> addUnusedMapping();
                case "work_source_actor" -> executeWith("UPDATE work_source_actor SET display_name=? WHERE source_id=?", "TEST-renamed-" + UUID.randomUUID(), source);
                case "scm_provider" -> executeWith("UPDATE scm_provider SET name=? WHERE id=?", "TEST-renamed-" + UUID.randomUUID(), account);
                case "repository_account" -> {
                    executeWith("DELETE FROM repository_account WHERE repository_id=? AND role='REVIEWER'", repository);
                    tap.drain(QUIET);
                    executeWith("INSERT INTO repository_account(repository_id,account_id,role) VALUES (?,?,'REVIEWER')", repository, account);
                }
                default -> fail("no write for " + table);
            }
            assertTrue(tap.drain(QUIET).contains("*"), table + ": a shared table must refresh every item");
        }
    }

    /** V172: a title is on the list and on the detail, so it is no bookkeeping column. */
    @Test
    void aChangedTicketTitleNotifiesItsItem() throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            executeWith("UPDATE work_item SET title=? WHERE id=?", new byte[]{1}, itemId);
            assertEquals(List.of(itemId), tap.drain(QUIET));
        }
    }

    @Test
    void aRolledBackWriteNotifiesNothing() throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            try (Connection c = dataSource.getConnection()) {
                c.setAutoCommit(false);
                try (PreparedStatement ps = c.prepareStatement("UPDATE work_item SET reason='TEST-rolled-back' WHERE id=?")) {
                    ps.setString(1, itemId);
                    assertEquals(1, ps.executeUpdate());
                }
                c.rollback();
                c.setAutoCommit(true);
            }
            assertEquals(List.of(), tap.drain(QUIET));
        }
    }

    @Test
    void manyWritesInOneTransactionNotifyOnce() throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            try (Connection c = dataSource.getConnection()) {
                c.setAutoCommit(false);
                for (String reason : List.of("TEST-one", "TEST-two", "TEST-three")) {
                    try (PreparedStatement ps = c.prepareStatement("UPDATE work_item SET reason=? WHERE id=?")) {
                        ps.setString(1, reason); ps.setString(2, itemId); ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO work_item_artifact(id,work_item_id,kind,body,sha256) VALUES (?,?,'SPEC',?,?)")) {
                    ps.setObject(1, UUID.randomUUID()); ps.setString(2, itemId); ps.setBytes(3, new byte[]{1}); ps.setString(4, SHA);
                    ps.executeUpdate();
                }
                c.commit();
                c.setAutoCommit(true);
            }
            assertEquals(List.of(itemId), tap.drain(QUIET));
        }
    }

    @Test
    void writesWithoutAnItemEventNotifyOnTheirOwn() throws Exception {
        UUID tracker = trackerRow();
        UUID land = landRow("TEST-reason", null);
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            // WorkSourceEffects.mark: a tracker comment marked sent, written to work_tracker_outbox only.
            executeWith("UPDATE work_tracker_outbox SET state=?,remote_id=?,reason=?,checked_at=now() WHERE effect_id=? AND state=?",
                    "sent", "TEST-remote", null, tracker, "pending");
            assertEquals(List.of(itemId), tap.drain(QUIET), "tracker comment marked sent");

            landSettings.save(repository, new LandSettings.Input(landSettings.get(repository).revision(), "squash", "comment", 1), "TEST-operator");
            assertTrue(tap.drain(QUIET).contains("*"), "land settings saved");

            executeWith("INSERT INTO work_step_summary(work_item_id,generation,step_index,run_id,summary,state) VALUES (?,?,0,'TEST-run',NULL,'summary_missing')",
                    itemId, GENERATION);
            assertEquals(List.of(itemId), tap.drain(QUIET), "step summary written");

            executeWith("UPDATE work_land_effect SET state='checking',updated_at=now() WHERE effect_id=?", land);
            assertEquals(List.of(itemId), tap.drain(QUIET), "land effect moved state");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"activity poll", "slot reservation", "scanner cursor", "source health", "tracker retry",
            "land re-check", "provider health", "unchanged row", "ticket changed elsewhere", "ticket title checked",
            "ticket read", "ticket seen", "ticket list refused"})
    void bookkeepingAloneNotifiesNothing(String write) throws Exception {
        Write bookkeeping = bookkeeping(write);
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            executeWith(bookkeeping.sql(), bookkeeping.values());
            assertEquals(List.of(), tap.drain(QUIET), write);
        }
    }

    /** One statement and its values. */
    private record Write(String sql, Object... values) {}

    /** The writer's own SQL for each bookkeeping write; rows it needs are inserted before the tap opens. */
    private Write bookkeeping(String write) throws SQLException {
        return switch (write) {
            // WorkActivityPoller, 20 items per pass every 30 s.
            case "activity poll" -> new Write("UPDATE work_item SET activity_polled_at=now() WHERE id=?", itemId);
            // WorkItemTitles: the ticket changed, its title did not (V172).
            case "ticket changed elsewhere" -> new Write("UPDATE work_item SET title_changed_at=now() WHERE id=?", itemId);
            // WorkItemTitles, for every listed or read ticket of a scan (V172).
            case "ticket title checked" -> new Write("UPDATE work_item SET title_checked_at=now() WHERE id=?", itemId);
            // WorkItemTitles, for every read that gives the stored title and labels again (V180).
            case "ticket read" -> new Write("UPDATE work_item SET title_read_at=now(),labels_read_at=now(),labels_changed_at=now() WHERE id=?", itemId);
            // WorkTitleAccess, for every read. The title is shown before and after; WorkTitleVisibilityTest has the other case.
            case "ticket seen" -> new Write("UPDATE work_item SET title_seen_at=now() WHERE id=?", itemId);
            // A refusal that began before the item's last good read, so it hides nothing.
            case "ticket list refused" -> new Write("UPDATE work_source SET titles_refused_at='1970-01-01T00:00:00Z' WHERE id=?", source);
            // WorkItemStore.reserve.
            case "slot reservation" -> new Write("UPDATE work_item SET slot_reserved=NOT slot_reserved WHERE id=?", itemId);
            // WorkSourceScanner, every 30 seconds per source.
            case "scanner cursor" -> new Write("UPDATE work_source SET scan_cursor=?,scan_requested=?,scan_batch=NULL,scan_next_cursor=NULL,"
                    + "health='healthy',checked_at=now(),scan_pass_started_at=now(),scan_pass_since=now(),scan_pass_basis='TEST-basis',"
                    + "scan_incomplete=NOT scan_incomplete,scan_watermark=now(),scan_watermark_basis='TEST-basis',scan_full_at=now(),"
                    + "scan_full_requested_at=now(),scan_bot='TEST-bot',"
                    + "scan_resume_at=now(),scan_spent=scan_spent+1,scan_spent_since=now() WHERE id=?", "TEST-cursor-" + UUID.randomUUID(), false, source);
            // WorkSourceRegistry health.
            case "source health" -> new Write("UPDATE work_source SET health=?,checked_at=now() WHERE id=?", "TEST-unhealthy", source);
            // WorkSourceEffects.touch: a failed tracker row deferred.
            case "tracker retry" -> new Write("UPDATE work_tracker_outbox SET checked_at=now() WHERE effect_id=?", trackerRow());
            // WorkLandEffects.backOff with the reason and failing-since the row already has.
            case "land re-check" -> new Write("UPDATE work_land_effect SET reason=?,failing_since=?,next_check_at=?,updated_at=now() WHERE effect_id=? AND state=?",
                    "TEST-failing", SINCE, Timestamp.from(Instant.now().plusSeconds(120)), landRow("TEST-failing", SINCE), "pending");
            // ProviderRegistry health check.
            case "provider health" -> new Write("UPDATE scm_provider SET last_check_at = now(), last_check_ok = ?, last_check_error = ? WHERE id = ?",
                    true, null, account);
            case "unchanged row" -> new Write("UPDATE work_item SET reason=reason WHERE id=?", itemId);
            default -> throw new IllegalArgumentException("no bookkeeping write named " + write);
        };
    }

    /** The three writes of one item-table row, and the id its notices must carry. */
    private record ItemRow(String itemId, String insert, Object[] insertValues, String update, String delete, Object key) {}

    private ItemRow itemRow(String table) throws SQLException {
        UUID id = UUID.randomUUID();
        return switch (table) {
            case "work_item" -> workItemRow();
            case "work_item_gate" -> new ItemRow(itemId, "INSERT INTO work_item_gate(id,work_item_id,generation,phase,state) VALUES (?,?,?,'TEST-phase','OPEN')",
                    new Object[]{id, itemId, GENERATION}, "UPDATE work_item_gate SET artifact='TEST-artifact' WHERE id=?", "DELETE FROM work_item_gate WHERE id=?", id);
            case "work_run_effect" -> runEffectRow(id);
            case "work_land_effect" -> new ItemRow(itemId, """
                    INSERT INTO work_land_effect(effect_id,work_item_id,generation,item_revision,pr_number,approved_head,state) VALUES (?,?,?,1,1,?,'pending')""",
                    new Object[]{id, itemId, GENERATION, HEAD}, "UPDATE work_land_effect SET reason='TEST-reason' WHERE effect_id=?",
                    "DELETE FROM work_land_effect WHERE effect_id=?", id);
            case "work_item_preparation_attempt" -> preparationAttemptRow();
            case "work_tracker_outbox" -> new ItemRow(itemId, """
                    INSERT INTO work_tracker_outbox(effect_id,work_item_id,generation,item_revision,phase,payload) VALUES (?,?,?,1,'TEST-phase',?)""",
                    new Object[]{id, itemId, GENERATION, new byte[]{1}}, "UPDATE work_tracker_outbox SET reason='TEST-reason' WHERE effect_id=?",
                    "DELETE FROM work_tracker_outbox WHERE effect_id=?", id);
            case "work_step_summary" -> stepSummaryRow();
            case "work_item_artifact" -> new ItemRow(itemId, "INSERT INTO work_item_artifact(id,work_item_id,kind,body,sha256) VALUES (?,?,'SPEC',?,?)",
                    new Object[]{id, itemId, new byte[]{1}, SHA}, "UPDATE work_item_artifact SET kind='PLAN' WHERE id=?",
                    "DELETE FROM work_item_artifact WHERE id=?", id);
            default -> throw new IllegalArgumentException("no row for " + table);
        };
    }

    /** A second item whose own insert is the write under test: the copy is made, removed, and its insert replayed. */
    private ItemRow workItemRow() throws SQLException {
        String extra = copyItem(itemId);
        executeWith("DELETE FROM work_item WHERE id=?", extra);
        return new ItemRow(extra, """
                INSERT INTO work_item(id,source_id,repository_id,issue_id,issue_key,tracker_url,generation,policy_revision,phase,workflow_status,reason,revision,updated_at)
                SELECT ?,source_id,repository_id,?,'TEST-1',tracker_url,1,policy_revision,phase,workflow_status,reason,1,now() FROM work_item WHERE id=?""",
                new Object[]{extra, "TEST-issue-" + extra, itemId}, "UPDATE work_item SET reason='TEST-changed' WHERE id=?",
                "DELETE FROM work_item WHERE id=?", extra);
    }

    /** A run effect needs its phase attempt first; the attempt table has no trigger of its own. */
    private ItemRow runEffectRow(UUID id) throws SQLException {
        executeWith("INSERT INTO work_phase_attempt(id,work_item_id,generation,phase,state,started_at) VALUES (?,?,?,'TEST-phase','started',now())",
                id, itemId, GENERATION);
        return new ItemRow(itemId, "INSERT INTO work_run_effect(attempt_id,work_item_id,generation,state) VALUES (?,?,?,'pending')",
                new Object[]{id, itemId, GENERATION}, "UPDATE work_run_effect SET reason='TEST-reason' WHERE attempt_id=?",
                "DELETE FROM work_run_effect WHERE attempt_id=?", id);
    }

    private ItemRow preparationAttemptRow() {
        return new ItemRow(itemId, "INSERT INTO work_item_preparation_attempt(work_item_id,generation,reason,retry_after) VALUES (?,?,'TEST-reason',now())",
                new Object[]{itemId, GENERATION}, "UPDATE work_item_preparation_attempt SET reason='TEST-changed' WHERE work_item_id=? AND generation=" + GENERATION,
                "DELETE FROM work_item_preparation_attempt WHERE work_item_id=? AND generation=" + GENERATION, itemId);
    }

    private ItemRow stepSummaryRow() {
        return new ItemRow(itemId, "INSERT INTO work_step_summary(work_item_id,generation,step_index,run_id,summary,state) VALUES (?,?,0,'TEST-run',NULL,'summary_missing')",
                new Object[]{itemId, GENERATION}, "UPDATE work_step_summary SET created_at=created_at - interval '1 second' WHERE work_item_id=? AND run_id='TEST-run'",
                "DELETE FROM work_step_summary WHERE work_item_id=? AND run_id='TEST-run'", itemId);
    }

    private UUID trackerRow() throws SQLException {
        UUID id = UUID.randomUUID();
        executeWith("INSERT INTO work_tracker_outbox(effect_id,work_item_id,generation,item_revision,phase,payload) VALUES (?,?,?,1,'TEST-phase',?)",
                id, itemId, GENERATION, new byte[]{1});
        return id;
    }

    private UUID landRow(String reason, Timestamp failingSince) throws SQLException {
        UUID id = UUID.randomUUID();
        executeWith("INSERT INTO work_land_effect(effect_id,work_item_id,generation,item_revision,pr_number,approved_head,state,reason,failing_since) VALUES (?,?,?,1,1,?,'pending',?,?)",
                id, itemId, GENERATION, HEAD, reason, failingSince);
        return id;
    }
}
