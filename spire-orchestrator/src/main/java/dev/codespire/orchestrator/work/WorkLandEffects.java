package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.readmodel.LandThreads.Listed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * The {@code work_land_effect} rows the land sweep drains (M4 land, spec §7.3). Every move is guarded by the state the
 * caller read, so a stale pass never rewinds another's progress. The decisions about what a row means live in
 * {@link WorkLandSweep}; this class only reads and writes rows.
 */
@ApplicationScoped
public class WorkLandEffects {
    private static final Logger LOG = Logger.getLogger(WorkLandEffects.class);
    /** The states the sweep still drains; done, handed, closed, refused and fixing are another owner's or final. */
    static final Set<String> LIVE = Set.of("pending", "checking", "waiting_checks", "merging", "uncertain", "merged", "cleaning");
    /** Before the next merge call. An earlier send may still be pending. */
    static final Set<String> BEFORE_MERGE = Set.of("pending", "checking", "waiting_checks");

    @Inject DataSource dataSource;
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;

    record Effect(UUID id, String item, long generation, long pullRequest, String approvedHead, String state, String mergeCommit,
                  String mergedBy, String method, String mergedHead, int cleanupTries, Instant waitingSince, Instant failingSince,
<<<<<<< HEAD
                  boolean priorMergePending) {
=======
                  Threads threads) {
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        Effect at(String next) {
            return new Effect(id, item, generation, pullRequest, approvedHead, next, mergeCommit, mergedBy, method, mergedHead, cleanupTries,
<<<<<<< HEAD
                    waitingSince, failingSince, priorMergePending);
=======
                    waitingSince, failingSince, threads);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }
    }

    /**
     * The review threads the approval listed (none for a row without a list), when they were settled, how many were
     * resolved, and since when answering them fails: apart from {@code failingSince}, which an outage before it can set.
     */
    record Threads(List<Listed> listed, Instant settledAt, int resolved, Instant failingSince) {
        private static final Duration GRACE = Duration.ofSeconds(60);

        /** Whether threads still wait for their answer; the merge comes after it. */
        boolean unsettled() { return settledAt == null && !listed.isEmpty(); }

        /**
         * Whether a thread may have been resolved so recently that the forge still reports the merge state before it. A
         * fault while answering counts: the answer to a resolve can be lost and the thread resolved all the same.
         */
        boolean justSettled(Instant now) {
            return settledAt != null && (resolved > 0 || failingSince != null) && now.isBefore(settledAt.plus(GRACE));
        }
    }

    /** The right of one pass to write on the listed threads: its token, when it was taken and when it ends. */
    record ThreadClaim(UUID token, Instant now, Instant until) {}

    /**
     * What the operator reads: GitHub's own message, the check summary and the rules that block the merge. They may quote
     * source, so encrypted. {@code blocks} is null when nobody asked, and in every detail stored before it was.
     */
    public record Detail(String message, PullRequestLander.CheckSummary checks, PullRequestLander.MergeBlocks blocks) {
        public Detail(String message, PullRequestLander.CheckSummary checks) { this(message, checks, null); }
    }

    /** What a merged row holds: the merge commit, who merged, the method and the head that was merged. */
    record Merge(String commit, String mergedBy, String method, String head) {}

    /** Where a row moves; a null {@code detail} keeps the one it holds. */
    record Move(String state, String reason, Detail detail) {}

    /** A row read again at {@code next}; {@code since} is when it started waiting or failing. */
    record Recheck(Instant since, Instant next) {}

    /** The oldest live rows due for a pass at {@code now}, at most twenty. */
    List<UUID> due(Instant now) {
        List<UUID> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT effect_id FROM work_land_effect WHERE state = ANY(?) AND (next_check_at IS NULL OR next_check_at <= ?)"
                        + " ORDER BY created_at LIMIT 20")) {
            ps.setArray(1, c.createArrayOf("text", LIVE.toArray()));
            ps.setTimestamp(2, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) ids.add(rs.getObject(1, UUID.class)); }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return ids;
    }

    Effect read(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT * FROM work_land_effect WHERE effect_id=?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new Effect(id, rs.getString("work_item_id"), rs.getLong("generation"), rs.getLong("pr_number"), rs.getString("approved_head"),
                        rs.getString("state"), rs.getString("merge_commit"), rs.getString("merged_by"), rs.getString("method"),
                        rs.getString("merged_head"), rs.getInt("cleanup_tries"), instant(rs, "waiting_since"), instant(rs, "failing_since"),
<<<<<<< HEAD
                        rs.getBoolean("prior_merge_pending"));
=======
                        threads(rs));
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private Threads threads(ResultSet rs) throws SQLException {
        List<Listed> listed = listedThreads(rs.getString("work_item_id"), rs.getBytes("land_threads"));
        return new Threads(listed == null ? List.of() : listed, instant(rs, "threads_settled_at"),
                ((String[]) rs.getArray("threads_resolved").getArray()).length, instant(rs, "threads_failing_since"));
    }

    /**
     * A stored thread list, of a land gate of {@code item} or of its row; null when none was recorded, and when it cannot
     * be read. No thread is resolved then: a broken list must stop neither the other lands of a pass nor the item's page.
     */
    List<Listed> listedThreads(String item, byte[] stored) {
        if (stored == null) return null;
        try { return mapper.readerForListOf(Listed.class).readValue(encryption.decrypt(stored, threadsBoundTo(item))); }
        catch (IOException | RuntimeException unreadable) {
            // The type only: a parse failure's message can quote the list.
            LOG.warnf("The land threads of %s could not be read (%s); none is resolved", item, unreadable.getClass().getSimpleName());
            return null;
        }
    }

    /** What a stored thread list is encrypted for: the item, so an approval can copy the gate's list to its row as it is. */
    static String threadsBoundTo(String item) { return "work-land-threads:" + item; }

    /**
     * Takes the listed threads for one pass, on the caller's connection and under its item lock, so a Stop land that
     * committed first has refused the row already. A claim nobody gave back is free again once it ends.
     */
    static boolean claimThreads(Connection c, Effect effect, ThreadClaim claim) throws SQLException {
        return execute(c, """
                UPDATE work_land_effect SET threads_claim=?,threads_claimed_until=?
                WHERE effect_id=? AND state=? AND threads_settled_at IS NULL AND (threads_claim IS NULL OR threads_claimed_until<=?)
                """, claim.token(), Timestamp.from(claim.until()), effect.id(), effect.state(), Timestamp.from(claim.now())) == 1;
    }

    /** Takes the claim for longer, as {@link #claimThreads} took it: false once the land moved on or another pass has it. */
    static boolean renewThreads(Connection c, Effect effect, ThreadClaim claim) throws SQLException {
        return execute(c, """
                UPDATE work_land_effect SET threads_claimed_until=?
                WHERE effect_id=? AND state=? AND threads_settled_at IS NULL AND threads_claim=?
                """, Timestamp.from(claim.until()), effect.id(), effect.state(), claim.token()) == 1;
    }

    /** One listed thread resolved; the item's next land gate does not list it again. */
    void threadResolved(Effect effect, String ref) {
        execute("""
                UPDATE work_land_effect SET threads_resolved=array_append(threads_resolved,CAST(? AS text)),updated_at=now()
                WHERE effect_id=? AND NOT (CAST(? AS text) = ANY(threads_resolved))
                """, ref, effect.id(), ref);
    }

    /**
     * The threads could not all be answered, so the claim is given back for a later pass. The pull request and the ticket
     * were read, so nothing else is failing.
     */
    void threadsFailed(Effect effect, ThreadClaim claim, Recheck recheck) {
        execute("""
                UPDATE work_land_effect SET reason='land_read_failed',threads_failing_since=?,failing_since=NULL,next_check_at=?,
                threads_claim=NULL,threads_claimed_until=NULL,updated_at=now() WHERE effect_id=? AND state=? AND threads_claim=?
                """, Timestamp.from(recheck.since()), Timestamp.from(recheck.next()), effect.id(), effect.state(), claim.token());
    }

    /** The threads are answered, so the row is checked again and may merge; false when it moved or another pass took the threads. */
    boolean threadsSettled(Effect effect, ThreadClaim claim, Instant now) {
        return execute("""
                UPDATE work_land_effect SET threads_settled_at=?,threads_claim=NULL,threads_claimed_until=NULL,failing_since=NULL,next_check_at=NULL,updated_at=now()
                WHERE effect_id=? AND state=? AND threads_settled_at IS NULL AND threads_claim=?
                """, Timestamp.from(now), effect.id(), effect.state(), claim.token()) == 1;
    }

    /** Read again at {@code next}, with nothing wrong. */
    void recheck(Effect effect, Instant next) {
        execute("UPDATE work_land_effect SET reason=NULL,next_check_at=?,updated_at=now() WHERE effect_id=? AND state=?",
                Timestamp.from(next), effect.id(), effect.state());
    }

    /** A state change that keeps the row's detail. */
    void move(Effect effect, String state, String reason) {
        move(effect, new Move(state, reason, null));
    }

    void move(Effect effect, Move move) {
        execute("""
                UPDATE work_land_effect SET state=?,reason=?,detail=COALESCE(?,detail),next_check_at=NULL,failing_since=NULL,updated_at=now()
                WHERE effect_id=? AND state=?
                """, move.state(), move.reason(), move.detail() == null ? null : encode(effect.id(), move.detail()), effect.id(), effect.state());
    }

    /** Why the row did not move this pass; the next pass tries again. */
    void note(Effect effect, String reason) {
        execute("UPDATE work_land_effect SET reason=?,updated_at=now() WHERE effect_id=? AND state=?", reason, effect.id(), effect.state());
    }

    /** Kept before a fix is requested, so the operator reads what GitHub said whichever way the decider goes. */
    void keepDetail(Effect effect, Detail detail) {
        execute("UPDATE work_land_effect SET detail=?,updated_at=now() WHERE effect_id=? AND state=?",
                encode(effect.id(), detail), effect.id(), effect.state());
    }

    /** A row that did not move this pass and is read again at {@code recheck.next()}, failing since {@code recheck.since()}. */
    void backOff(Effect effect, String reason, Recheck recheck) {
        execute("UPDATE work_land_effect SET reason=?,failing_since=?,next_check_at=?,updated_at=now() WHERE effect_id=? AND state=?",
                reason, Timestamp.from(recheck.since()), Timestamp.from(recheck.next()), effect.id(), effect.state());
    }

    void waitForChecks(Effect effect, Recheck recheck, Detail detail) {
        execute("""
                UPDATE work_land_effect SET state='waiting_checks',reason=NULL,waiting_since=?,next_check_at=?,detail=?,failing_since=NULL,updated_at=now()
                WHERE effect_id=? AND state=?
                """, Timestamp.from(recheck.since()), Timestamp.from(recheck.next()), encode(effect.id(), detail), effect.id(), effect.state());
    }

    /**
     * Commits {@code uncertain} with the method sent, on the caller's connection and under its item lock, so a
     * recovery on a later pass records what was sent and not the setting saved then.
     */
    static boolean claimMerge(Connection c, Effect effect, String method) throws SQLException {
<<<<<<< HEAD
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE work_land_effect SET state='uncertain',reason='awaiting_send',method=?,next_check_at=NULL,failing_since=NULL,updated_at=now() WHERE effect_id=? AND state=?")) {
            ps.setString(1, method); ps.setObject(2, effect.id()); ps.setString(3, effect.state());
            return ps.executeUpdate() == 1;
        }
