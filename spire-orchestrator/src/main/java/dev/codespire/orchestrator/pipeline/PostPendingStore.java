package dev.codespire.orchestrator.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.readmodel.DueRetries;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/** The phase and encrypted command change together. SQL failures propagate so the scheduler can defer a read. */
@ApplicationScoped
public class PostPendingStore {
    @Inject DataSource dataSource;
    @Inject HeldPosts held;
    @Inject ReviewRoundLock rounds;
    @Inject DueRetries retries;

    void underLock(String reviewId, Runnable action) {
        rounds.holding(reviewId, () -> {
            action.run();
            return true;
        });
    }

    /** The deadline covers a crash before the worker result arrives. A replay cannot replace the first answer. */
    boolean hold(PostComments post) {
        PostRun run = PostRun.of(post);
        if (run.token() == null) throw new IllegalStateException("Missing posting run token");
        String encrypted = held.write(post.withScmCredential(null));
        return update(run, """
                WITH won AS (
                    UPDATE review_status SET post_state = 'pending', retry_at = now() + interval '2 minutes'
                     WHERE review_id = ? AND commit_sha = ? AND run_token = ? AND post_state IS NULL
                       AND archived_at IS NULL
                    RETURNING review_id, commit_sha, run_token, note
                )
                INSERT INTO review_post_pending (review_id, commit_sha, run_token, post, outcome_note)
                SELECT review_id, commit_sha, run_token, ?, note FROM won
                ON CONFLICT (review_id) DO UPDATE SET commit_sha = EXCLUDED.commit_sha,
                    run_token = EXCLUDED.run_token, post = EXCLUDED.post, outcome_note = EXCLUDED.outcome_note, created_at = now()
                """, ps -> ps.setString(4, encrypted));
    }

    void dispatched(PostRun run) {
        update(run, """
                UPDATE review_status SET post_wait_reason = NULL, post_resume_at = NULL
                 WHERE review_id = ? AND commit_sha = ? AND run_token = ? AND post_state = 'pending'
                """, ps -> {});
    }

    /** A stale scheduler claim can retire its own payload, never project a successful delivery. */
    void discard(PostRun run) {
        update(run, """
                WITH ended AS (
                    UPDATE review_status SET post_state = NULL, retry_at = NULL,
                           post_wait_reason = NULL, post_resume_at = NULL
                     WHERE review_id = ? AND commit_sha = ? AND run_token = ? AND post_state = 'pending'
                    RETURNING review_id, commit_sha, run_token
                )
                DELETE FROM review_post_pending p USING ended e
                 WHERE (p.review_id, p.commit_sha, p.run_token) = (e.review_id, e.commit_sha, e.run_token)
                """, ps -> {});
    }

    /** A completed run keeps its marker until superseded, even after the sensitive payload is retired. */
    void done(PostRun run) {
        update(run, """
                WITH finished AS (
                    UPDATE review_status SET post_state = 'posted', retry_at = NULL, post_wait_reason = NULL, post_resume_at = NULL,
                           note = (SELECT outcome_note FROM review_post_pending p
                                   WHERE (p.review_id, p.commit_sha, p.run_token) =
                                         (review_status.review_id, review_status.commit_sha, review_status.run_token)),
                           status = 'completed', stage = %d, updated_at = now()
                     WHERE review_id = ? AND commit_sha = ? AND run_token = ? AND post_state = 'pending'
                    RETURNING review_id, commit_sha, run_token
                )
                DELETE FROM review_post_pending p USING finished f
                 WHERE (p.review_id, p.commit_sha, p.run_token) = (f.review_id, f.commit_sha, f.run_token)
                """.formatted(dev.codespire.orchestrator.readmodel.ReviewProjection.STAGE_DONE), ps -> {});
    }

    record Pause(java.time.Instant due, String reason) {}

    boolean schedule(PostRun run, int attempt, Pause pause) {
        return update(run, """
                WITH target AS (SELECT ?::text AS id, ?::text AS head, ?::text AS token)
                UPDATE review_status SET post_revision = post_revision + 1, attempt = ?,
                       retry_at = greatest(post_resume_at, ?), post_resume_at = greatest(post_resume_at, ?),
                       post_wait_reason = ?, note = 'Review posting failed. Retrying.',
                       updated_at = now()
                  FROM target WHERE review_id = target.id AND commit_sha = target.head
                   AND run_token = target.token AND post_state = 'pending' AND archived_at IS NULL
                """, ps -> {
            ps.setInt(4, attempt);
            ps.setTimestamp(5, java.sql.Timestamp.from(pause.due()));
            ps.setTimestamp(6, java.sql.Timestamp.from(pause.due()));
            ps.setString(7, pause.reason());
        });
    }

    boolean fail(PostRun run, String note) {
        return fail(run, note, new Pause(null, null));
    }

    record Failure(String note, Pause pause) {
        Failure(String note) { this(note, new Pause(null, null)); }
    }

    @jakarta.transaction.Transactional
    public void terminal(PostRun run, Failure failure, dev.codespire.orchestrator.lifecycle.ReviewLifecycleService lifecycle) {
        if (!fail(run, failure.note(), failure.pause())) return;
        if (lifecycle.handle(run.reviewId(), new dev.codespire.contract.command.RecordCommand.RecordFailure(
                run.commit(), "post-comments", false)).isEmpty()) {
            throw new IllegalStateException("The round no longer accepts posting failure");
        }
    }

