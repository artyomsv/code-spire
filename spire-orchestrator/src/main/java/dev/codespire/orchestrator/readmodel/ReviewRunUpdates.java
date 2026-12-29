package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.readmodel.ReviewProjection.RetryClaim;
import org.jboss.logging.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import static dev.codespire.orchestrator.readmodel.ReviewProjection.STAGE_DIFF;
import static dev.codespire.orchestrator.readmodel.ReviewProjection.STAGE_DONE;

/** Retry scheduling and terminal transitions for the current review run. */
record ReviewRunUpdates(ReviewProjection projection) {
    private static final Logger LOG = Logger.getLogger(ReviewRunUpdates.class);

    // A re-run can reuse the same commit. Check the stream for a successor and the row's
    // round in case a concurrent header replacement committed while this UPDATE waited.
    private static final String CURRENT_RUN = """
               AND NOT EXISTS (SELECT 1 FROM event_log WHERE stream_id = review_status.review_id
                               AND event_type = 'ReviewRequested' AND sequence > ?)
               AND COALESCE(run_round, 0) <= (SELECT count(*) FROM event_log
                    WHERE stream_id = review_status.review_id AND event_type = 'ReviewRequested' AND sequence < ?)
            """;

    void projectCancellation(String reviewId, long sequence) {
        projection.update("""
                UPDATE review_status SET status = 'cancelled', updated_at = now()
                 WHERE review_id = ?
                """ + CURRENT_RUN, ps -> {
            ps.setString(1, reviewId);
            ps.setLong(2, sequence);
            ps.setLong(3, sequence);
        });
        projection.broadcast(reviewId);
    }

    /**
     * The aggregate's terminal failure, projected without coarsening a status the saga already made
     * more specific.
     *
     * <p>A spend cap's refusal reaches its end state through the same {@code RecordFailure} every
     * other terminal failure uses: the aggregate has ONE terminal-failure event, and a second one
     * would change the wire contract for a distinction only the read model draws. So {@code refused}
     * is a refinement of {@code ReviewFailedTerminally}, and projecting that event unconditionally
     * relabelled the refusal {@code failed} one Kafka round trip after {@code ResultSaga.refuse}
     * wrote it — invisibly, since the note stayed right while the badge, the reviews list and the
     * REVIEW_FAILED attention row all read the status.
     */
    void projectTerminalFailure(String reviewId, String commit, long sequence) {
        projection.update("""
                UPDATE review_status SET status = 'failed', updated_at = now()
                 WHERE review_id = ? AND commit_sha = ? AND lower(status) <> 'refused' AND post_state IS NULL
                """ + CURRENT_RUN, ps -> {
            ps.setString(1, reviewId);
            ps.setString(2, commit);
            ps.setLong(3, sequence);
            ps.setLong(4, sequence);
        });
        projection.broadcast(reviewId);
    }

    /**
     * The saga's terminal failure, under the same guard — status, stage, note and the provider/worker
     * error in ONE statement.
     *
     * <p>{@code ResultSaga.onReviewFailed} is the OTHER writer of a terminal status, and it wrote
     * straight through {@code updateStatus} with no precondition. {@code ReviewFailed} is also the one
     * result the saga does not wrap in its stale-run guard, so the aggregate already being terminal did
     * not stop it either: a replayed failure (cs.results is at-least-once, and DLQ replay is deliberate)
     * relabelled a refusal, overwrote the note that explains it, and populated {@code error_detail} —
     * the field ADR-025 leaves unset for a policy decision precisely so the detail page does not show an
     * infrastructure fault.
     *
     * <p>One statement rather than three, so the guard cannot hold for the badge while the note and the
     * error are overwritten regardless, and so the broadcast carries a row that agrees with itself.
     */
    void projectTerminalFailure(String reviewId, int stage, String note, String error) {
        String storedError = projection.encryptedError(error, reviewId);
        projection.update("""
                UPDATE review_status
                   SET status = 'failed', stage = ?, note = ?, error_detail = ?, updated_at = now()
                 WHERE review_id = ? AND lower(status) <> 'refused'
                """, ps -> {
            ps.setInt(1, stage);
            ps.setString(2, note);
            ps.setString(3, storedError);
            ps.setString(4, reviewId);
        });
        projection.broadcast(reviewId);
    }

    /** A delayed supersession must leave the replacement reviewing so its post can complete.
     * A forced re-run can reuse the commit, so check the stream position as well. */
    void projectSuperseded(String reviewId, String commit, long sequence) {
        projection.update("""
                UPDATE review_status SET status = 'superseded', updated_at = now()
                 WHERE review_id = ? AND commit_sha = ? AND lower(status) = 'reviewing'
                   AND NOT EXISTS (SELECT 1 FROM event_log WHERE stream_id = ?
                                   AND event_type = 'ReviewRequested' AND sequence > ?)
                """, ps -> {
            ps.setString(1, reviewId);
            ps.setString(2, commit);
            ps.setString(3, reviewId);
            ps.setLong(4, sequence);
        });
        projection.broadcast(reviewId);
    }

