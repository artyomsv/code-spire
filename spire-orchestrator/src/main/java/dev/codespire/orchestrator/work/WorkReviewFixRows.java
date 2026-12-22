package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * The review fix batches as V152 stores them (artyomsv/code-spire#623). The targets quote the reviewer and the reasons the
 * fixer gives quote the agent: both may quote source, so both are encrypted at rest, bound to their row, and never logged.
 */
@ApplicationScoped
public class WorkReviewFixRows {
    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;

    /** One batch as the item's journey shows it. */
    public record Batch(UUID id, int round, long pullRequest, String reviewedHead, String fixedHead, String state, String reason,
                        String note, List<WorkReviewFixPrompt.Target> targets, List<WorkReviewFixPrompt.Left> left, Integer stillOpen,
                        boolean sameModel, Instant createdAt, String targetKind) {}

    /** What a batch merges to repair a conflict: the pull request's base branch and its commit when the conflict was read. */
    record Base(String branch, String tip) {}

    /** One row to insert: the batch, the item it belongs to and what it is asked to fix. @param base null without a conflict */
    record Row(UUID fixId, WorkItemEvent item, String reviewId, String head, String state, String reason, String note,
               List<WorkReviewFixPrompt.Target> targets, boolean sameModel, String targetKind, Base base) {}

    /** A batch's reviewed head and targets. @param base null when the batch repairs no conflict */
    record Stored(String reviewedHead, List<WorkReviewFixPrompt.Target> targets, String targetKind, Base base) {
        /** Every target must be repaired and reported on; a review's findings may be left. */
        boolean strict() { return !"findings".equals(targetKind); }
    }

    /**
     * A {@code /fix} run of this review that may still push: queued, running, uncertain or awaiting delivery. Read under
     * {@link #lock}, which a person's {@code /fix} takes too after it records its run.
     */
    private static final String MANUAL_FIX_LIVE = """
            SELECT 1 FROM factory_run
             WHERE kind = 'FIX' AND review_id = ?
               AND status IN ('queued', 'running', 'dispatch_uncertain', 'awaiting_delivery')
             LIMIT 1""";
    /**
     * The factory owns the review's pull request: a batch is fixing, or a build of the item started since a batch began
     * may still push, as one a person took over while its permit was out.
     */
    private static final String OWNED = """
            SELECT 1 FROM work_review_fix f
             WHERE f.review_id = ?
               AND (f.state = 'fixing'
                    OR EXISTS (SELECT 1 FROM factory_run r
                                WHERE r.work_item_id = f.work_item_id AND r.kind <> 'FIX' AND r.started_at >= f.created_at
                                  AND r.status IN ('queued', 'running', 'dispatch_uncertain', 'awaiting_delivery')))
             LIMIT 1""";
    /** How long a queued {@code /fix} that never started counts as live. */
    static final String STALE_QUEUED = "interval '30 minutes'";
    /** What ends every fixing batch of an item when it is appended, beside a hand-off, which records its own reason. */
    private static final Map<String, String> ENDED_BY = Map.of("HUMAN_TAKEOVER", "handed", "WORK_ITEM_RETIRED", "handed");

    /** The lock a batch and a person's {@code /fix} both take before each reads whether the other owns the pull request. */
    static void lock(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?))")) {
            ps.setString(1, "review-fix:" + reviewId);
            ps.execute();
        }
    }

    /**
     * A person's {@code /fix} run recorded queued and never started for {@link #STALE_QUEUED}: its process died between
     * the row and the launch, so nothing will start it. It is marked failed, as a refused dispatch is, so the loop does not
     * wait for it for ever. Caller holds {@link #lock}. A launch that did land later pushes against the reviewed head and
     * loses to the batch's lease, or wins it and the batch's push is refused.
     */
    static void withdrawStale(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE factory_run SET status = 'failed', failure_cause = 'DISPATCH_FAILED',"
                + " failure_detail = ?, ended_at = now() WHERE kind = 'FIX' AND review_id = ? AND status = 'queued'"
                + " AND agent_started_at IS NULL AND started_at < now() - " + STALE_QUEUED)) {
            ps.setString(1, "Withdrawn: queued for 30 minutes and never started, so the factory's review fix went ahead.");
            ps.setString(2, reviewId);
            ps.executeUpdate();
        }
    }

    /**
     * Whether {@code execution}'s run pushed: it succeeded with its own branch as the pushed ref, the evidence delivery
     * moves its effect to pushed on. Read from the run, not the effect: a refused delivery rewrites the effect's state
     * before the stop is decided, and the push stays on the pull request all the same.
     */
    static boolean pushed(Connection c, WorkExecution execution) {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM factory_run WHERE run_id = ? AND status = 'succeeded'"
                + " AND pushed_ref = 'refs/heads/' || branch")) {
            ps.setString(1, execution.runId());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    static boolean manualFixLive(Connection c, String reviewId) throws SQLException {
        return exists(c, MANUAL_FIX_LIVE, reviewId);
    }

    /** {@link #manualFixLive} on a connection of its own, for the review pass. */
    boolean manualFixLiveNow(String reviewId) {
        try (Connection c = dataSource.getConnection()) { return manualFixLive(c, reviewId); }
        catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** Whether the factory owns this review's pull request now, so a person's {@code /fix} must wait. */
    public boolean fixing(String reviewId) {
        try (Connection c = dataSource.getConnection()) { return exists(c, OWNED, reviewId); }
        catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /**
     * {@link #fixing}, read under {@link #lock} in a transaction of its own: a person's {@code /fix} asks this after it has
     * recorded its run, so either the batch saw that run or this sees the batch.
     */
    public boolean fixingUnderLock(String reviewId) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                lock(c, reviewId);
                return exists(c, OWNED, reviewId);
            }
        });
    }

    /**
     * The item's fixing batches end with {@code event}: a takeover or retirement hands them over, and anything else that
     * ends a review fix (a close, a merge, a land fix, a readmission, a Stop) ends them. A hand-off by the loop itself
     * records its own reason ({@link #handed}). The batch keeps the item's reason, which the screen has words for. In the
     * appending transaction.
     */
    static void endedBy(Connection c, WorkItemEvent event) throws SQLException {
        String state = ENDED_BY.get(event.milestone());
        if (state == null && (!WorkReviewFixLifecycle.REVIEW_FIX_ENDS.contains(event.milestone())
                || WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(event.milestone()))) return;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE work_review_fix SET state=?,reason=?,updated_at=now() WHERE work_item_id=? AND state='fixing'")) {
            ps.setString(1, state == null ? "ended" : state);
            ps.setString(2, event.reason());
            ps.setString(3, event.workItemId());
            ps.executeUpdate();
        }
    }

    /** Marks a batch handed to the operator, in the caller's transaction; a batch no longer fixing is left as it is. */
    static void handed(Connection c, UUID fixId, String reason, String note) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE work_review_fix SET state='handed',reason=?,note=COALESCE(?,note),updated_at=now() WHERE fix_id=? AND state='fixing'")) {
            ps.setString(1, reason);
            ps.setString(2, note);
            ps.setObject(3, fixId);
            ps.executeUpdate();
        }
    }

    static boolean made(Connection c, WorkItemEvent item, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_review_fix WHERE work_item_id=? AND generation=? AND reviewed_head=?")) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, head);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** A limit's hand-off of this head is forgotten, so a Recheck after the operator raised the limit asks again. */
    static void forgetLimitHandOff(Connection c, WorkItemEvent item, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                DELETE FROM work_review_fix WHERE work_item_id=? AND generation=? AND reviewed_head=?
                   AND state='handed' AND reason IN ('review_fix_item_limit_reached','review_fix_conflict_limit_reached')""")) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, head);
            ps.executeUpdate();
        }
    }

    /** Why a batch whose run failed is handed over: one that merges the base names the conflict. */
    static String runFailedReason(Connection c, UUID fixId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_review_fix WHERE fix_id=? AND base_tip IS NOT NULL")) {
            ps.setObject(1, fixId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? "review_fix_conflict_run_failed" : "review_fix_run_failed"; }
        }
    }

    void insert(Connection c, Row row) throws SQLException, IOException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_review_fix(fix_id,work_item_id,generation,pr_number,review_id,reviewed_head,state,reason,note,target_count,targets,same_model,target_kind,base_branch,base_tip)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """)) {
            ps.setObject(1, row.fixId());
            ps.setString(2, row.item().workItemId());
            ps.setLong(3, row.item().generation());
            ps.setLong(4, row.item().progress().execution().pullRequest().number());
            ps.setString(5, row.reviewId());
            ps.setString(6, row.head());
            ps.setString(7, row.state());
            ps.setString(8, row.reason());
            ps.setString(9, row.note());
            ps.setInt(10, row.targets().size());
            ps.setBytes(11, encryption.encrypt(mapper.writeValueAsBytes(row.targets()), "work-review-fix:" + row.fixId()));
            ps.setBoolean(12, row.sameModel());
            ps.setString(13, row.targetKind());
            ps.setString(14, row.base() == null ? null : row.base().branch());
            ps.setString(15, row.base() == null ? null : row.base().tip());
            ps.executeUpdate();
        }
    }

    /** The batch's reviewed head and targets; {@code fixingOnly} reads it only while it is fixing. Null when absent. */
    Stored stored(Connection c, UUID fixId, boolean fixingOnly) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT reviewed_head,targets,target_kind,base_branch,base_tip FROM work_review_fix WHERE fix_id=?"
                + (fixingOnly ? " AND state='fixing'" : ""))) {
            ps.setObject(1, fixId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                Base base = rs.getString(5) == null ? null : new Base(rs.getString(4), rs.getString(5));
                return new Stored(rs.getString(1), decodeTargets(fixId, rs.getBytes(2)), rs.getString(3), base);
            }
        }
    }

    /**
     * Records what the fixer left, once. The caller hands over a blocking batch in the same transaction.
     */
    void recordLeft(Connection c, UUID fixId, List<WorkReviewFixPrompt.Left> left) throws SQLException, IOException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_review_fix SET left_targets=?,updated_at=now()"
                + " WHERE fix_id=? AND state='fixing' AND left_targets IS NULL")) {
            ps.setBytes(1, encryption.encrypt(mapper.writeValueAsBytes(left), "work-review-fix-left:" + fixId));
            ps.setObject(2, fixId);
            ps.executeUpdate();
        }
    }

    /** Whether a batch of this item and generation is fixing: the review pass takes the item lock only then. */
    boolean anyFixing(String itemId, long generation) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_review_fix WHERE work_item_id=? AND generation=? AND state='fixing'")) {
            ps.setString(1, itemId);
            ps.setLong(2, generation);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** This generation's batches, oldest first, decrypted, for the item's journey. */
    public List<Batch> list(String itemId, long generation) {
        List<Batch> batches = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT fix_id,pr_number,reviewed_head,fixed_head,state,reason,note,targets,left_targets,still_open,same_model,created_at,target_kind
                       FROM work_review_fix WHERE work_item_id=? AND generation=? ORDER BY created_at, fix_id
                     """)) {
            ps.setString(1, itemId);
            ps.setLong(2, generation);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = rs.getObject(1, UUID.class);
                    byte[] leftStored = rs.getBytes(9);
                    batches.add(new Batch(id, batches.size() + 1, rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getString(7), decodeTargets(id, rs.getBytes(8)),
                            leftStored == null ? List.of() : decode(leftStored, "work-review-fix-left:" + id,
                                    new TypeReference<List<WorkReviewFixPrompt.Left>>() {}),
                            rs.getObject(10, Integer.class), rs.getBoolean(11), rs.getTimestamp(12).toInstant(), rs.getString(13)));
                }
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return batches;
    }

    private static boolean exists(Connection c, String sql, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private List<WorkReviewFixPrompt.Target> decodeTargets(UUID fixId, byte[] stored) {
        return decode(stored, "work-review-fix:" + fixId, new TypeReference<List<WorkReviewFixPrompt.Target>>() {});
    }

    private <T> T decode(byte[] stored, String aad, TypeReference<T> type) {
        try { return mapper.readValue(encryption.decrypt(stored, aad), type); }
        catch (IOException failure) { throw new IllegalStateException("Cannot read the review fix row " + aad, failure); }
    }
}