    boolean fail(PostRun run, String note, Pause pause) {
        return update(run, """
                WITH target AS (SELECT ?::text AS id, ?::text AS head, ?::text AS token)
                UPDATE review_status SET post_state = 'failed', status = 'failed', retry_at = NULL,
                       post_wait_reason = coalesce(?, post_wait_reason), post_resume_at = greatest(post_resume_at, ?),
                       note = ?, error_detail = NULL, updated_at = now()
                  FROM target WHERE review_id = target.id AND commit_sha = target.head
                   AND run_token = target.token AND post_state = 'pending'
                """, ps -> {
            ps.setString(4, pause.reason());
            ps.setTimestamp(5, pause.due() == null ? null : java.sql.Timestamp.from(pause.due()));
            ps.setString(6, note);
        });
    }

    boolean current(dev.codespire.orchestrator.readmodel.ReviewProjection.RetryClaim claim) {
        if (!retries.isCurrent(claim.reviewId(), claim.round() == 0 ? null : claim.round())) return false;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT 1 FROM review_status WHERE review_id = ? AND commit_sha = ?
                       AND run_token IS NOT DISTINCT FROM ? AND post_state IS NOT DISTINCT FROM ?
                       AND (post_state IS NULL OR pr_state = 'OPEN')
                       AND post_revision = ? AND archived_at IS NULL AND retry_at IS NOT DISTINCT FROM ? AND lower(status) = 'reviewing'
                     """)) {
            new PostRun(claim.reviewId(), claim.commit(), claim.token()).bind(ps);
            ps.setString(4, claim.postState());
            ps.setInt(5, claim.revision());
            ps.setTimestamp(6, claim.lease());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not check retry claim", e);
        }
    }

    private static final String PENDING = """
            SELECT 1 FROM review_status WHERE review_id = ? AND commit_sha = ? AND run_token = ?
              AND post_state = 'pending' AND archived_at IS NULL AND lower(status) = 'reviewing'
            """;
    private static final String AT_REVISION = PENDING + " AND post_revision = ?";
    private static final String LOCK_PENDING = PENDING + " FOR UPDATE";

    boolean revision(PostRun run, int revision) {
        return run.token() != null && exists(AT_REVISION, ps -> {
            run.bind(ps);
            ps.setInt(4, revision);
        });
    }

    boolean reached(String reviewId, String commit) {
        return exists("SELECT 1 FROM review_status WHERE review_id = ? AND commit_sha = ? AND post_state IS NOT NULL",
                ps -> {
                    ps.setString(1, reviewId);
                    ps.setString(2, commit);
                });
    }

    /** A repeated failure while waiting for the next dispatch cannot spend another attempt. */
    int failureAttempt(PostRun run) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT attempt FROM review_status WHERE review_id = ? AND commit_sha = ? AND run_token = ?
                       AND post_state = 'pending' AND post_wait_reason IS NULL
                     """)) {
            run.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not check posting attempt", e);
        }
    }

    /** Joined JDBC writes include the thread refs, timeline, aggregate append and retirement.
     * The round lock is acquired outside this transaction. A failing write leaves the hold replayable. */
    @jakarta.transaction.Transactional
    public void complete(PostRun run, Runnable effects) {
        if (!pending(run)) return;
        effects.run();
        done(run);
    }

    boolean pending(PostRun run) {
        return run.token() != null && exists(LOCK_PENDING, run::bind);
    }

    private boolean exists(String sql, Binder binder) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not check posting progress", e);
        }
    }

    private static final String FAILED = """
            WHERE review_id = ? AND commit_sha = ? AND run_token = ? AND post_revision = ?
              AND status = 'failed' AND post_state = 'failed' AND run_round > 0
              AND archived_at IS NULL AND pr_state = 'OPEN' AND retry_at IS NULL
            """;

    /** Reject stale clicks before contacting the provider. Recheck after that read in the transaction below. */
    void checkFailure(PostRun run, int revision) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM review_status " + FAILED)) {
            run.bind(ps);
            ps.setInt(4, revision);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new PostingRetry.Refused(PostingRetry.STALE);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not check posting failure", e);
        }
        held.requirePost(run, HeldPosts.HELD);
    }

    /** The phase transition, locked ciphertext validation and aggregate append commit together.
     * Keep the worker cursor, token, wait reason and provider minimum even after exhaustion. */
    @jakarta.transaction.Transactional
    public void resume(PostRun run, int revision, java.util.function.IntConsumer transition) {
        String sql = """
                UPDATE review_status SET status = 'reviewing', post_state = 'pending', attempt = 1,
                    post_revision = post_revision + 1, retry_at = greatest(now(), post_resume_at),
                    note = 'Retrying the saved review post.', updated_at = now()
                """ + FAILED + " RETURNING run_round";
        int round;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            run.bind(ps);
            ps.setInt(4, revision);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new PostingRetry.Refused(PostingRetry.STALE);
                round = rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not resume posting", e);
        }
        held.requirePost(run, HeldPosts.LOCK_HELD);
        transition.accept(round);
    }

    static final class Unreadable extends RuntimeException {}

    Optional<PostComments> heldFor(PostRun run) {
        return held.heldFor(run);
    }

    public String unavailableReason(PostingRetry.Binding binding) {
        return held.unavailableReason(binding);
    }

    private interface Binder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    private boolean update(PostRun run, String sql, Binder bind) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            run.bind(ps);
            bind.bind(ps);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not persist posting progress", e);
        }
    }
}