    /** Current runs complete in the posting transaction. A delayed event for a legacy run must
     * never complete a newer request, even if it reused the same head and summary thread. */
    void projectCompletion(String reviewId, dev.codespire.contract.event.DomainEvent.ReviewCompleted event,
                                  long sequence) {
        String commit = event.commit();
        String summary = event.summaryCommentId();
        projection.update("""
                UPDATE review_status SET status = 'completed', stage = ?, updated_at = now()
                 WHERE review_id = ? AND commit_sha = ? AND last_summary_comment_id = ?
                   AND post_state IS NULL AND lower(status) = 'reviewing'
                   AND NOT EXISTS (SELECT 1 FROM event_log WHERE stream_id = ?
                                   AND event_type = 'ReviewRequested' AND sequence > ?)
                """, ps -> {
            ps.setInt(1, STAGE_DONE);
            ps.setString(2, reviewId);
            ps.setString(3, commit);
            ps.setString(4, summary);
            ps.setString(5, reviewId);
            ps.setLong(6, sequence);
        });
        projection.broadcast(reviewId);
    }

    /** The current attempt (pipeline run) count for a review; 1 when unknown (C8 retry budget). */
    int currentAttempt(String reviewId) {
        try (Connection c = projection.dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT attempt FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt("attempt") : 1;
            }
        } catch (SQLException e) {
            LOG.warnf(e, "currentAttempt read failed for %s", reviewId);
            return 1;
        }
    }

    /** Bump the attempt counter and put the review back into REVIEWING at the diff step for a retry. */
    void retryPipeline(String reviewId, int attempt, String note) {
        projection.update("""
                UPDATE review_status SET attempt = ?, status = 'reviewing', stage = ?, note = ?, updated_at = now()
                WHERE review_id = ?
                """, ps -> {
            ps.setInt(1, attempt);
            ps.setInt(2, STAGE_DIFF);
            ps.setString(3, note);
            ps.setString(4, reviewId);
        });
        projection.broadcast(reviewId);
    }

    /**
     * Schedule the next attempt instead of dispatching it now: bumps the attempt counter, keeps the row
     * in {@code reviewing} (the run IS still in flight, just waiting) and records when it comes due.
     */
    void scheduleRetry(String reviewId, int attempt, String note, Instant dueAt) {
        // Never restart a refused review or one that has already reached posting.
        projection.update("""
                UPDATE review_status
                   SET attempt = ?, status = 'reviewing', stage = ?, note = ?, retry_at = ?, updated_at = now()
                 WHERE review_id = ? AND lower(status) <> 'refused' AND post_state IS NULL
                """, ps -> {
            ps.setInt(1, attempt);
            ps.setInt(2, STAGE_DIFF);
            ps.setString(3, note);
            ps.setTimestamp(4, Timestamp.from(dueAt));
            ps.setString(5, reviewId);
        });
        projection.broadcast(reviewId);
    }

    /** Only the dispatched revision may yield the next one. Keep failure accounting untouched. */
    void pace(dev.codespire.contract.event.IntegrationEvent.PostProgress progress) {
        projection.update("""
                UPDATE review_status SET post_revision = post_revision + 1, post_part = ?,
                       retry_at = greatest(post_resume_at, ?), post_resume_at = greatest(post_resume_at, ?),
                       post_wait_reason = ?, updated_at = now()
                 WHERE review_id = ? AND commit_sha = ? AND run_token = ? AND post_revision = ?
                   AND post_state = 'pending' AND lower(status) = 'reviewing' AND archived_at IS NULL
                   AND post_part <= ?
                """, ps -> {
            ps.setInt(1, progress.part());
            ps.setTimestamp(2, Timestamp.from(progress.resumeAt()));
            ps.setTimestamp(3, Timestamp.from(progress.resumeAt()));
            ps.setString(4, progress.contentCreationLimited() ? "content_creation" : "pacing");
            ps.setString(5, progress.reviewId());
            ps.setString(6, progress.commit());
            ps.setString(7, progress.runToken());
            ps.setInt(8, progress.dispatchRevision());
            ps.setInt(9, progress.part());
        });
        projection.broadcast(progress.reviewId());
    }


    /** Only one sweeper wins. Capture the run and its phase before a re-run can replace either. */
    List<RetryClaim> claimRuns(Instant now) {
        List<RetryClaim> claimed = new ReviewRetryClaims(projection.dataSource).take(now);
        claimed.forEach(run -> {
            try {
                projection.broadcast(run.reviewId());
            } catch (RuntimeException failure) {
                LOG.warnf(failure, "Could not announce claimed retry for %s", run.reviewId());
            }
        });
        return claimed;
    }

    /** Cancel a scheduled retry — the run reached a terminal state before it came due. */
    void clearScheduledRetry(String reviewId) {
        projection.update("UPDATE review_status SET retry_at = NULL WHERE review_id = ? AND retry_at IS NOT NULL",
                ps -> ps.setString(1, reviewId));
    }

    /** A failed dispatch can restore only its own claim, never a later wait or another run. */
    void rescheduleRetry(RetryClaim run, Instant dueAt) {
        projection.update("""
                UPDATE review_status SET retry_at = ?, updated_at = now() WHERE review_id = ?
                  AND commit_sha = ? AND run_token IS NOT DISTINCT FROM ? AND post_state IS NOT DISTINCT FROM ?
                  AND retry_at IS NOT DISTINCT FROM ? AND post_revision = ? AND COALESCE(run_round, 0) = ?
                  AND archived_at IS NULL AND lower(status) = 'reviewing'
                """, ps -> {
            ps.setTimestamp(1, Timestamp.from(dueAt));
            ps.setString(2, run.reviewId());
            ps.setString(3, run.commit());
            ps.setString(4, run.token());
            ps.setString(5, run.postState());
            ps.setTimestamp(6, run.lease());
            ps.setInt(7, run.revision());
            ps.setInt(8, run.round());
        });
    }
}