=======
        return execute(c, "UPDATE work_land_effect SET state='uncertain',reason=NULL,method=?,next_check_at=NULL,failing_since=NULL,updated_at=now() WHERE effect_id=? AND state=?",
                method, effect.id(), effect.state()) == 1;
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    void retryUnconfirmed(Effect effect) {
        execute("UPDATE work_land_effect SET state='checking',prior_merge_pending=true,reason=NULL,"
                + "next_check_at=NULL,failing_since=NULL,updated_at=now() WHERE effect_id=? AND state=?",
                effect.id(), effect.state());
    }

    boolean markMerged(Effect effect, Merge merge) {
        return execute("""
                UPDATE work_land_effect SET state='merged',reason=NULL,merge_commit=?,merged_by=?,method=?,merged_head=?,next_check_at=NULL,failing_since=NULL,updated_at=now()
                WHERE effect_id=? AND state=?
                """, merge.commit(), merge.mergedBy(), merge.method(), merge.head(), effect.id(), effect.state()) == 1;
    }

    void observed(Effect effect) {
        execute("UPDATE work_land_effect SET state='done',note='branch_kept_after_stop',updated_at=now() WHERE effect_id=? AND state='cleaning'",
                effect.id());
    }

    /** One more failed branch delete; the row is done after {@link WorkLandCleanup#CLEANUP_TRIES}, with the note the operator reads. */
    void cleanupFailed(Effect effect, int tries) {
        boolean exhausted = tries >= WorkLandCleanup.CLEANUP_TRIES;
        execute("UPDATE work_land_effect SET cleanup_tries=?,state=?,note=?,updated_at=now() WHERE effect_id=? AND state='cleaning'",
                tries, exhausted ? "done" : "cleaning", exhausted ? "branch_delete_failed" : null, effect.id());
    }

    /**
     * Refuses a row that has sent no merge, in the caller's transaction (Stop land, review of the branch).
     *
     * @return whether the row was before its merge call and is now refused
     */
    static boolean refuseBeforeMerge(Connection c, UUID effect, String reason) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE work_land_effect SET state='refused',reason=?,next_check_at=NULL,updated_at=now() WHERE effect_id=? AND NOT prior_merge_pending AND (state = ANY(?) OR (state='uncertain' AND reason='awaiting_send'))")) {
            ps.setString(1, reason); ps.setObject(2, effect); ps.setArray(3, c.createArrayOf("text", BEFORE_MERGE.toArray()));
            return ps.executeUpdate() == 1;
        }
    }

    /** Close only the fix the operator interrupted. Earlier rounds keep their reasons. */
    static void stopFix(Connection c, UUID effect) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_land_effect SET state='refused',reason='land_stopped_by_operator',updated_at=now()
                WHERE effect_id=? AND state='fixing'
                """)) {
            ps.setObject(1, effect);
            ps.executeUpdate();
        }
    }

    byte[] encode(UUID effect, Detail detail) {
        try { return encryption.encrypt(mapper.writeValueAsBytes(detail), "work-land-detail:" + effect); }
        catch (IOException failure) { throw new IllegalStateException("Cannot encode the land detail of " + effect, failure); }
    }

    /** The operator's view of a row's detail; null when it holds none. */
    Detail detail(UUID effect, byte[] stored) {
        if (stored == null) return null;
        try { return mapper.readValue(encryption.decrypt(stored, "work-land-detail:" + effect), Detail.class); }
        catch (IOException failure) { throw new IllegalStateException("Cannot read the land detail of " + effect, failure); }
    }

    private int execute(String sql, Object... values) {
        try (Connection c = dataSource.getConnection()) { return execute(c, sql, values); }
        catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static int execute(Connection c, String sql, Object... values) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) ps.setObject(index + 1, values[index]);
            return ps.executeUpdate();
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
