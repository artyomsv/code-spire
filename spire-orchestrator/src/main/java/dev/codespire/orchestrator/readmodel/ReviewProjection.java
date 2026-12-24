package dev.codespire.orchestrator.readmodel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ArchivedNotice;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.pipeline.PostingRetry;
import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeSubject;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.catalog.LlmModelCatalog;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.BlockingRule;
import dev.codespire.orchestrator.review.restart.ReviewRestartStore;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import dev.codespire.orchestrator.ws.ReviewChangeNotices;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * The reviews read model (DATA-MODEL §5) — the single writer to
 * {@code review_status} + {@code review_event}, and the source for GET
 * /api/reviews, GET /api/reviews/{workspace}/{slug}/{pr}, and the /ws/reviews
 * live feed. Projected from the sagas; rebuildable from the event streams.
 */
@ApplicationScoped
public class ReviewProjection {

    private static final Logger LOG = Logger.getLogger(ReviewProjection.class);
    /** {@link ReviewDetail.FindingView#origin()} for a finding a human filed with {@code /finding};
     *  null is a finding the review produced, and is what every row stored before the field existed
     *  reads back as. Named once because it is now a value three methods agree on, one of which
     *  ({@link #unionConversationFindings}) decides what the dashboard shows by it. */
    static final String CONVERSATION_ORIGIN = "conversation";

    // Active-step index for the pipeline stepper (6 = every step done).
    public static final int STAGE_RECEIVED = 0;
    public static final int STAGE_DIFF = 1;
    public static final int STAGE_CONTEXT = 2;
    public static final int STAGE_REVIEW = 3;
    public static final int STAGE_COMMENTS = 4;
    public static final int STAGE_POSTING = 5;
    public static final int STAGE_DONE = 6;

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper mapper;

    @Inject
    ReviewChangeNotices notices;

    @Inject
    EncryptionService encryption;

    /** No cycle: the broadcaster reads conditions through its own queries, never through here. */
    @Inject
    AttentionBroadcaster attention;

    /** The vendor badge of a review's model: manual models first, then the public catalog. */
    @Inject
    LlmModelCatalog catalog;

    /** A failed review's automatic restart, on its page. */
    @Inject ReviewRestartStore restarts;

    @Inject AutomaticRestartSettings restartSettings;
    @Inject DeferredFindings deferredFindings; // what the rounds did not post

    public Optional<java.util.UUID> repositoryIdOf(String reviewId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT repository_id FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getObject(1, java.util.UUID.class)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read review repository", e);
        }
    }

    /** Claim a new legacy review key, or verify its existing owner; never relink an unmapped row. */
    public boolean claimRepository(String reviewId, java.util.UUID repositoryId, RepoRef repo, long prId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO review_status(review_id,repository_id,workspace,slug,pr_id,status)
                VALUES (?,?,?,?,?,'received') ON CONFLICT (review_id) DO UPDATE
                SET repository_id=EXCLUDED.repository_id
                WHERE review_status.repository_id=EXCLUDED.repository_id
                """)) {
            ps.setString(1, reviewId); ps.setObject(2, repositoryId);
            ps.setString(3, repo.workspace()); ps.setString(4, repo.slug()); ps.setLong(5, prId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot claim review repository", e);
        }
    }

    // ---- writes (called by the sagas) --------------------------------------

    /**
     * Upsert the header of a review and reset its status/stage for a (re)run, {@code answering} included (the reviewId
     * is stable per PR, so a stuck "responding…" flag must not bleed into the new run). Not tied to a round: the
     * observe-only header; an accepted run writes {@link #registerRunHeader}.
     */
    public void registerHeader(String reviewId, RepoRef repo, long prId, String title, String author,
                               String authorId, String sourceBranch, String destBranch, String sha,
                               String htmlUrl, String providerType, String status, int stage) {
        upsertHeader(reviewId, repo, prId, title, author, authorId, sourceBranch, destBranch, sha,
                htmlUrl, providerType, status, stage, NO_ROUND);
    }

    /** An accepted run's header: {@link #registerHeader}'s fields, with the run's round (V121). */
    public record RunHeader(String reviewId, int round, RepoRef repo, long prId, String title, String author,
                            String authorId, String sourceBranch, String destBranch, String sha, String htmlUrl,
                            String providerType) {
    }

    /**
     * {@link #registerHeader} for an accepted run, which records its round in {@code run_round}. Written once per round,
     * on the row it writes (V121): a header a later round wrote, or this round's already set up by the sweep's readying,
     * is never replaced (a caller that paused while a newer run started at once, or while the sweep readied its run).
     */
    public void registerRunHeader(RunHeader h) {
        upsertHeader(h.reviewId(), h.repo(), h.prId(), h.title(), h.author(), h.authorId(), h.sourceBranch(),
                h.destBranch(), h.sha(), h.htmlUrl(), h.providerType(), "reviewing", STAGE_DIFF, h.round());
    }

    /**
     * Refresh a review's PR metadata WITHOUT claiming a run (status, stage, attempt, error detail and answering kept),
     * for a commit the aggregate already reviewed (a re-delivered webhook, a "test" delivery): {@link #registerHeader}
     * would overwrite the finished outcome with {@code reviewing}, which no run would ever move on again.
     */
    public void refreshHeader(String reviewId, RepoRef repo, long prId, String title, String author,
                              String authorId, String sourceBranch, String destBranch, String sha,
                              String htmlUrl, String providerType) {
        upsertHeader(reviewId, repo, prId, title, author, authorId, sourceBranch, destBranch, sha,
                htmlUrl, providerType, "reviewing", STAGE_DIFF, REFRESH);
    }

    /** {@code claimRound}: {@link #REFRESH} keeps the row's outcome (status/stage then only fill a first INSERT). */
    private void upsertHeader(String reviewId, RepoRef repo, long prId, String title, String author,
                              String authorId, String sourceBranch, String destBranch, String sha,
                              String htmlUrl, String providerType, String status, int stage, int claimRound) {
        // A new run clears what the forge held for the previous head (ADR-047) and gets a fresh run_token (runTokenOf);
        // a refresh keeps the row's token as it keeps its outcome.
        boolean claimRun = claimRound != REFRESH;
        String outcomeColumns = claimRun
                ? "status = EXCLUDED.status, stage = EXCLUDED.stage, attempt = 1, "
                        + "error_detail = NULL, answering = FALSE, "
                        + "posted_verdict = NULL, posted_review_ref = NULL, posted_review_url = NULL, "
                        + "run_token = EXCLUDED.run_token,"
                        + (claimRound > NO_ROUND ? " run_round = EXCLUDED.run_round," : "")
                : "";
        String sql = """
                INSERT INTO review_status (review_id, workspace, slug, pr_id, title, author, author_id,
                        source_branch, dest_branch, commit_sha, html_url, provider_type, status, stage,
                        attempt, run_token, run_round, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, %s, ?, now())
                ON CONFLICT (review_id) DO UPDATE SET
                        title = EXCLUDED.title, author = EXCLUDED.author, author_id = EXCLUDED.author_id,
                        source_branch = EXCLUDED.source_branch, dest_branch = EXCLUDED.dest_branch,
                        commit_sha = EXCLUDED.commit_sha, html_url = EXCLUDED.html_url,
                        provider_type = EXCLUDED.provider_type,
                        %s updated_at = now() %s
                """.formatted(NEW_RUN_TOKEN, outcomeColumns, claimRound > NO_ROUND ? ONCE_PER_ROUND : "");
        update(sql, ps -> {
            ps.setString(1, reviewId);
            ps.setString(2, repo.workspace());
            ps.setString(3, repo.slug());
            ps.setLong(4, prId);
            ps.setString(5, title);
            ps.setString(6, author);
            ps.setString(7, authorId);
            ps.setString(8, sourceBranch);
            ps.setString(9, destBranch);
            ps.setString(10, sha);
            ps.setString(11, htmlUrl);
            ps.setString(12, providerType == null ? "" : providerType);
            ps.setString(13, status);
            ps.setInt(14, stage);
            ps.setObject(15, claimRound > NO_ROUND ? claimRound : null, java.sql.Types.INTEGER);
        });
        broadcast(reviewId);
    }

    /** Set status only, keeping the current stage (terminal failures/cancels). */
    public void updateStatus(String reviewId, String status) {
        update("UPDATE review_status SET status = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setString(1, status);
            ps.setString(2, reviewId);
        });
        broadcast(reviewId);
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
    public void projectTerminalFailure(String reviewId) {
        update("""
                UPDATE review_status SET status = 'failed', updated_at = now()
                 WHERE review_id = ? AND lower(status) <> 'refused' AND post_state IS NULL
                """, ps -> ps.setString(1, reviewId));
        broadcast(reviewId);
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
    public void projectTerminalFailure(String reviewId, int stage, String note, String error) {
        String storedError = encryptedError(error, reviewId);
        update("""
                UPDATE review_status
                   SET status = 'failed', stage = ?, note = ?, error_detail = ?, updated_at = now()
                 WHERE review_id = ? AND lower(status) <> 'refused'
                """, ps -> {
            ps.setInt(1, stage);
            ps.setString(2, note);
            ps.setString(3, storedError);
            ps.setString(4, reviewId);
        });
        broadcast(reviewId);
    }

    public void updateStatus(String reviewId, String status, int stage) {
        update("UPDATE review_status SET status = ?, stage = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setString(1, status);
            ps.setInt(2, stage);
            ps.setString(3, reviewId);
        });
        broadcast(reviewId);
    }

    /** Current runs complete in the posting transaction. A delayed event for a legacy run must
     * never complete a newer request, even if it reused the same head and summary thread. */
    public void projectCompletion(String reviewId, String commit, String summary, long sequence) {
        update("""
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
        broadcast(reviewId);
    }

    public void updateStage(String reviewId, int stage) {
        update("UPDATE review_status SET stage = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setInt(1, stage);
            ps.setString(2, reviewId);
        });
        broadcast(reviewId);
    }

    /** The PR's own Open/Merged/Closed state — independent of the review status (fix: PR-state badge). */
    public void setPrState(String reviewId, String prState) {
        update("UPDATE review_status SET pr_state = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setString(1, prState);
            ps.setString(2, reviewId);
        });
        broadcast(reviewId);
    }

    /**
     * Whether this pull request's source branch lives in a different repository than its base.
     *
     * <p>Its own write rather than a fourteenth parameter on {@code registerHeader}. That method
     * already takes thirteen, and a component added to a call that long is dropped silently at a
     * rebuild site — the trap this project records for wire records applies to method signatures for
     * the same reason. {@code setPrState} sits here for the same reason.
     *
     * <p>No broadcast: nothing on the dashboard renders it, and it changes only when a pull-request
     * event has just triggered one anyway.
     */
    public void setFromFork(String reviewId, boolean fromFork) {
        update("UPDATE review_status SET from_fork = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setBoolean(1, fromFork);
            ps.setString(2, reviewId);
        });
    }

    public void setNote(String reviewId, String note) {
        update("UPDATE review_status SET note = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setString(1, note);
            ps.setString(2, reviewId);
        });
    }

    /**
     * Why this review's harness run was refused (harness reviews, step 5), or null for none: the attention feed raises
     * a row for a refused review that carries one.
     *
     * <p>No {@code updated_at} bump: the refusal is written beside the status change that bumps it, and the clear at
     * each new round's start must not count as progress for the stuck-review check.
     */
    public void setHarnessRefusal(String reviewId, String reason) {
        update("UPDATE review_status SET harness_refusal = ? WHERE review_id = ?", ps -> {
            ps.setString(1, reason);
            ps.setString(2, reviewId);
        });
    }

    /**
     * The operator acknowledged this review's current stuck/failed state, so the attention panel
     * stops raising a row for it. A later failure raises it again, because the panel compares this
     * against {@code updated_at}.
     *
     * <p>Deliberately does NOT bump {@code updated_at}, unlike every other write here. The panel's
     * predicate is {@code updated_at > attention_ack_at}; bumping both would leave them equal and
     * make the acknowledgement a no-op — or, worse, race into re-raising the row it just dismissed.
     */
    public void acknowledgeAttention(String reviewId) {
        update("UPDATE review_status SET attention_ack_at = now() WHERE review_id = ?",
                ps -> ps.setString(1, reviewId));
        attention.refresh();
    }

    /**
     * Bump the review's updated_at and push a fresh summary to live clients — used by
     * activity that changes detail-page data (conversation turns, follow-up costs)
     * without going through a status/stage write, which would otherwise broadcast.
     */
    public void touch(String reviewId) {
        update("UPDATE review_status SET updated_at = now() WHERE review_id = ?", ps -> {
            ps.setString(1, reviewId);
        });
        broadcast(reviewId);
    }

    /**
     * Transient "the bot is answering a reply" hint (fix #5), set and cleared here for every reply at once; {@code
     * AnsweringMarks} keeps it per reply (V122), and V122's trigger drops the review's outstanding replies when this
     * clears it. Also reset on the next run by {@link #registerHeader}, so a follow-up that terminally DLQs leaves it
     * set only until that run. Also bumps updated_at and broadcasts, so callers should not additionally call {@link
     * #touch} (would double-broadcast).
     */
    public void setAnswering(String reviewId, boolean answering) {
        update("UPDATE review_status SET answering = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setBoolean(1, answering);
            ps.setString(2, reviewId);
        });
        broadcast(reviewId);
    }

    /**
     * Persist the technical error behind a terminal failure so the UI can show WHY
     * a review failed. Encrypted at rest (AAD = reviewId, like findings) and bounded
     * — a provider error can be a large blob and may echo fragments of the diff.
     */
    public void setError(String reviewId, String error) {
        String stored = encryptedError(error, reviewId);
        update("UPDATE review_status SET error_detail = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setString(1, stored);
            ps.setString(2, reviewId);
        });
    }

    /** Encrypt-at-rest with the review as AAD, truncated to the column; blank and null store as NULL. */
    private String encryptedError(String error, String reviewId) {
        if (error == null || error.isBlank()) {
            return null;
        }
        String stripped = error.strip();
        return encryption.encryptString(stripped.substring(0, Math.min(stripped.length(), 4000)), reviewId);
    }

    /** The current attempt (pipeline run) count for a review; 1 when unknown (C8 retry budget). */
    public int currentAttempt(String reviewId) {
        try (Connection c = dataSource.getConnection();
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
    public void retryPipeline(String reviewId, int attempt, String note) {
        update("""
                UPDATE review_status SET attempt = ?, status = 'reviewing', stage = ?, note = ?, updated_at = now()
                WHERE review_id = ?
                """, ps -> {
            ps.setInt(1, attempt);
            ps.setInt(2, STAGE_DIFF);
            ps.setString(3, note);
            ps.setString(4, reviewId);
        });
        broadcast(reviewId);
    }

    /**
     * Schedule the next attempt instead of dispatching it now: bumps the attempt counter, keeps the row
     * in {@code reviewing} (the run IS still in flight, just waiting) and records when it comes due.
     */
    public void scheduleRetry(String reviewId, int attempt, String note, Instant dueAt) {
        // Never restart a refused review or one that has already reached posting.
        update("""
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
        broadcast(reviewId);
    }

    public record RetryClaim(String reviewId, String commit, String token, String postState, Timestamp lease,
                             int revision, int round) {
        public RetryClaim(String reviewId, String commit, String token, String postState, Timestamp lease, int revision) {
            this(reviewId, commit, token, postState, lease, revision, 0);
        }

        public RetryClaim(String reviewId, String commit, String token, String postState, Timestamp lease) {
            this(reviewId, commit, token, postState, lease, 0);
        }
    }

    /** Only the dispatched revision may yield the next one. Keep failure accounting untouched. */
    public void pace(dev.codespire.contract.event.IntegrationEvent.PostProgress progress) {
        update("""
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
        broadcast(progress.reviewId());
    }

    public List<String> claimDueRetries(Instant now) {
        return claimRuns(now).stream().map(RetryClaim::reviewId).toList();
    }

    /** Only one sweeper wins. Capture the run and its phase before a re-run can replace either. */
    public List<RetryClaim> claimRuns(Instant now) {
        List<RetryClaim> claimed = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     UPDATE review_status SET retry_at = CASE WHEN post_state = 'pending' THEN ?::timestamptz END, updated_at = now()
                      WHERE retry_at IS NOT NULL AND retry_at <= ? AND archived_at IS NULL
                        AND (post_resume_at IS NULL OR post_resume_at <= ?)
                        AND (post_state IS NULL OR (post_state = 'pending' AND pr_state = 'OPEN')) AND lower(status) = 'reviewing'
                      RETURNING review_id, commit_sha, run_token, post_state, retry_at, post_revision, run_round
                     """)) {
            ps.setTimestamp(1, Timestamp.from(now.plusSeconds(120)));
            ps.setTimestamp(2, Timestamp.from(now));
            ps.setTimestamp(3, Timestamp.from(now));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    claimed.add(new RetryClaim(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getTimestamp(5), rs.getInt(6), rs.getInt(7)));
                }
            }
        } catch (SQLException e) {
            LOG.warnf(e, "Could not claim due review retries");
            return List.of();
        }
        claimed.forEach(run -> broadcast(run.reviewId()));
        return claimed;
    }

    /** Cancel a scheduled retry — the run reached a terminal state before it came due. */
    public void clearScheduledRetry(String reviewId) {
        update("UPDATE review_status SET retry_at = NULL WHERE review_id = ? AND retry_at IS NOT NULL",
                ps -> ps.setString(1, reviewId));
    }

    /** A failed dispatch can restore only its own claim, never a later wait or another run. */
    public void rescheduleRetry(RetryClaim run, Instant dueAt) {
        update("""
                UPDATE review_status SET retry_at = ?, updated_at = now() WHERE review_id = ?
                  AND commit_sha = ? AND run_token IS NOT DISTINCT FROM ? AND post_state IS NOT DISTINCT FROM ?
                  AND retry_at IS NOT DISTINCT FROM ? AND post_revision = ? AND archived_at IS NULL AND lower(status) = 'reviewing'
                """, ps -> {
            ps.setTimestamp(1, Timestamp.from(dueAt));
            ps.setString(2, run.reviewId());
            ps.setString(3, run.commit());
            ps.setString(4, run.token());
            ps.setString(5, run.postState());
            ps.setTimestamp(6, run.lease());
            ps.setInt(7, run.revision());
        });
    }

    /** Record the generated review's findings against the row. Usage/cost live on the ledger
     *  ({@code llm_charge}), written separately — see roadmap item 11. */
    public void recordOutcome(String reviewId, ReviewResult result, int stage) {
        // Findings quote the source under review — encrypt at rest (AAD = reviewId).
        String findingsJson = encryption.encryptString(toFindingsJson(result.findings()), reviewId);
        update("""
                UPDATE review_status SET findings_count = ?, findings_json = ?, degraded = ?, stage = ?,
                       %s, updated_at = now()
                WHERE review_id = ?
                """.formatted(ReviewCompleteness.outcomeColumns(result)), ps -> {
            ps.setInt(1, result.findings().size());
            ps.setString(2, findingsJson);
            // Written on every outcome, not only when true: a later good run has to be able to clear
            // it, or the attention row it drives becomes permanent.
            ps.setBoolean(3, result.degraded());
            ps.setInt(4, stage);
            ps.setString(5, reviewId);
        });
        broadcast(reviewId);
    }

    /**
     * Snapshot the run that actually reached the SCM — the source for the next
     * follow-up's {@link PriorRun} (ADR-019). Copies {@code open_findings_json}
     * verbatim (already encrypted with AAD = reviewId) rather than re-encrypting —
     * the carry-forward baseline (this round's new findings + prior still-open/
     * unchanged ones, ADR-019 refinement) — falling back to {@code findings_json}
     * when it is NULL (a review predating {@link #recordOpenFindings}, or one that
     * skipped it), which preserves the original copy-verbatim behavior.
     *
     * <p>Guarded by {@code commit_sha}: the UPDATE only applies when {@code commit}
     * still matches the review's current commit. A superseded run's CommentsPosted
     * — reachable only through the worker's head-re-check race — carries a stale
     * commit that can no longer match (a newer run's header/outcome write has since
     * advanced {@code commit_sha}), so the write no-ops and the prior, consistent
     * snapshot is left in place instead of being paired with findings that may
     * already hold the newer run's data. {@code runToken} is the posting run's; null is not known to be complete.
     */
    public void recordPosted(String reviewId, String commit, String summaryCommentId, String runToken) {
        update("""
                UPDATE review_status SET last_posted_commit = ?, last_summary_comment_id = ?,
                       posted_findings_json = COALESCE(open_findings_json, findings_json), %s, updated_at = now()
                 WHERE review_id = ? AND commit_sha = ?
                """.formatted(ReviewCompleteness.POSTED_COLUMN), ps -> {
            ps.setString(1, commit);
            ps.setString(2, summaryCommentId);
            ps.setString(3, runToken);
            ps.setString(4, reviewId);
            ps.setString(5, commit);
        });
    }

    /** Same commit guard as {@link #recordPosted}: a superseded run's event cannot stamp the newer head (ADR-047). */
    public void recordPostedVerdict(String reviewId, String commit, ReviewVerdict verdict, String reviewRef, String reviewUrl) {
        update("""
                UPDATE review_status SET posted_verdict = ?, posted_review_ref = ?, posted_review_url = ?, updated_at = now()
                 WHERE review_id = ? AND commit_sha = ?
                """, ps -> {
            ps.setString(1, verdict.name());
            ps.setString(2, reviewRef);
            ps.setString(3, reviewUrl);
            ps.setString(4, reviewId);
            ps.setString(5, commit);
        });
    }

    /** The open BLOCKER count: {@link #openBlocking} at {@code BLOCKER}, the rule before V115 (ADR-047 D1, D4). */
    public int openBlockers(String reviewId) {
        return openBlocking(reviewId, BlockingRule.at(BlockApprovalAt.BLOCKER));
    }

    /** The open findings that hold the pull request under {@code rule}, over the set {@link #openCounts} shows. */
    public int openBlocking(String reviewId, BlockingRule rule) {
        try (Connection c = dataSource.getConnection()) {
            ReviewRow row = loadRow(c, reviewId);
            return row == null ? 0 : openCounts(row).blocking(rule);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot count open blocking findings", e);
        }
    }

    /**
     * The last POSTED run's snapshot a follow-up review reconciles against
     * (ADR-019) — empty when the PR has never been posted to. Never throws: a
     * read/decrypt/parse failure degrades to empty, same posture as {@link #parseFindings}.
     */
    public Optional<PriorRun> priorRunFor(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT last_posted_commit, last_summary_comment_id, posted_findings_json, reconciliation_json, "
                             + "posted_complete FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getString("last_posted_commit") == null) {
                    return Optional.empty();
                }
                ThreadIndex index = buildThreadIndex(loadThreadRows(c, reviewId));
                // Defense on read: a row written before the anchor-merge fix (or written straight
                // from recordOutcome's raw findings_json, never deduped) can still hold two entries
                // at the same path:line — dedupe here too so legacy data can't produce the same
                // ambiguous-verdict-matching bug the write-side fix (recordOpenFindings) prevents
                // for new baselines.
                List<ReviewDetail.FindingView> posted =
                        dedupeByAnchor(parseFindings(rs.getString("posted_findings_json"), reviewId));
                List<ReconciliationEntry> entries = parseReconciliationEntries(rs.getString("reconciliation_json"),
                        reviewId);
                // Declined is final (round-aware re-review, slice 3): a review that started before a decline and
                // rewrote the carried findings after it cannot carry the declined thread as open again.
                Set<String> declinedThreads = new HashSet<>();
                entries.stream().filter(ReconciliationEntry::declined).map(ReconciliationEntry::threadRef)
                        .filter(java.util.Objects::nonNull).forEach(declinedThreads::add);
                List<PriorFinding> findings = toPriorFindings(posted, index).stream()
                        .filter(f -> f.threadRef() == null || !declinedThreads.contains(f.threadRef())).toList();
                return Optional.of(new PriorRun(rs.getString("last_posted_commit"),
                        rs.getString("last_summary_comment_id"), findings,
                        DeclinedFindings.of(entries, findings, reviewId), rs.getBoolean("posted_complete")));
            }
        } catch (SQLException e) {
            LOG.warnf(e, "priorRunFor read failed for %s", reviewId);
            return Optional.empty();
        }
    }

    /** Skips (with a WARN) any finding whose loc doesn't parse — never lets a malformed
     *  row throw into the saga. */
    private List<PriorFinding> toPriorFindings(List<ReviewDetail.FindingView> views, ThreadIndex index) {
        List<PriorFinding> out = new ArrayList<>();
        for (ReviewDetail.FindingView f : views) {
            try {
                out.add(toPriorFinding(f, index));
            } catch (RuntimeException e) {
                LOG.warnf("Skipping malformed posted finding for prior-run projection: %s", f.loc());
            }
        }
        return out;
    }

    /**
     * loc is "path:line" (existing format) split at the LAST ':'. Prefers the CURRENT thread for the
     * loc from the {@code review_thread} index (the freshest posted comment — so a finding re-posted
     * across rounds reconciles against its LATEST thread, not a stale, already-resolved earlier one),
     * and falls back to the entry's STORED threadRef only when it has no current review_thread row
     * (pure carry-forward — a still-open finding's original thread survives even with no row for its loc).
     */
    private PriorFinding toPriorFinding(ReviewDetail.FindingView f, ThreadIndex index) {
        int splitAt = f.loc().lastIndexOf(':');
        String path = f.loc().substring(0, splitAt);
        int line = Integer.parseInt(f.loc().substring(splitAt + 1));
        String current = index.threadByLoc().get(f.loc());
        String threadRef = current != null ? current : f.threadRef();
        return new PriorFinding(path, line, severityFromSlug(f.sev()), f.msg(), threadRef, f.origin());
    }

    /** Reverse of {@link #severitySlug} — lossy for NIT/INFO (both slug to "nit");
     *  an unrecognized slug falls back to INFO rather than throwing. */
    static Severity severityFromSlug(String slug) {
        return switch (slug) {
            case "critical" -> Severity.BLOCKER;
            case "warning" -> Severity.MAJOR;
            case "suggestion" -> Severity.MINOR;
            case "nit" -> Severity.NIT;
            default -> Severity.INFO;
        };
    }

    /**
     * Merge each verdict with its originating prior finding (matched by threadRef,
     * falling back to path+line — a prior finding whose inline post failed has no
     * threadRef), then MERGE-UPSERT the resulting entries into the existing
     * {@code reconciliation_json} rather than replacing it wholesale: a prior round's
     * entry with no match this round is retained as-is (resolved/acknowledged history
     * stays visible on the dashboard across rounds), and a re-verdicted entry replaces
     * its earlier self in place. Only the serialization/parse steps are lenient: a
     * JSON failure logs and skips (existing state loads as empty / the write is
     * skipped) rather than throwing into the saga. A SQLException from the UPDATE
     * itself still propagates, like every other write in this class.
     */
    public void recordReconciliation(String reviewId, List<FindingVerdict> verdicts,
                                     List<PriorFinding> priorFindings) {
        List<ReconciliationEntry> incoming = verdicts.stream()
                .map(v -> toReconciliationEntry(v, matchPriorFinding(v, priorFindings)))
                .toList();
        List<ReconciliationEntry> merged = mergeReconciliation(loadReconciliationEntries(reviewId), incoming);
        writeReconciliation(reviewId, merged);
    }

    private PriorFinding matchPriorFinding(FindingVerdict v, List<PriorFinding> priorFindings) {
        return priorFindings.stream()
                .filter(f -> v.threadRef() != null && v.threadRef().equals(f.threadRef()))
                .findFirst()
                .or(() -> priorFindings.stream()
                        .filter(f -> f.path().equals(v.path()) && f.line() == v.line())
                        .findFirst())
                .orElse(null);
    }

    /** {@code origin} comes from the matched prior finding, like severity and message: a verdict
     *  carries none of the three, and once a conversation finding is reconciled its verdict row is
     *  the only place the dashboard can still say a person filed it. Null when nothing matched —
     *  the same "review-derived" reading a row stored before the field existed has. */
    private ReconciliationEntry toReconciliationEntry(FindingVerdict v, PriorFinding match) {
        String sev = severitySlug(match == null ? Severity.INFO : match.severity());
        String msg = match == null ? "" : match.message();
        String origin = match == null ? null : match.origin();
        Decline decline = v.decline();
        return new ReconciliationEntry(sev, v.path() + ":" + v.line(), msg, v.status().name(), v.note(),
                v.threadRef(), origin, decline == null ? null : decline.source().name(),
                decline == null ? null : decline.actorId(), decline == null ? null : decline.actorHandle());
    }

    /** The stored {@code reconciliation_json}, decrypted and parsed — empty (never throws) on a
     *  missing column, decrypt failure, or parse failure, same posture as {@link #parseReconciliation}. */
    private List<ReconciliationEntry> loadReconciliationEntries(String reviewId) {
        String stored;
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT reconciliation_json FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                stored = rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            LOG.warnf(e, "reconciliation_json read failed for %s", reviewId);
            return List.of();
        }
        return parseReconciliationEntries(stored, reviewId);
    }

    /** A stored {@code reconciliation_json} value, decrypted and parsed; empty (never throws, never null) on a failure. */
    List<ReconciliationEntry> parseReconciliationEntries(String stored, String reviewId) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        String json;
        try {
            json = encryption.decryptString(stored, reviewId);
        } catch (RuntimeException notEncrypted) {
            json = stored; // legacy plaintext row
        }
        try {
            List<ReconciliationEntry> entries = mapper.readerForListOf(ReconciliationEntry.class).readValue(json);
            return entries == null ? List.of() : entries;
        } catch (Exception e) {
            LOG.debugf("Failed to parse reconciliation_json for merge: %s", e.getMessage());
            return List.of();
        }
    }

    /** Verdict statuses (as stored — enum {@code name()}, not the display slug) that represent
     *  permanently closed history rather than an actively tracked open concern. */
    private static final Set<String> CLOSED_STATUSES = Set.of("RESOLVED", "ACKNOWLEDGED", "SUPERSEDED");

    /**
     * Key = threadRef when non-null, else loc. An incoming entry replaces the existing entry at the
     * same key IN PLACE (keeps its position — a re-verdicted finding doesn't jump to the bottom); an
     * incoming entry with no existing match is appended. An existing entry with NO match this round
     * is retained only when its status is closed (RESOLVED/ACKNOWLEDGED/SUPERSEDED) — that is
     * permanent history and stays visible on the dashboard across rounds. An existing entry with an
     * OPEN status (STILL_OPEN/UNCHANGED) and no match this round is DROPPED: it was merged into
     * another tracked entry (anchor dedupe) or otherwise exited tracking, and carrying it forward
     * unchanged would leave an un-updatable ghost row that can never be re-verdicted again.
     *
     * <p>Invariant: the view's open rows always correspond to currently-tracked findings; its
     * closed rows are permanent history.
     */
    private List<ReconciliationEntry> mergeReconciliation(List<ReconciliationEntry> existing,
                                                          List<ReconciliationEntry> incoming) {
        Map<String, ReconciliationEntry> byKey = new HashMap<>();
        for (ReconciliationEntry e : incoming) {
            byKey.put(reconciliationKey(e), e);
        }
        List<ReconciliationEntry> merged = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ReconciliationEntry old : existing) {
            String key = reconciliationKey(old);
            ReconciliationEntry replacement = old.declined() ? null : byKey.get(key);
            if (old.declined()) {
                // Declined is final (slice 3): a review that started before the decline must not reopen it.
                merged.add(old);
                seen.add(key);
            } else if (replacement != null) {
                merged.add(replacement);
                seen.add(key);
            } else if (CLOSED_STATUSES.contains(old.status())) {
                merged.add(old);
                seen.add(key);
            }
            // else: an unmatched OPEN-status entry is a ghost — drop it.
        }
        for (ReconciliationEntry e : incoming) {
            if (seen.add(reconciliationKey(e))) {
                merged.add(e);
            }
        }
        return merged;
    }

    /** A declined finding as the projection closes it: its thread, place, severity, the note, and how and who. */
    public record Declined(String threadRef, String loc, Severity severity, String note, Decline decline) {
    }

    /**
     * Closes a declined finding at once (round-aware re-review, slice 3): in one transaction its thread gets a declined
     * ACKNOWLEDGED entry in {@code reconciliation_json}, and the finding leaves this round's {@code findings_json} and
     * the carried {@code open_findings_json} and {@code posted_findings_json}, so the blocking count, the review card and
     * the next round's prior run all stop counting it. By its thread, or by place and severity for a finding of this
     * round that has no thread in the JSON yet. Idempotent: a second call finds nothing left to remove.
     */
    public void recordDeclined(String reviewId, Declined declined) {
        try (Connection c = dataSource.getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                DeclinedColumns columns = DeclinedColumns.read(c, reviewId);
                if (columns == null) {
                    c.rollback();
                    return;
                }
                List<ReviewDetail.FindingView> all = new ArrayList<>();
                all.addAll(parseFindings(columns.findings(), reviewId));
                all.addAll(parseFindings(columns.open(), reviewId));
                all.addAll(parseFindings(columns.posted(), reviewId));
                String sev = severitySlug(declined.severity());
                DeclinedRow isIt = DeclinedRow.of(declined, sev, all, buildThreadIndex(loadThreadRows(c, reviewId))
                        .locByThread().getOrDefault(declined.threadRef(), declined.loc()));
                ReviewDetail.FindingView found = all.stream().filter(isIt.matcher()).findFirst().orElse(null);
                ReconciliationEntry entry = new ReconciliationEntry(sev, found == null ? declined.loc() : found.loc(),
                        found == null ? "" : found.msg(), FindingVerdict.Status.ACKNOWLEDGED.name(), declined.note(),
                        declined.threadRef(), found == null ? null : found.origin(), declined.decline().source().name(),
                        declined.decline().actorId(), declined.decline().actorHandle());
                List<ReconciliationEntry> entries = DeclinedEntries.with( // one entry: never a round's merge
                        parseReconciliationEntries(columns.reconciliation(), reviewId), entry);
                columns.write(c, reviewId, new String[] {
                        without(columns.findings(), reviewId, isIt.matcher()),
                        without(columns.open(), reviewId, isIt.matcher()),
                        without(columns.posted(), reviewId, isIt.matcher()),
                        encryption.encryptString(mapper.writeValueAsString(entries), reviewId)});
                c.commit();
            } catch (SQLException | JsonProcessingException | RuntimeException e) {
                c.rollback();
                throw new IllegalStateException("could not close the declined finding of thread "
                        + declined.threadRef() + " on " + reviewId, e);
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not close the declined finding of thread "
                    + declined.threadRef() + " on " + reviewId, e);
        }
        notices.changed(reviewId);
    }

    /** A findings column without the declined finding; null stays null. */
    private String without(String stored, String reviewId,
                           java.util.function.Predicate<ReviewDetail.FindingView> isIt) throws JsonProcessingException {
        if (stored == null) {
            return null;
        }
        List<ReviewDetail.FindingView> kept = parseFindings(stored, reviewId).stream().filter(isIt.negate()).toList();
        return encryption.encryptString(mapper.writeValueAsString(kept), reviewId);
    }

    static String reconciliationKey(ReconciliationEntry e) {
        return e.threadRef() != null ? "t:" + e.threadRef() : "l:" + e.loc();
    }

    private void writeReconciliation(String reviewId, List<ReconciliationEntry> entries) {
        String json;
        try {
            json = mapper.writeValueAsString(entries);
        } catch (JsonProcessingException e) {
            LOG.warn("Failed to serialize reconciliation verdicts", e);
            return;
        }
        String encrypted = encryption.encryptString(json, reviewId);
        update("UPDATE review_status SET reconciliation_json = ?, updated_at = now() WHERE review_id = ?", ps -> {
            ps.setString(1, encrypted);
            ps.setString(2, reviewId);
        });
    }

    /** Wire shape for {@code reconciliation_json}: one entry per verdict, merged with its finding.
     *  A stored entry written before {@code origin} existed simply has no such key and reads back
     *  null — review-derived, which is what every one of them is. */
    record ReconciliationEntry(String sev, String loc, String msg, String status, String note,
                                       String threadRef, String origin, String src, String byId, String by) {

        /** An entry nobody declined: every verdict but a declined ACKNOWLEDGED one, and every entry before slice 3. */
        ReconciliationEntry(String sev, String loc, String msg, String status, String note, String threadRef,
                            String origin) {
            this(sev, loc, msg, status, note, threadRef, origin, null, null, null);
        }

        /** Declined (round-aware re-review, slice 3): closed for good, never replaced by a later verdict. */
        boolean declined() {
            return src != null && FindingVerdict.Status.ACKNOWLEDGED.name().equals(status);
        }
    }

    /**
     * The carry-forward baseline for the NEXT follow-up's reconciliation (ADR-019 refinement) —
     * this round's brand-new findings (from {@code result}, threadRef unset — resolved at read time
     * via the thread-index join like a fresh {@code findings_json} row) UNION every prior finding
     * still open after this round's verdicts (STILL_OPEN/UNCHANGED, or no matching verdict at all —
     * carrying an unmatched prior finding is the safer default over silently dropping it) UNION any
     * conversation finding ({@link #addConversationFinding}) this round's verdicts never judged (see
     * {@link #unmatchedConversationFindings}). A carried finding keeps its ORIGINAL
     * threadRef/severity/message so it survives even when no {@code review_thread} row exists for
     * its loc. Written to {@code open_findings_json}, encrypted (AAD = reviewId); lenient on
     * serialization failure (WARN + skip), like {@link #recordReconciliation}.
     *
     * <p><b>Origin is carried per entry, not re-derived.</b> {@link #stillOpenPriorFindings} sources
     * each carried finding's {@code origin} straight from its {@link PriorFinding#origin()}, and
     * {@link #unmatchedConversationFindings} passes its {@code FindingView} through unchanged — so a
     * conversation finding keeps its tag across a rename or a thread superseded in the
     * {@code review_thread} index, neither of which a loc/threadRef membership test survives (both
     * used to defeat an earlier re-tag-after-dedupe pass, in one direction silently mislabelling an
     * unrelated NEW finding that happened to land on a just-vacated conversation anchor, and in the
     * other silently dropping the tag when the carried entry's own loc or threadRef moved). Two
     * same-anchor entries — one from {@link #stillOpenPriorFindings}, one from
     * {@link #unmatchedConversationFindings} — still collapse to one row at {@link #dedupeByAnchor},
     * but that overlap is harmless now: both copies already agree on {@code origin}, so it no longer
     * matters which duplicate the merge keeps.
     *
     * <p>Runs inside one locked read-modify-write ({@code SELECT ... FOR UPDATE}, {@code @Transactional}):
     * {@code ManualCommandReceived} (a {@code /finding}) and {@code ReviewGenerated} (this method) are
     * handled by different sagas off different Kafka topics for the same reviewId, so an unlocked
     * read here could race a concurrent {@link #addConversationFinding} and have one writer's baseline
     * silently overwrite the other's.
     */
    @Transactional
    public void recordOpenFindings(String reviewId, ReviewResult result, List<FindingVerdict> verdicts,
                                   List<PriorFinding> priorFindings) {
        try (Connection c = dataSource.getConnection()) {
            LockedRow row = lockRowForUpdate(c, reviewId);
            // tryParseFindings, not parseFindings: this method REPLACES open_findings_json wholesale,
            // and unmatchedConversationFindings depends entirely on reading it. parseFindings'
            // ordinary degrade-to-empty-list posture is correct everywhere else in this file, but
            // here it would let a decrypt/parse failure silently destroy every human-filed finding on
            // the round -- the exact outcome the project-then-append reordering in
            // IntegrationSaga#fileConversationFinding exists to prevent, and the same hazard
            // mergeColumnOrSkip guards against on the /finding write path itself.
            Optional<List<ReviewDetail.FindingView>> currentOpenResult =
                    row == null ? Optional.of(List.of()) : tryParseFindings(row.openJson(), reviewId);
            if (currentOpenResult.isEmpty()) {
                LOG.warnf("recordOpenFindings: open_findings_json for %s failed to decrypt/parse; "
                        + "skipping the write rather than silently dropping any human-filed finding "
                        + "it cannot see", reviewId);
                return;
            }
            List<ReviewDetail.FindingView> currentOpen = currentOpenResult.get();

            List<ReviewDetail.FindingView> open = new ArrayList<>();
            result.findings().forEach(f -> open.add(toView(f)));
            open.addAll(stillOpenPriorFindings(verdicts, priorFindings));
            open.addAll(unmatchedConversationFindings(currentOpen, verdicts));

            String encrypted = encryptFindings(reviewId, dedupeByAnchor(open));
            if (encrypted != null) {
                writeOpenOnly(c, reviewId, encrypted);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("review_status write failed", e);
        }
    }

    /**
     * Add a finding raised in a conversation ({@code /finding}) to the carry-forward baseline.
     *
     * <p>Deliberately {@code open_findings_json} and NOT {@code findings_json}: the latter is the truthful record of
     * one model call (copied to {@code posted_findings_json} by {@link #recordPosted}), and a conversation finding did
     * not come from it; the former is the carry-forward baseline the next round reconciles against.
     *
     * <p><b>{@code posted_findings_json} is amended, never overwritten.</b> {@link #priorRunFor} is keyed off it and
     * only {@link #recordPosted} refreshes it, on the NEXT round; a {@code /finding} already lives on a real thread, so
     * leaving it out would deny an author who pushed a fix before any new review its reconciliation credit. Copying the
     * whole baseline would bypass {@code recordPosted}'s {@code WHERE commit_sha = ?} guard and could promote an
     * unposted baseline while {@code last_posted_commit} names the older run, so the CURRENT snapshot is read, this one
     * finding added, deduped and written back. Skipped when {@code last_posted_commit IS NULL}: nothing reads the
     * column yet, and writing it would invent a snapshot never posted.
     *
     * <p>Runs the same {@link #dedupeByAnchor} the baseline is always written through, so a
     * {@code /finding} on a line that already has an open finding merges into it rather than
     * doubling the count.
     *
     * <p>Runs inside one locked read-modify-write, for the same concurrent-writer reason documented
     * on {@link #recordOpenFindings}. Each column is merged (and, on failure, skipped) independently
     * by {@link #mergeColumnOrSkip} — a decrypt/parse failure on one column must not stop the other
     * from being updated, and must not silently replace either with just this one finding.
     *
     * <p>Broadcasts after every actual write, like every other mutation in this file — without it a
     * finding filed from a discussion reached the findings card and open count only once some
     * unrelated write happened to push a fresh summary. Skipped when nothing was written (no row, or
     * both columns failed to parse): there is nothing new for a live client to learn.
     */
    @Transactional
    public void addConversationFinding(String reviewId, String threadRef, String path, int line,
                                       Severity severity, String message) {
        ReviewDetail.FindingView finding = new ReviewDetail.FindingView(severitySlug(severity),
                path + ":" + line, message, threadRef, CONVERSATION_ORIGIN);
        try (Connection c = dataSource.getConnection()) {
            LockedRow row = lockRowForUpdate(c, reviewId);
            if (row == null) {
                LOG.warnf("addConversationFinding: no review_status row for %s", reviewId);
                return;
            }

            String encryptedOpen = mergeColumnOrSkip(reviewId, "open_findings_json", row.openJson(), finding);

            if (row.lastPostedCommit() == null) {
                if (encryptedOpen != null) {
                    writeOpenOnly(c, reviewId, encryptedOpen);
                    broadcast(reviewId);
                }
                return;
            }

            String encryptedPosted =
                    mergeColumnOrSkip(reviewId, "posted_findings_json", row.postedJson(), finding);
            if (encryptedOpen != null && encryptedPosted != null) {
                writeOpenAndPosted(c, reviewId, encryptedOpen, encryptedPosted);
                broadcast(reviewId);
            } else if (encryptedOpen != null) {
                writeOpenOnly(c, reviewId, encryptedOpen);
                broadcast(reviewId);
            } else if (encryptedPosted != null) {
                writePostedOnly(c, reviewId, encryptedPosted);
                broadcast(reviewId);
            } // else: both columns failed to parse -- nothing safe to write; already warned twice.
        } catch (SQLException e) {
            throw new IllegalStateException("review_status write failed", e);
        }
    }

    /**
     * Merge {@code finding} into one column's CURRENT content, or null if that content is non-null
     * but fails to decrypt/parse — a blind merge in that case ({@code parseFindings}'s ordinary
     * degrade-to-empty-list posture, correct everywhere else in this file) would silently REPLACE the
     * column with just this one finding, destroying whatever was actually stored there. This
     * read-modify-write is the one new place in the file where that degrade posture would be
     * destructive rather than merely lossy-on-read, because nothing wrote this column from scratch
     * before this method existed. Absent/blank current content is not a failure — there was
     * legitimately nothing to lose. Logs only the reviewId and column name on skip, never finding
     * text.
     */
    private String mergeColumnOrSkip(String reviewId, String columnName, String currentJson,
                                     ReviewDetail.FindingView finding) {
        Optional<List<ReviewDetail.FindingView>> parsed = tryParseFindings(currentJson, reviewId);
        if (parsed.isEmpty()) {
            LOG.warnf("addConversationFinding: %s for %s failed to decrypt/parse; skipping its write "
                    + "rather than silently replacing it with just this one finding", columnName, reviewId);
            return null;
        }
        List<ReviewDetail.FindingView> merged = new ArrayList<>(parsed.get());
        merged.add(finding);
        return encryptFindings(reviewId, dedupeByAnchor(merged));
    }

    /**
     * A {@code List<FindingView>} of strings cannot realistically fail to serialize — this catch is
     * defensive, not a path a real input reaches. It matters most on the {@code /finding} path:
     * {@link #mergeColumnOrSkip} returns whatever this returns, and {@code IntegrationSaga} still
     * tells the human "Filed as **MAJOR** at ..." because {@code fileConversationFinding} confirms
     * once the aggregate accepts the command, with no way to see that the read-model write beneath it
     * came back null. A silently dropped finding paired with an honest-looking confirmation is worse
     * than an error nobody sees, hence ERROR rather than WARN.
     */
    private String encryptFindings(String reviewId, List<ReviewDetail.FindingView> findings) {
        try {
            String json = mapper.writeValueAsString(findings);
            return encryption.encryptString(json, reviewId);
        } catch (JsonProcessingException e) {
            LOG.errorf(e, "Failed to serialize findings for %s — nothing was written", reviewId);
            return null;
        }
    }

    private void writeOpenOnly(Connection c, String reviewId, String encryptedOpen) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE review_status SET open_findings_json = ?, updated_at = now() WHERE review_id = ?")) {
            ps.setString(1, encryptedOpen);
            ps.setString(2, reviewId);
            ps.executeUpdate();
        }
    }

    private void writeOpenAndPosted(Connection c, String reviewId, String encryptedOpen, String encryptedPosted)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE review_status SET open_findings_json = ?, posted_findings_json = ?, "
                        + "updated_at = now() WHERE review_id = ?")) {
            ps.setString(1, encryptedOpen);
            ps.setString(2, encryptedPosted);
            ps.setString(3, reviewId);
            ps.executeUpdate();
        }
    }

    /** The rare counterpart to {@link #writeOpenOnly}: only reached when
     *  {@link #mergeColumnOrSkip} skipped {@code open_findings_json} (a decrypt/parse failure on
     *  it) but {@code posted_findings_json} merged fine. */
    private void writePostedOnly(Connection c, String reviewId, String encryptedPosted) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE review_status SET posted_findings_json = ?, updated_at = now() WHERE review_id = ?")) {
            ps.setString(1, encryptedPosted);
            ps.setString(2, reviewId);
            ps.executeUpdate();
        }
    }

    /** {@code open_findings_json}/{@code posted_findings_json}/{@code last_posted_commit} read
     *  together under one {@code SELECT ... FOR UPDATE} — the locked counterpart to
     *  {@link #openFindingsFor} for the mutating paths ({@link #recordOpenFindings},
     *  {@link #addConversationFinding}). Caller MUST be {@code @Transactional} and pass its own
     *  connection so the lock is held for the whole read-modify-write, not just this query; null
     *  when the review has no row yet (never throws for a missing row, same posture as every other
     *  read in this file). */
    private LockedRow lockRowForUpdate(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT open_findings_json, posted_findings_json, last_posted_commit "
                        + "FROM review_status WHERE review_id = ? FOR UPDATE")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new LockedRow(rs.getString("open_findings_json"),
                        rs.getString("posted_findings_json"), rs.getString("last_posted_commit"));
            }
        }
    }

    private record LockedRow(String openJson, String postedJson, String lastPostedCommit) {
    }

    /** The review's current carry-forward baseline, decrypted — empty (never throws) on a missing
     *  row, a decrypt failure, or a parse failure, same posture as {@link #priorRunFor}. Unlocked: a
     *  plain read for callers that just want to look. The mutating paths take their own locked read
     *  via {@link #lockRowForUpdate} instead, so a read here is never part of a read-modify-write. */
    public List<ReviewDetail.FindingView> openFindingsFor(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT open_findings_json FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return List.of();
                }
                return parseFindings(rs.getString("open_findings_json"), reviewId);
            }
        } catch (SQLException e) {
            LOG.warnf(e, "openFindingsFor read failed for %s", reviewId);
            return List.of();
        }
    }

    /**
     * One anchor ({@code path:line}) = one tracked concern. Two findings sharing an anchor collapse
     * onto the same SCM thread at posting time (the second's inline post folds into the first's
     * anchor claim, {@link #attachThreadRefs}); carrying both forward as separate baseline entries
     * makes the NEXT round's verdict matching ambiguous (one threadRef, two prior findings — see
     * {@link #matchVerdict}). Grouping here, before the baseline is written, guarantees every
     * baseline this method produces has unique anchors (and, after the thread join, unique
     * threadRefs) — the group keeps the FIRST entry's severity and origin, the first non-null
     * threadRef found in the group, and concatenates distinct messages with {@code "; also: "}.
     */
    private static List<ReviewDetail.FindingView> dedupeByAnchor(List<ReviewDetail.FindingView> entries) {
        Map<String, List<ReviewDetail.FindingView>> byAnchor = new java.util.LinkedHashMap<>();
        for (ReviewDetail.FindingView e : entries) {
            byAnchor.computeIfAbsent(e.loc(), k -> new ArrayList<>()).add(e);
        }
        List<ReviewDetail.FindingView> merged = new ArrayList<>();
        for (List<ReviewDetail.FindingView> group : byAnchor.values()) {
            merged.add(mergeFindingGroup(group));
        }
        return merged;
    }

    /**
     * Collapse one same-anchor group into a single {@link ReviewDetail.FindingView} — see
     * {@link #dedupeByAnchor} for the merge rules. Message merge is idempotent: merging the same
     * constituents (in any order, even if already merged) always yields the same result.
     *
     * <p>{@code origin} follows the same "first entry wins" rule as severity: a lone conversation
     * finding (no prior entry at its anchor) keeps its {@code "conversation"} origin, while a
     * conversation finding merged into an already-tracked, review-derived concern does not retag
     * that concern — it was already open and already tracked before the human commented on it.
     */
    private static ReviewDetail.FindingView mergeFindingGroup(List<ReviewDetail.FindingView> group) {
        ReviewDetail.FindingView first = group.getFirst();
        String threadRef = group.stream().map(ReviewDetail.FindingView::threadRef)
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        String msg = mergeMessages(group.stream().map(ReviewDetail.FindingView::msg).toList());
        return new ReviewDetail.FindingView(first.sev(), first.loc(), msg, threadRef, first.origin());
    }

    /**
     * A single {@code /finding} message is already capped at parse time
     * ({@link ConversationFindings#MAX_MESSAGE_LENGTH}), but repeated {@code /finding}s on the SAME
     * anchor accumulate distinct constituents here without limit — this is the defense in depth for
     * that growth, since the merged result is what {@link #dedupeByAnchor} stores back onto the
     * carried baseline command-carried on every later round.
     */
    static final int MAX_MERGED_MESSAGE_LENGTH = 20_000;

    /** Merge a list of message strings (some may contain "; also: "-joined segments) into a single
     *  message with deduplicated constituents, preserving first-seen order, capped at
     *  {@link #MAX_MERGED_MESSAGE_LENGTH}. Idempotent: re-merging the result with its own
     *  constituents yields the same string, including once capped -- splitting an already-truncated
     *  result on "; also: " reproduces exactly the constituents it kept. */
    private static String mergeMessages(List<String> messages) {
        java.util.LinkedHashSet<String> constituents = new java.util.LinkedHashSet<>();
        for (String msg : messages) {
            if (msg != null && !msg.isBlank()) {
                // Split on "; also: " to extract all constituent parts (including re-merged ones).
                for (String part : msg.split("; also: ", -1)) {
                    String trimmed = part.trim();
                    if (!trimmed.isBlank()) {
                        constituents.add(trimmed);
                    }
                }
            }
        }
        StringBuilder merged = new StringBuilder();
        for (String constituent : constituents) {
            if (merged.isEmpty()) {
                merged.append(constituent);
                continue;
            }
            String candidate = merged + "; also: " + constituent;
            if (candidate.length() > MAX_MERGED_MESSAGE_LENGTH) {
                break; // further constituents are dropped -- the bound matters more than completeness
            }
            merged.setLength(0);
            merged.append(candidate);
        }
        return merged.toString();
    }

    /**
     * Every prior finding this round's verdicts leave open: STILL_OPEN/UNCHANGED, or unmatched
     * (no corresponding verdict — treated as still open, safer than dropping it silently). A
     * MATCHED entry's loc comes from the VERDICT, not the prior finding — the verdict's path/line
     * is fresher (already remapped through any incremental-diff rename the worker followed, ADR-019
     * rename fix), while severity/message/threadRef/origin still come from the prior finding, which
     * the verdict does not carry. An unmatched prior finding keeps its own loc, as before.
     */
    private List<ReviewDetail.FindingView> stillOpenPriorFindings(List<FindingVerdict> verdicts,
                                                                   List<PriorFinding> priorFindings) {
        List<ReviewDetail.FindingView> carried = new ArrayList<>();
        for (PriorFinding pf : priorFindings) {
            Optional<FindingVerdict> matched = matchVerdict(pf, verdicts);
            FindingVerdict.Status status = matched.map(FindingVerdict::status).orElse(null);
            if (status == null || status == FindingVerdict.Status.STILL_OPEN
                    || status == FindingVerdict.Status.UNCHANGED) {
                String loc = matched.map(v -> v.path() + ":" + v.line()).orElse(pf.path() + ":" + pf.line());
                carried.add(new ReviewDetail.FindingView(severitySlug(pf.severity()),
                        loc, pf.message(), pf.threadRef(), pf.origin()));
            }
        }
        return carried;
    }

    /** Which of this round's verdicts judges the given prior finding — matched by threadRef when
     *  both are non-null, else by path+line (reverse direction of {@link #matchPriorFinding}). */
    private Optional<FindingVerdict> matchVerdict(PriorFinding pf, List<FindingVerdict> verdicts) {
        return verdicts.stream()
                .filter(v -> pf.threadRef() != null && pf.threadRef().equals(v.threadRef()))
                .findFirst()
                .or(() -> verdicts.stream()
                        .filter(v -> v.path().equals(pf.path()) && v.line() == pf.line())
                        .findFirst());
    }

    /**
     * Conversation findings ({@link #addConversationFinding}) — from the CURRENT
     * {@code open_findings_json}, already read once by the caller's locked row — that this round's
     * verdicts never judged: the case a {@code /finding} filed between a round's {@code PriorRun}
     * snapshot (taken when its command was dispatched) and that round's completion produces.
     * {@link #recordOpenFindings} REPLACES {@code open_findings_json} wholesale from {@code result}
     * and {@code priorFindings} alone; a finding the command never carried is in neither, so without
     * this it would be silently destroyed rather than merely delayed a round.
     *
     * <p>A conversation finding the command DID carry (filed before the snapshot was taken) is
     * already a {@link PriorFinding} by then and is ALSO carried by {@link #stillOpenPriorFindings}
     * when unmatched — matched here the same way that method matches one, by threadRef, else by loc,
     * but that overlap is not filtered out here; it is a harmless duplicate at dedupe time
     * ({@link #dedupeByAnchor} collapses it to one row) — harmless because both copies now carry the
     * same origin ({@link PriorFinding#origin()} on one, the CURRENT open_findings_json row unchanged
     * on the other), so it no longer matters which duplicate the merge keeps.
     */
    private List<ReviewDetail.FindingView> unmatchedConversationFindings(
            List<ReviewDetail.FindingView> currentOpen, List<FindingVerdict> verdicts) {
        List<ReviewDetail.FindingView> preserved = new ArrayList<>();
        for (ReviewDetail.FindingView f : currentOpen) {
            if (CONVERSATION_ORIGIN.equals(f.origin()) && verdicts.stream().noneMatch(v ->
                    (f.threadRef() != null && f.threadRef().equals(v.threadRef()))
                            || (v.path() + ":" + v.line()).equals(f.loc()))) {
                preserved.add(f);
            }
        }
        return preserved;
    }

    /**
     * Archive a review: it leaves the live list but nothing is destroyed — not the timeline, not the
     * event stream, not the worker's claims or context blob, and above all not the charge ledger.
     * Deleting the ledger was how real paid usage disappeared with a row removed for being clutter.
     *
     * <p>Sends a change notice: the row leaves the live list, and an open list reads its page again.
     */
    public ArchiveOutcome archiveReview(String workspace, String slug, long pr) {
        String reviewId = ReviewIds.reviewId(new RepoRef(workspace, slug), pr);
        ArchiveOutcome outcome = archiveRow(reviewId);
        if (outcome == ArchiveOutcome.ARCHIVED) {
            notices.changed(reviewId);
        }
        return outcome;
    }

    /**
     * The archiving transaction itself.
     *
     * <p>Clears {@code retry_at} because {@link #claimDueRetries} sweeps every five seconds and would
     * otherwise resurrect the review minutes later, and {@code answering} so an archived review does
     * not display a responding pill forever.
     *
     * <p>Refuses while running: {@code ResultSaga.ifCurrentRun} guards on commit alone, so an in-flight
     * worker's results would still write status, findings and charges to a row that is supposed to be
     * frozen — and those late charges would carry a NULL archived_at into a future purge, becoming
     * exactly the orphan the column exists to prevent. A review waiting for its checks (V121) is in flight too: its
     * wait would be dropped, and an unarchived row would show "Waiting for checks" with nothing to move it.
     */
    private ArchiveOutcome archiveRow(String reviewId) {
        String sql = """
                UPDATE review_status
                   SET archived_at = now(), retry_at = NULL, answering = false, updated_at = now()
                 WHERE review_id = ? AND archived_at IS NULL AND lower(status) NOT IN ('reviewing', 'waiting_for_checks')
                """;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, reviewId);
                ArchiveOutcome outcome = ps.executeUpdate() > 0
                        ? ArchiveOutcome.ARCHIVED : whyNotArchived(c, reviewId);
                c.commit();
                return outcome;
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                // The connection goes back to a pool — leaving it in manual-commit mode would hand the
                // next borrower a transaction it never opened.
                c.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to archive " + reviewId, e);
        }
    }

    /** Which of the three non-archiving cases applies, read inside the archiving transaction. */
    private ArchiveOutcome whyNotArchived(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT archived_at FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return ArchiveOutcome.NOT_FOUND;
                }
                // The row exists and the UPDATE skipped it, so exactly one of the two remaining
                // predicates rejected it: it is already archived, or it is still running.
                return rs.getTimestamp("archived_at") != null
                        ? ArchiveOutcome.ALREADY_ARCHIVED
                        : ArchiveOutcome.STILL_RUNNING;
            }
        }
    }

    /** Undo an archive. One statement, because archiving stamped nothing else. */
    public boolean unarchiveReview(String workspace, String slug, long pr) {
        String reviewId = ReviewIds.reviewId(new RepoRef(workspace, slug), pr);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     UPDATE review_status SET archived_at = NULL, updated_at = now()
                      WHERE review_id = ? AND archived_at IS NOT NULL
                     """)) {
            ps.setString(1, reviewId);
            boolean restored = ps.executeUpdate() > 0;
            if (restored) {
                broadcast(reviewId);
            }
            return restored;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to unarchive " + reviewId, e);
        }
    }

    /**
     * Whether this PR has a registered review at all — a row in {@code review_status}.
     *
     * <p>Asked by paths that would otherwise write a finding, a note or a status into nothing: the
     * read-model writers degrade to a WARN on a missing row (the right posture for a projector racing
     * a registration), which leaves a caller unable to tell "written" from "dropped".
     *
     * <p>Deliberately its own query rather than {@code commitOf(...).isPresent()}. Those accessors
     * answer {@code Optional.empty()} both for a missing row AND for a NULL column, so a caller using
     * one to mean "registered" is right only for as long as every registration keeps writing that
     * column.
     *
     * <p>Also deliberately NOT fail-open like {@link #archived}: there the fallback is what the code
     * did before archival existed, and failing closed would silence a live review. Here a read fault
     * has no safe answer, so it propagates — the caller's message dead-letters with the aggregate
     * untouched, and a replay files the finding for real.
     */
    public boolean registered(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT 1 FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read registration state for " + reviewId, e);
        }
    }

    /**
     * Whether this review has been archived — the gate every resurrection path consults.
     *
     * <p>Reads almost identically to {@link #registered} above and fails the OPPOSITE way, so the
     * two are worth reading together: a fault here answers "live" and lets the event through, while
     * a fault there propagates. See the catch below, and {@code registered}'s javadoc, for why each
     * posture is the safe one for its own question.
     */
    public boolean archived(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT 1 FROM review_status WHERE review_id = ? AND archived_at IS NOT NULL")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            // Fail OPEN: failing closed would silently retire a live review on a transient read fault
            // and stop every reply on it. Proceed as the code did before archival existed.
            LOG.errorf(e, "Could not read archival state for %s — treating as live", reviewId);
            return false;
        }
    }

    /**
     * Release the archived-notice claim so a later re-archive notifies again.
     *
     * <p>Targeted rather than {@link #clearWorkerIdempotency}, which would also drop the cached LLM
     * result and make the next event pay for the model a second time. Three binds, so it does not go
     * through {@link #deleteBy} — that helper exists for the single-id deletes.
     */
    public void releaseArchivedNoticeClaim(String reviewId) {
        try (Connection c = dataSource.getConnection()) {
            if (!tableExists(c, "worker.comment_idempotency")) {
                return;
            }
            try (PreparedStatement ps = c.prepareStatement("""
                    DELETE FROM worker.comment_idempotency
                     WHERE review_id = ? AND commit = ? AND anchor_key = ?
                    """)) {
                ps.setString(1, reviewId);
                ps.setString(2, ArchivedNotice.SLOT);
                ps.setString(3, ArchivedNotice.KEY);
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            // Never fatal to the unarchive it follows: the review is already restored, and the worst
            // case is a re-archive that stays quiet rather than one that resurrects anything.
            LOG.errorf(e, "Could not release the archived-notice claim for %s", reviewId);
        }
    }

    private int deleteBy(Connection c, String sql, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, reviewId);
            return ps.executeUpdate();
        }
    }

    /** Whether a (schema-qualified) relation exists — {@code to_regclass} yields NULL if not. */
    private boolean tableExists(Connection c, String qualifiedName) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT to_regclass(?)")) {
            ps.setString(1, qualifiedName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getString(1) != null;
            }
        }
    }

    /**
     * Delete the worker-owned per-review state (separate service, {@code worker} schema): its idempotency claims
     * (cached LLM result + posted-comment slots) AND its assembled-context blobs. Each guarded independently because
     * the worker schema — or a given table within it — may be absent (worker never started / migrated). Used by
     * {@link #clearWorkerIdempotency} (re-run), which must leave no worker orphans behind; archiving does NOT call it.
     * Kept: a skipped run's ci-failed receipts, keyed by run round, so a replayed old command never labels over a
     * re-run's verdict (PR #458). The context blob is deleted by {@code review_id}, so it catches every blob a review
     * owns, including ones superseded across re-runs — content and reference vanish together (no orphaned blob).
     */
    private void deleteWorkerClaims(Connection c, String reviewId) throws SQLException {
        if (tableExists(c, "worker.comment_idempotency")) {
            deleteBy(c, "DELETE FROM worker.comment_idempotency WHERE review_id = ? AND NOT starts_with(anchor_key, '"
                    + dev.codespire.contract.command.ActionCommand.LabelChecksFailed.RECEIPT_PREFIX + "')", reviewId);
        }
        if (tableExists(c, "worker.context_blob")) {
            deleteBy(c, "DELETE FROM worker.context_blob WHERE review_id = ?", reviewId);
        }
    }

    /**
     * Clear ONLY the worker's cached result + comment claims, keeping the orchestrator review intact.
     * Used by a manual re-run so the worker actually re-runs the LLM (instead of re-emitting the stored
     * result) and posts fresh comments.
     */
    public void clearWorkerIdempotency(String reviewId) {
        try (Connection c = dataSource.getConnection()) {
            deleteWorkerClaims(c, reviewId);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to clear worker idempotency for " + reviewId, e);
        }
    }

    /** The diff a review measured: its approximate size and whether it was cut (review quality increment 6c). */
    public record DiffSize(long bytes, boolean truncated) {
    }

    /** The diff a review measured at {@code commit} (review quality increment 6c): its size and whether it was cut. */
    public void setDiffSize(String reviewId, String commit, long bytes, boolean truncated) {
        update("UPDATE review_status SET diff_commit = ?, diff_bytes = ?, diff_truncated = ? WHERE review_id = ?", ps -> {
            ps.setString(1, commit);
            ps.setLong(2, bytes);
            ps.setBoolean(3, truncated);
            ps.setString(4, reviewId);
        });
    }

    /** The diff size measured at {@code commit}; empty when none was, or it was for another commit. */
    public Optional<DiffSize> diffSizeOf(String reviewId, String commit) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT diff_bytes, diff_truncated FROM review_status WHERE review_id = ? AND diff_commit = ?")) {
            ps.setString(1, reviewId);
            ps.setString(2, commit);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                long bytes = rs.getLong(1);
                return rs.wasNull() ? Optional.empty() : Optional.of(
                        new DiffSize(bytes, rs.getBoolean(2)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the diff size for " + reviewId, e);
        }
    }

    /** The commit the review last ran against (its stored head SHA), or empty if the review is gone. */
    public Optional<String> commitOf(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT commit_sha FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the commit for " + reviewId, e);
        }
    }

    /**
     * The review's posted summary comment id ({@code last_summary_comment_id}, V19) — the
     * conversation "thread" a top-level (non-inline) reply is routed to, since a plain PR comment
     * has no SCM thread of its own. Empty when the review is gone, or has never had a summary
     * posted (null/blank column).
     */
    public Optional<String> summaryRefOf(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT last_summary_comment_id FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                String value = rs.getString(1);
                return (value == null || value.isBlank()) ? Optional.empty() : Optional.of(value);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the summary ref for " + reviewId, e);
        }
    }

    /**
     * The SCM type the review was registered under (its {@code provider_type}), used
     * to disambiguate provider resolution when a workspace name is registered on more
     * than one SCM. Empty if the review is gone or predates the stored type.
     */
    public Optional<String> providerTypeOf(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT provider_type FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the provider type for " + reviewId, e);
        }
    }

    /**
     * Reset the row to an in-progress state for a manual re-run of {@code round}, clearing any prior terminal error;
     * once per round, never over a header this or a later round wrote (V121).
     *
     * <p>Deliberately does NOT touch {@code attempt}, which is NOT the run identity a charge is keyed under: only the
     * ADR-016 auto-retry paths ({@link #retryPipeline}, {@link #scheduleRetry}) write it, and they keep the worker's
     * claims, so one paid call dispatched more than once must COLLAPSE its charges. A re-run clears the claims, so its
     * charges must SEPARATE; the run number comes from {@link dev.codespire.orchestrator.llm.ReviewRuns} instead.
     */
    public void markRerunStarted(String reviewId, int round) {
        // A fresh run_token, so the worker's look-first does not take the earlier run's review (spire-test PR 55).
        update("""
                UPDATE review_status SET status = 'reviewing', stage = ?, error_detail = NULL,
                       note = 'Re-run requested.', run_token = %s, run_round = ?, updated_at = now()
                WHERE review_id = ? AND COALESCE(run_round, 0) < ?
                """.formatted(NEW_RUN_TOKEN), ps -> {
            ps.setInt(1, STAGE_DIFF);
            ps.setInt(2, round);
            ps.setString(3, reviewId);
            ps.setInt(4, round);
        });
        broadcast(reviewId);
    }

    private static final int REFRESH = -1; // upsertHeader's claimRound: a refresh
    private static final int NO_ROUND = 0; // a header with no run (observe-only)
    /**
     * A run's header is initialised once per round (V121): it writes only while the row holds an earlier round, checked
     * on the locked row itself, so neither a later round's header nor this round's, already set by the sweep's readying
     * and then perhaps skipped, is ever replaced. Other tables are not read: their snapshot could be stale here.
     */
    private static final String ONCE_PER_ROUND = "WHERE COALESCE(review_status.run_round, 0) < EXCLUDED.run_round";
    /** SQL for a fresh, opaque run token; a retry ({@link #retryPipeline}) and a refresh never write one. */
    private static final String NEW_RUN_TOKEN = "md5(random()::text || clock_timestamp()::text)";

    /**
     * The token of the row's current run, for {@code PostComments.runToken}: a claimed run and a re-run
     * start one, a retry continues one. Empty for a row written before V89 that has not run since.
     */
    public Optional<String> runTokenOf(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT run_token FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString("run_token")) : Optional.empty();
            }
        } catch (SQLException e) {
            LOG.warnf(e, "runTokenOf read failed for %s", reviewId);
            return Optional.empty();
        }
    }

    /** Append one line to the review's scoped event stream, in order (seq and its retry: {@link EventLines}). */
    public void appendEvent(String reviewId, String lane, String type, String detail) {
        appendEvent(reviewId, lane, type, detail, null);
    }

    /** As above, tagging the row with the SCM {@code threadRef} it belongs to (null for
     *  non-conversation events) so the detail projection can group turns by thread. */
    public void appendEvent(String reviewId, String lane, String type, String detail, String threadRef) {
        appendEvent(new EventLine(reviewId, lane, type, detail, threadRef, null));
    }

    /** Every append ends here, so a test fake that overrides this one sees them all. */
    public void appendEvent(EventLine line) {
        String reviewId = line.reviewId();
        for (int attempt = 1; attempt <= EventLines.SEQ_RETRY_LIMIT; attempt++) {
            try (Connection c = dataSource.getConnection()) {
                EventLines.insert(c, line);
                return;
            } catch (SQLException e) {
                if (!EventLines.UNIQUE_VIOLATION.equals(e.getSQLState()) || attempt == EventLines.SEQ_RETRY_LIMIT) {
                    throw new IllegalStateException("review_event write failed for " + reviewId, e);
                }
                // lost the seq race to a concurrent consumer — recompute MAX and retry
            }
        }
    }

    // ---- reads (REST + WS) -------------------------------------------------

    /**
     * Repositories this deployment has reviewed at least once, as {@code workspace/slug} —
     * {@link dev.codespire.orchestrator.prompt.PromptScope}'s own format. Backs the prompt-overrides
     * scope picker: a repo nobody has reviewed is also one there is nothing to preview a template
     * against, and reading review rows we already own keeps the prompts feature from reaching across
     * to the gateway's webhook_repo table for a settings dropdown.
     */
    public List<String> knownRepoScopes() {
        List<String> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT DISTINCT workspace || '/' || slug FROM review_status ORDER BY 1");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        } catch (SQLException e) {
            LOG.warnf(e, "knownRepoScopes read failed");
            return List.of();
        }
        return out;
    }

    /**
     * One page of the reviews list, with counts over every review in scope. Archived reviews are in scope only when
     * the query asks for them: the default view is live work, and an archived review is retired.
     */
    public ReviewPage listPage(ReviewListQuery query) {
        return new ReviewListPages(dataSource).read(query, this::summariesOf);
    }

    /** The summaries of these reviews, in the order given; an id with no review is left out. */
    List<ReviewSummary> summariesOf(List<String> reviewIds) {
        if (reviewIds.isEmpty()) {
            return List.of();
        }
        Map<String, UntypedSummary> found = new HashMap<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ReviewSummarySql.SELECT + " WHERE rs.review_id = ANY(?)")) {
            ps.setArray(1, c.createArrayOf("text", reviewIds.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UntypedSummary row = untypedSummary(rs);
                    found.put(row.row().id(), row);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read review summaries", e);
        }
        return typed(reviewIds.stream().filter(found::containsKey).map(found::get).toList());
    }

    /** One review's list row, as a page would show it. */
    Optional<ReviewSummary> summaryOf(String reviewId) {
        return summariesOf(List.of(reviewId)).stream().findFirst();
    }

    private List<ReviewSummary> typed(List<UntypedSummary> rows) {
        VendorBadges badges = new VendorBadges(catalog);
        List<ReviewSummary> out = new ArrayList<>();
        for (UntypedSummary row : rows) {
            out.add(row.row().toSummary(row.ledger().typedBy(badges), openCounts(row.row()), row));
        }
        return out;
    }

    /** A list row read before its vendor badge is resolved. */
    private record UntypedSummary(ReviewRow row, LedgerSummary ledger, CheckCounts checks, boolean waitsOnConflict) {
    }

    /**
     * <b>The findings card is a UNION of two columns, not one.</b> {@code findings_json} is what one
     * model call produced; a finding a human filed with {@code /finding} never came from a model call
     * and is written to {@code open_findings_json} alone ({@link #addConversationFinding}). Reading
     * only the first column is what once made a filed finding invisible on the dashboard in every
     * round — present in the baseline, in the exclusion list and in the next round's reconciliation,
     * but nowhere a person could see it. So {@link #unionConversationFindings} adds the
     * conversation-origin entries of the second column that nothing on the page already accounts for.
     *
     * <p>A union rather than a repoint, in both directions: {@code findings_json} keeps its meaning as
     * one run's truthful outcome (the card's "+ N more" math and {@link #blockerCount} depend on it),
     * and {@code open_findings_json} keeps its meaning as the NEXT round's baseline, which also holds
     * carried prior findings that this card must not re-list as though this run raised them.
     *
     * <p>Reconciliation is read BEFORE the union, not after, because the union defers to it — see
     * {@link #alreadyTracked}. A filed finding shows as a fresh entry the round it is filed and as its
     * own verdict every round after, never as both.
     */
    public Optional<ReviewDetail> loadDetail(String workspace, String slug, long pr) {
        String reviewId = ReviewIds.reviewId(new RepoRef(workspace, slug), pr);
        try (Connection c = dataSource.getConnection()) {
            ReviewRow row = loadRow(c, reviewId);
            if (row == null) {
                return Optional.empty();
            }
            ThreadIndex threadIndex = buildThreadIndex(loadThreadRows(c, reviewId));
            List<ReviewDetail.ReconciliationView> reconciliation =
                    parseReconciliation(row.reconciliationJson, row.id, threadIndex.resolvedRefs());
            FindingsWithThreads attached = unionConversationFindings(
                    attachThreadRefs(parseFindings(row.findingsJson, row.id), threadIndex), row, reconciliation);
            Function<String, String> classifier = threadClassifier(attached.findingRefs(), threadIndex.summaryRefs());

            return Optional.of(toDetail(row, new DetailParts(
                    loadEvents(c, reviewId, row.createdAt, classifier, threadIndex.locByThread()),
                    new ChargeDetail(chargeLines(reviewId), costOf(reviewId).unpricedCalls()),
                    attached.findings(), reconciliation, OpenFindingCounts.ruleOf(c, reviewId), ConflictWait.of(c, reviewId))));
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load review " + reviewId, e);
        }
    }

    /** loc "path:line" -> threadRef (first wins on a same-line collision), which threadRefs belong
     *  to a summary comment, and which threadRefs are resolved on the SCM side — all derived once
     *  per {@link #loadDetail} / {@link #priorRunFor} call. */
    private record ThreadIndex(Map<String, String> threadByLoc, Set<String> summaryRefs,
                               Set<String> resolvedRefs, Map<String, String> locByThread) {}

    private ThreadIndex buildThreadIndex(List<ThreadRow> threadRows) {
        Map<String, String> threadByLoc = new HashMap<>();
        Set<String> summaryRefs = new HashSet<>();
        Set<String> resolvedRefs = new HashSet<>();
        // Every located thread, findings included — this direction answers "where is THIS thread",
        // which has one answer per thread, so unlike threadByLoc there is no contest to resolve.
        Map<String, String> locByThread = new HashMap<>();
        for (ThreadRow t : threadRows) {
            if (t.path() != null && t.line() != null) {
                locByThread.put(t.threadRef(), t.path() + ":" + t.line());
            }
            if (t.isSummary()) {
                summaryRefs.add(t.threadRef());
            }
            if (t.resolved()) {
                resolvedRefs.add(t.threadRef());
            }
            // is_finding, not merely "has a location" (V27): a human can start a thread ON a flagged
            // line, and since this index is last-wins by seq that newer thread would win — then
            // toPriorFindings would hand a verdict the HUMAN's thread to reply into and resolve.
            if (t.isFinding() && t.path() != null && t.line() != null) {
                // A finding re-posted at the same loc across re-review rounds (e.g. a rename made the
                // exclusion miss it) leaves several review_thread rows for one anchor. The LAST row
                // wins, and rows arrive in insertion order (seq), so a verdict targets the CURRENT
                // finding's thread rather than a stale, already-resolved older one (the "outdated
                // instead of resolved" bug). Recency comes from our own write order — never from
                // comparing thread refs, whose form is the provider's business.
                threadByLoc.put(t.path() + ":" + t.line(), t.threadRef());
            }
        }
        return new ThreadIndex(threadByLoc, summaryRefs, resolvedRefs, locByThread);
    }

    /** Findings with their owned threadRefs attached, plus the set of threadRefs a CURRENT finding
     *  claims (drives the timeline's "finding" classification). */
    private record FindingsWithThreads(List<ReviewDetail.FindingView> findings, Set<String> findingRefs) {}

    /** Attach each finding's thread. Only the FIRST finding at a given loc claims the thread — two
     *  issues on the same line must not nest the same conversation under both. */
    private FindingsWithThreads attachThreadRefs(List<ReviewDetail.FindingView> raw, ThreadIndex threadIndex) {
        List<ReviewDetail.FindingView> findings = new ArrayList<>();
        Set<String> findingRefs = new HashSet<>();
        Set<String> claimedRefs = new HashSet<>();
        for (ReviewDetail.FindingView f : raw) {
            String ref = threadIndex.threadByLoc().get(f.loc());
            if (ref != null && claimedRefs.add(ref)) {
                findingRefs.add(ref);
                findings.add(new ReviewDetail.FindingView(f.sev(), f.loc(), f.msg(), ref, f.origin()));
            } else {
                findings.add(new ReviewDetail.FindingView(f.sev(), f.loc(), f.msg(), null, f.origin()));
            }
        }
        return new FindingsWithThreads(findings, findingRefs);
    }

    /**
     * The second half of the card (see {@link #loadDetail}): the conversation-origin entries of
     * {@code open_findings_json} that nothing else on the page already accounts for.
     *
     * <p>These entries keep their STORED {@code threadRef} instead of taking one from the thread
     * index, unlike {@link #attachThreadRefs}. A {@code /finding} lives in a thread a HUMAN started,
     * which is recorded with a location but deliberately without {@code is_finding} (V27), so the
     * index has no entry for its anchor and a lookup would null the very ref that hooks the row to
     * its conversation. The index's claim rule still applies: a ref another row already owns is not
     * taken twice, so one thread can never nest under two rows.
     */
    private FindingsWithThreads unionConversationFindings(FindingsWithThreads attached, ReviewRow row,
                                                          List<ReviewDetail.ReconciliationView> reconciliation) {
        Set<String> tracked = alreadyTracked(attached.findings(), reconciliation);
        List<ReviewDetail.FindingView> untracked = untrackedConversationFindings(row, tracked);
        if (untracked.isEmpty()) {
            return attached;
        }
        List<ReviewDetail.FindingView> findings = new ArrayList<>(attached.findings());
        Set<String> findingRefs = new HashSet<>(attached.findingRefs());
        for (ReviewDetail.FindingView f : untracked) {
            String ref = f.threadRef() != null && findingRefs.add(f.threadRef()) ? f.threadRef() : null;
            findings.add(new ReviewDetail.FindingView(f.sev(), f.loc(), f.msg(), ref, f.origin()));
        }
        return new FindingsWithThreads(findings, findingRefs);
    }

    /**
     * The conversation-origin entries of the carry-forward baseline: the half of the findings card
     * {@code findings_json} structurally cannot hold, since its one writer ({@link #recordOutcome})
     * serializes a finding the model produced and nothing else.
     *
     * <p>Everything ELSE in that column is deliberately left out. It is the next round's baseline and
     * also carries prior findings that are still open; those belong to the reconciliation card, which
     * says what happened to them. Re-listing them here would make the findings card claim this run
     * raised them and would count them a second time beside their own verdict.
     */
    private List<ReviewDetail.FindingView> conversationFindings(ReviewRow row) {
        return parseFindings(row.openFindingsJson(), row.id()).stream()
                .filter(f -> CONVERSATION_ORIGIN.equals(f.origin()))
                .toList();
    }

    /**
     * The anchors and threads the page already accounts for, in {@link #keyOf}'s {@code l:}/{@code t:}
     * form: this run's own findings, plus every verdict that leaves its finding OPEN.
     *
     * <p>Deferring to an open verdict is what keeps a filed finding on exactly one row for the whole
     * life of the PR. It is a fresh entry the round it is filed and a reconciliation verdict every
     * round after, and the verdict row is the richer of the two — it says "still open" and carries the
     * model's note, where the baseline copy would render as though this run had just raised it. That
     * is also why {@link ReviewDetail.ReconciliationView} carries {@code origin}: the badge has to
     * travel to the row that wins, not to the one that yields.
     *
     * <p>A CLOSED verdict deliberately claims nothing. Its anchor is vacated, and a human filing a
     * fresh {@code /finding} on that same line is raising a new concern that must not be swallowed by
     * the resolved row still sitting in the history.
     */
    private static Set<String> alreadyTracked(List<ReviewDetail.FindingView> findings,
                                              List<ReviewDetail.ReconciliationView> reconciliation) {
        Set<String> tracked = new HashSet<>();
        findings.forEach(f -> tracked.add("l:" + f.loc()));
        for (ReviewDetail.ReconciliationView r : reconciliation) {
            if (!isOpenVerdict(r.status())) {
                continue;
            }
            tracked.add("l:" + r.loc());
            if (r.threadRef() != null) {
                tracked.add("t:" + r.threadRef());
            }
        }
        return tracked;
    }

    /**
     * The conversation findings {@code tracked} does not already account for, matched by anchor OR by
     * thread — the exact set both {@link #loadDetail}'s card and {@link #openCounts} add, so the two
     * can never disagree on what is open. MUTATES {@code tracked}, so two baseline entries sharing an
     * anchor collapse here the same way {@link #dedupeByAnchor} collapses them on the write side.
     *
     * <p>Anchor OR thread, not one of the two: an open verdict's anchor is the FRESHER of the pair
     * (already remapped through any rename the worker followed) while the baseline entry still carries
     * the thread it was filed in, so either alone leaves a gap the other closes.
     *
     * <p>It claims only the ANCHOR of what it takes, never the thread — a person can file several
     * findings from one discussion, at different lines, and they share that thread's ref. Anchor is
     * the identity here, exactly as it is for {@link #dedupeByAnchor} on the write side; claiming the
     * thread would make the second of two filed findings disappear.
     */
    private List<ReviewDetail.FindingView> untrackedConversationFindings(ReviewRow row, Set<String> tracked) {
        List<ReviewDetail.FindingView> untracked = new ArrayList<>();
        for (ReviewDetail.FindingView f : conversationFindings(row)) {
            if (tracked.contains("l:" + f.loc())
                    || (f.threadRef() != null && tracked.contains("t:" + f.threadRef()))) {
                continue;
            }
            tracked.add("l:" + f.loc());
            untracked.add(f);
        }
        return untracked;
    }

    /** A verdict that leaves its finding open rather than closing it out — the shared test behind the
     *  open counts, {@link #openFindingLocs} and {@link #alreadyTracked}. */
    private static boolean isOpenVerdict(String status) {
        return "still open".equals(status) || "unchanged".equals(status);
    }

    /** Classify a timeline turn's thread as the finding it nests under, the summary comment, or a
     *  bare mention/reply — null passes through untouched (non-conversation events). */
    private Function<String, String> threadClassifier(Set<String> findingRefs, Set<String> summaryRefs) {
        return threadRef -> {
            if (threadRef == null) {
                return null;
            }
            if (findingRefs.contains(threadRef)) {
                return "finding";
            }
            return summaryRefs.contains(threadRef) ? "summary" : "mention";
        };
    }

    /** Every charge line recorded for a review, oldest first — the cost card's raw material. */
    public List<ReviewDetail.ChargeLineView> chargeLines(String reviewId) {
        List<ReviewDetail.ChargeLineView> out = new ArrayList<>();
        // rate_millicents_per_million is deliberately NOT selected: this view is served to viewers and a
        // rate is admin-only configuration (see ChargeLineView). Leaving it out of the QUERY, not just
        // out of the record, keeps the omission from being undone by an autocompleted constructor arg.
        String sql = """
                SELECT call_ref, kind, model, token_type, tokens,
                       cost_millicents, pricing_mode, priced_at, paid_by, list_cost_millicents
                  FROM llm_charge WHERE subject_kind = 'REVIEW' AND subject_id = ? AND archived_at IS NULL
                 ORDER BY priced_at, token_type
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    // cost is NULLABLE — read via getObject(..., Long.class) so NULL stays NULL.
                    // getLong would coerce "unpriced" back into 0, which is the bug this branch removes.
                    Long cost = rs.getObject("cost_millicents", Long.class);
                    out.add(new ReviewDetail.ChargeLineView(rs.getString("call_ref"), rs.getString("kind"),
                            rs.getString("model"), rs.getString("token_type"), rs.getInt("tokens"), cost,
                            rs.getString("pricing_mode"), rs.getTimestamp("priced_at").toInstant().toString(),
                            rs.getString("paid_by") != null, rs.getObject("list_cost_millicents", Long.class)));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load charge lines for " + reviewId, e);
        }
        return out;
    }

    /**
     * Append one LLM call's charge lines, in ONE transaction. Idempotent: {@code ON CONFLICT DO NOTHING}
     * against the ledger's {@code UNIQUE (call_ref, token_type)}, so a redelivered result event cannot
     * charge the same call twice.
     *
     * <p>Atomic per CALL rather than per line, which is the grain that matters even though the ledger's
     * grain is the line. Written line by line in autocommit, a failure partway through committed a
     * PARTIAL call — and nothing can flag that, because the missing lines simply do not exist: the
     * unpriced-call count stays silent and the review renders a confidently understated total, which is
     * the one thing this ledger exists to prevent. It also gave each line of one call its own
     * {@code priced_at}, since {@code now()} is the TRANSACTION timestamp; sharing one transaction makes
     * a call's lines share it, so the UI's grouping by {@code call_ref} is a statement about identity
     * rather than a workaround for drift.
     */
    public void recordCharges(ChargeCall call) {
        if (call.lines().isEmpty()) {
            return; // nothing to write, so nothing to broadcast either
        }
        String sql = """
                INSERT INTO llm_charge (id, subject_id, subject_kind, capability, call_ref, kind, model,
                        pricing_mode, token_type, tokens, rate_millicents_per_million, cost_millicents,
                        credential_ref, paid_by, list_cost_millicents)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (call_ref, token_type) DO NOTHING
                """;
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (ChargeLine line : call.lines()) {
                    bindChargeLine(ps, call, line);
                    ps.addBatch();
                }
                ps.executeBatch();
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to record charges for call " + call.callRef(), e);
        }
        if (call.subjectKind() == ChargeSubject.REVIEW) {
            // Review broadcast also refreshes the panel. RunCharges pushes its own factory row
            // after this writer returns: the saga's earlier outcome push precedes the charge.
            broadcast(call.subjectId());
        } else {
            // A run's charge also moves panel rows: the spend cap reads this
            // table with NO subject filter, and RUN_SPEND_UNPRICED reads these very rows. Returning
            // here left the charges that can trip the cap as the only ones that never pushed it —
            // silent for the ten seconds until the scheduled sweep, on the panel whose whole contract
            // is that it reflects what is true right now.
            attention.refresh();
        }
    }

    private static void bindChargeLine(PreparedStatement ps, ChargeCall call, ChargeLine line)
            throws SQLException {
        ps.setObject(1, java.util.UUID.randomUUID());
        ps.setString(2, call.subjectId());
        // Named rather than left to the column default. A default is a migration artefact for rows
        // that already exist; a WRITER that relies on one mislabels every row it inserts the day
        // the default changes, and a charge with the wrong subject kind is money attributed to the
        // wrong thing.
        // Bound FROM THE CALL, not from a literal. The note above is right, and the literal that
        // stood here had the same failure one level up: it was correct while a review was the only
        // subject, and it silently mislabelled every run's spend as a review's the moment a second
        // subject existed -- money attributed to the wrong thing, landing on some unrelated pull
        // request's cost card, with the deployment total still adding up.
        ps.setString(3, call.subjectKind().name());
        // Likewise named. The column was added NOT NULL DEFAULT 'REVIEW' so existing rows had a
        // value, and omitting it from the INSERT let every run inherit that default -- the same
        // mislabelling by a quieter route. V42 records that a row's capability cannot be inferred
        // afterwards, so the wrong one is permanent.
        ps.setString(4, call.capability().name());
        ps.setString(5, call.callRef());
        ps.setString(6, call.kind().name());
        ps.setString(7, call.model());
        ps.setString(8, line.mode().name());
        ps.setString(9, line.tokenType().name());
        ps.setInt(10, line.tokens());
        setNullableLong(ps, 11, line.rateMillicentsPerMillion());
        setNullableLong(ps, 12, line.costMillicents());
        // Named rather than left to the column default, for the reason `capability` had to be:
        // a column omitted from the INSERT takes its default silently, and a NULL here is
        // indistinguishable from a run whose key nobody recorded. Null IS the right value for a
        // review call or a run from before the pool paid for it -- both genuinely have no pool
        // member -- so the column stays nullable and the caller supplies the fact.
        ps.setString(13, call.credentialRef());
        ps.setString(14, line.paidBy());
        setNullableLong(ps, 15, line.listCostMillicents());
    }

    /**
     * Bind a nullable money column. NULL must stay NULL: a rate or cost written as 0 because the value
     * was absent is the exact conflation this ledger exists to remove, and {@code setLong} on an
     * unboxed null would either throw or silently write zero depending on the call site.
     */
    private static void setNullableLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    /**
     * A review's cost.
     *
     * @param knownCostMillicents the sum of lines that COULD be priced. Deliberately not the whole
     *                            picture on its own — see {@code unpricedCalls}.
     * @param unpricedCalls       how many distinct calls have at least one unpriced line, so the UI can
     *                            say the total is partial instead of presenting it as complete
     * @param lastModel           the model on the most recent charge line, for the badge that used to
     *                            read review_status.model
     */
    public record CostSummary(long knownCostMillicents, int unpricedCalls, String lastModel) {
    }

    /**
     * A review's cost, derived from the ledger — see {@link CostSummary}.
     *
     * <p>Like every other {@code llm_charge} read, it excludes purged charges. That is not a
     * restriction on which review may see its own money: {@code archived_at} is stamped on a charge
     * only by a purge, in the transaction that hard-deletes the review row, so an archived review's
     * lines are never stamped and this still reports its full spend. What the filter excludes is the
     * ledger of a review that no longer exists, which would otherwise be read as the spend of the PR
     * that re-registers under the same {@code review_id}.
     */
    public CostSummary costOf(String reviewId) {
        String sql = """
                SELECT COALESCE(SUM(cost_millicents), 0)                                    AS known_cost,
                       COUNT(DISTINCT CASE WHEN pricing_mode = 'UNKNOWN' THEN call_ref END) AS unpriced_calls,
                       (SELECT model FROM llm_charge WHERE subject_kind = 'REVIEW' AND subject_id = ? AND archived_at IS NULL
                         ORDER BY priced_at DESC LIMIT 1)                                    AS last_model
                  FROM llm_charge WHERE subject_kind = 'REVIEW' AND subject_id = ? AND archived_at IS NULL
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, reviewId);
            ps.setString(2, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new CostSummary(0L, 0, null);
                }
                return new CostSummary(rs.getLong("known_cost"), rs.getInt("unpriced_calls"),
                        rs.getString("last_model"));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to compute cost for " + reviewId, e);
        }
    }

    // ---- broadcast ---------------------------------------------------------

    /** Posting owns its status synchronously. A late domain event only refreshes observers. */
    public void postingChanged(String reviewId) {
        broadcast(reviewId);
    }

    private void broadcast(String reviewId) {
        // Every review write funnels through here, so it is the one place the attention panel needs
        // to learn that a review's status changed — a failure appearing, or a stall resolving. The
        // broadcaster pushes only if the condition set actually differs, so this is cheap on the
        // writes that change nothing a panel row depends on.
        attention.refresh();

        // An open list cannot tell whether this review belongs on its page, so it is told only that the review
        // changed, and reads its page again.
        notices.changed(reviewId);
    }

    // ---- row mapping -------------------------------------------------------

    /**
     * The model/vendor/cost figures a review's ledger rows resolve to — always travel together, so they
     * are a parameter object rather than four separate arguments.
     *
     * @param unpricedCalls distinct calls the ledger could not price — lets the UI tell "zero
     *                      spend" apart from "some calls have no known price yet"
     */
    private record LedgerSummary(String model, String llmType, long totalCostMillicents, int unpricedCalls,
                                 SeatCost seatCost, PayerModels payerModels) {
        LedgerSummary typedBy(VendorBadges badges) {
            return new LedgerSummary(model, badges.typeOf(model), totalCostMillicents, unpricedCalls, seatCost,
                    payerModels.namedBy(badges));
        }
    }

    record ReviewRow(String id, String workspace, String slug, long pr, String title, String author,
                             String authorId, String branch, String base, String sha, String htmlUrl,
                             String providerType, String status, boolean answering, int stage, int findings,
                             String findingsJson, String openFindingsJson, String reconciliationJson,
                             String note, String errorDetail, int attempt, Instant createdAt,
                             Instant updatedAt, String prState, Instant archivedAt,
                             boolean degraded, String postedVerdict, String postedReviewRef, String postedReviewUrl,
                             String postState, String token, int round, int revision) {
        private ReviewSummary toSummary(LedgerSummary ledger, OpenFindingCounts openCounts, UntypedSummary read) {
            return new ReviewSummary(id, workspace, slug, slug, pr, title, author, authorId, branch, base, sha,
                    htmlUrl, providerType, status, stage, openCounts.open(), openCounts.openBlockers(),
                    openCounts.carriedOver(), openCounts.bySeverity(), ledger.totalCostMillicents(),
                    ledger.model() == null ? "" : ledger.model(),
                    ledger.llmType() == null ? "" : ledger.llmType(), updatedAt, answering, prState,
                    ledger.unpricedCalls(), archivedAt, degraded, verdictSlug(postedVerdict), reviewUrl(this),
                    ledger.seatCost(), ledger.payerModels(), read.checks(), read.waitsOnConflict());
        }
    }

    /** The dashboard's slug for a posted verdict (ADR-047 §4.3); null when nothing native was posted. */
    static String verdictSlug(String postedVerdict) {
        if (postedVerdict == null) {
            return null;
        }
        return switch (postedVerdict) {
            case "APPROVE" -> "approved";
            case "REQUEST_CHANGES" -> "changes_requested";
            default -> "commented";
        };
    }

    /** The forge's own link to the posted review, as the adapter reported it; null when none was posted. */
    static String reviewUrl(ReviewRow row) {
        return row.postedReviewRef() == null ? null : row.postedReviewUrl();
    }

    ReviewRow loadRow(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readRow(rs) : null;
            }
        }
    }

    private UntypedSummary untypedSummary(ResultSet rs) throws SQLException {
        LedgerSummary ledger = new LedgerSummary(rs.getString("model"), null,
                rs.getLong("total_cost_millicents"), rs.getInt("unpriced_calls"), SeatCost.read(rs),
                PayerModels.read(rs));
        return new UntypedSummary(readRow(rs), ledger, CheckCounts.read(rs), rs.getBoolean("waits_on_conflict"));
    }

    /** Count of blocker-severity (critical) findings on a row — drives the detail page's
     *  current-run "changes requested" outcome ({@link #toDetail}). */
    private int blockerCount(ReviewRow row) {
        return (int) parseFindings(row.findingsJson(), row.id()).stream()
                .filter(f -> "critical".equals(f.sev()))
                .count();
    }

    /**
     * The review's currently-open findings — this run's new findings plus reconciliation
     * entries still open (still-open/unchanged), deduped by thread. This is what the list row
     * must show (fixes #3): a review with a carried-forward open critical is NOT "passed".
     *
     * <p>Inserts with {@code putIfAbsent} (first-wins), not {@code put}: new findings are added
     * before reconciliation entries, so a same-key collision keeps the NEW finding's severity —
     * matching {@code dedupeByAnchor}/{@code mergeFindingGroup}'s first-wins rule for duplicate
     * anchors, so the list and detail can never disagree on a shared anchor's severity.
     *
     * <p>Counts exactly the rows {@link #loadDetail}'s card renders, through the same
     * {@link #alreadyTracked} / {@link #untrackedConversationFindings} pair: a finding a human filed
     * is open, so a card that lists it beside a badge reading "passed" contradicts itself on one page.
     *
     * <p>Those are added LAST, so they land in {@code carriedOver} rather than {@code newlyRaised}.
     * {@code newlyRaised} means "this run's review call raised it", and a human-filed finding never
     * came from that call — attributing it to the run would credit the model with a person's work,
     * the same mislabelling {@code origin} exists to prevent.
     */
    OpenFindingCounts openCounts(ReviewRow row) {
        Map<String, OpenFindingCounts.Located> openByKey = new java.util.LinkedHashMap<>();
        List<ReviewDetail.FindingView> findings = parseFindings(row.findingsJson(), row.id());
        for (ReviewDetail.FindingView f : findings) {
            openByKey.putIfAbsent(keyOf(f.threadRef(), f.loc()), new OpenFindingCounts.Located(f.loc(), f.sev(), f.msg(), f.threadRef()));
        }
        // Everything keyed so far is this run's own work; anything the loops below add beyond it was
        // already open before this run started. `putIfAbsent` is what makes the subtraction exact —
        // a carried finding re-reported at the same anchor stays counted once, as new, so the two
        // halves always sum to the total.
        int newlyRaised = openByKey.size();
        List<ReviewDetail.ReconciliationView> reconciliation =
                parseReconciliation(row.reconciliationJson(), row.id(), Set.of());
        for (ReviewDetail.ReconciliationView r : reconciliation) {
            if (isOpenVerdict(r.status())) {
                openByKey.putIfAbsent(keyOf(r.threadRef(), r.loc()), new OpenFindingCounts.Located(r.loc(), r.sev(), r.msg(), r.threadRef()));
            }
        }
        for (ReviewDetail.FindingView f
                : untrackedConversationFindings(row, alreadyTracked(findings, reconciliation))) {
            // Keyed by ANCHOR, deliberately not by thread: several findings filed from one discussion
            // share that thread's ref, and keyOf prefers the thread when it has one — which would
            // collapse two separate concerns into one and undercount the card it must agree with.
            openByKey.putIfAbsent(keyOf(null, f.loc()), new OpenFindingCounts.Located(f.loc(), f.sev(), f.msg(), f.threadRef()));
        }
        return OpenFindingCounts.of(openByKey, newlyRaised);
    }

    private static String keyOf(String threadRef, String loc) {
        return threadRef != null && !threadRef.isBlank() ? "t:" + threadRef : "l:" + loc;
    }

    /**
     * Does the review still have an open finding at {@code loc} ({@code path:line})?
     *
     * <p>Lets the conversation policy treat a thread a human started ON a line the bot flagged as one
     * of the bot's own: commenting where the reviewer raised something is almost always a response to
     * it, and before this it got silence because the thread ref was unknown.
     *
     * <p>Fails CLOSED — a read error returns false, so the bot stays quiet exactly as it did before
     * this existed. Never let a database problem make it speak where it otherwise would not.
     */
    public boolean hasOpenFindingAt(String reviewId, String loc) {
        if (loc == null || loc.isBlank()) {
            return false;
        }
        try (Connection c = dataSource.getConnection()) {
            ReviewRow row = loadRow(c, reviewId);
            return row != null && openFindingLocs(row).contains(loc);
        } catch (SQLException e) {
            LOG.warnf(e, "hasOpenFindingAt read failed for %s", reviewId);
            return false;
        }
    }

    /** {@code path:line} of every finding still open — this run's, plus carried-forward ones. */
    private Set<String> openFindingLocs(ReviewRow row) {
        Set<String> locs = new HashSet<>();
        for (ReviewDetail.FindingView f : parseFindings(row.findingsJson(), row.id())) {
            if (f.loc() != null && !f.loc().isBlank()) {
                locs.add(f.loc());
            }
        }
        for (ReviewDetail.ReconciliationView r
                : parseReconciliation(row.reconciliationJson(), row.id(), Set.of())) {
            if (isOpenVerdict(r.status()) && r.loc() != null && !r.loc().isBlank()) {
                locs.add(r.loc());
            }
        }
        // open_findings_json is the carry-forward baseline (recordOpenFindings), so this adds EVERY
        // entry in it -- not just conversation-origin ones, since the column also carries prior
        // review-derived findings still open and findings a round could not post. All of them are
        // genuinely open, so counting them as flagged lines is defensible; it is broader than "a
        // human filed this", which is the one case that motivated adding this loop: without it, a
        // human who filed a finding in a thread they started got silence on every later reply at that
        // line, because ConversationSaga's onFlaggedLine check (deciding when the bot speaks
        // unprompted) reads this method.
        for (ReviewDetail.FindingView f : parseFindings(row.openFindingsJson(), row.id())) {
            if (f.loc() != null && !f.loc().isBlank()) {
                locs.add(f.loc());
            }
        }
        return locs;
    }

    private ReviewRow readRow(ResultSet rs) throws SQLException {
        return new ReviewRow(
                rs.getString("review_id"), rs.getString("workspace"), rs.getString("slug"), rs.getLong("pr_id"),
                rs.getString("title"), rs.getString("author"), rs.getString("author_id"),
                rs.getString("source_branch"), rs.getString("dest_branch"), rs.getString("commit_sha"),
                rs.getString("html_url"), rs.getString("provider_type"),
                rs.getString("status"), rs.getBoolean("answering"), rs.getInt("stage"), rs.getInt("findings_count"),
                rs.getString("findings_json"), rs.getString("open_findings_json"),
                rs.getString("reconciliation_json"), rs.getString("note"),
                rs.getString("error_detail"), rs.getInt("attempt"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
                rs.getString("pr_state"), instantOrNull(rs.getTimestamp("archived_at")),
                rs.getBoolean("degraded"), rs.getString("posted_verdict"), rs.getString("posted_review_ref"),
                rs.getString("posted_review_url"), rs.getString("post_state"), rs.getString("run_token"),
                rs.getInt("run_round"), rs.getInt("post_revision"));
    }

    /** NULL means live, so it must stay null — {@code getTimestamp} yields null and only the
     *  conversion needs guarding. */
    private static Instant instantOrNull(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    /**
     * A review's ledger as the detail page needs it: the per-line breakdown, and how many distinct
     * calls the ledger could not price.
     *
     * <p>A parameter object for the same reason {@link LedgerSummary} is one — the two figures are
     * only meaningful together. The page sums the lines itself and an unpriced line contributes
     * nothing to that sum, so a breakdown handed over without the count produces a total that reads
     * as complete. Passing them as separate arguments invites exactly the omission that shipped: the
     * lines were plumbed through and the count was not.
     */
    private record ChargeDetail(List<ReviewDetail.ChargeLineView> lines, int unpricedCalls) {
    }

    /** What the detail page is built from besides the row, so toDetail keeps two parameters. */
    private record DetailParts(List<ReviewDetail.EventView> events, ChargeDetail charges,
                               List<ReviewDetail.FindingView> findings, List<ReviewDetail.ReconciliationView> reconciliation,
                               BlockingRule rule, boolean waitsOnConflict) {
    }

    @Inject dev.codespire.orchestrator.pipeline.PostPendingStore posts;

    private ReviewDetail toDetail(ReviewRow r, DetailParts parts) {
        // Same reconciled-open figures the list row shows (openCounts) — the header badge must
        // agree with the list instead of quoting this run's raw (possibly stale) outcome.
        OpenFindingCounts openCounts = openCounts(r);
        PostingRetry.Binding retry = null;
        String unavailable = null;
        if ("failed".equals(r.status) && "failed".equals(r.postState) && r.archivedAt == null
                && "OPEN".equals(r.prState) && r.round > 0 && r.token != null) {
            retry = new PostingRetry.Binding(r.id, r.sha, r.token, r.revision);
            unavailable = posts.unavailableReason(retry);
            if (unavailable != null) retry = null;
        }
        return new ReviewDetail(r.id, r.workspace, r.slug, r.slug, r.pr, r.title, r.author, r.authorId,
                r.branch, r.base, r.sha, r.htmlUrl, r.providerType, r.status, r.answering, r.stage, r.findings,
                blockerCount(r), openCounts.open(), openCounts.openBlockers(), r.updatedAt, r.attempt,
                PipelineStages.of(r.status, r.stage), List.of("", "", "", "", "", ""), parts.findings(), parts.reconciliation(),
                parts.charges().lines(), parts.charges().unpricedCalls(), r.note, decryptError(r.errorDetail, r.id),
                parts.events(), r.prState, r.archivedAt, r.degraded, verdictSlug(r.postedVerdict), reviewUrl(r),
                openCounts.blocking(parts.rule()), parts.rule().level().name(),
                restarts.viewOf(r.id, restartSettings.orDefault().maximum()).orElse(null), deferredFindings.viewsOf(r.id),
                parts.waitsOnConflict(), retry, unavailable);
    }

    /** Decrypt the stored error detail (AAD = reviewId); tolerate a legacy plaintext value. */
    private String decryptError(String stored, String reviewId) {
        if (stored == null || stored.isBlank()) {
            return null;
        }
        try {
            return encryption.decryptString(stored, reviewId);
        } catch (RuntimeException notEncrypted) {
            return stored;
        }
    }

    private record ThreadRow(String threadRef, String path, Integer line, boolean isSummary,
                             boolean resolved, boolean isFinding) {}

    private List<ThreadRow> loadThreadRows(Connection c, String reviewId) throws SQLException {
        List<ThreadRow> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                // Insertion order, so the caller's "last row per loc wins" means newest. Ordering by
                // thread_ref instead would sort by a provider-shaped string.
                "SELECT thread_ref, path, line, is_summary, resolved, is_finding FROM review_thread "
                        + "WHERE review_id = ? ORDER BY seq")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new ThreadRow(rs.getString("thread_ref"), rs.getString("path"),
                            (Integer) rs.getObject("line"), rs.getBoolean("is_summary"),
                            rs.getBoolean("resolved"), rs.getBoolean("is_finding")));
                }
            }
        }
        return out;
    }

    private List<ReviewDetail.EventView> loadEvents(Connection c, String reviewId, Instant t0,
            Function<String, String> threadKind, Map<String, String> locByThread) throws SQLException {
        List<ReviewDetail.EventView> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT lane, type, detail, at, thread_ref, comment_id"
                + " FROM review_event WHERE review_id = ? ORDER BY seq")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Instant at = rs.getTimestamp("at").toInstant();
                    String threadRef = rs.getString("thread_ref");
                    out.add(new ReviewDetail.EventView(at.toString(), relative(t0, at), rs.getString("lane"),
                            rs.getString("type"), rs.getString("detail"), threadRef, threadKind.apply(threadRef),
                            threadRef == null ? null : locByThread.get(threadRef), rs.getString("comment_id")));
                }
            }
        }
        return out;
    }

    // ---- derivations -------------------------------------------------------

    /**
     * A friendly elapsed-since-start delta. Sub-10s keeps one decimal ("+8.0s"); beyond that it
     * steps up units so a day-later follow-up reads "+23h 57m" instead of an opaque "+86260s".
     * Zero remainders are dropped ("+5m", not "+5m 0s").
     */
    private static String relative(Instant t0, Instant at) {
        long ms = at.toEpochMilli() - t0.toEpochMilli();
        if (ms < 0) {
            ms = 0;
        }
        double secs = ms / 1000.0;
        if (secs < 10) {
            return String.format(java.util.Locale.ROOT, "+%.1fs", secs);
        }
        long total = Math.round(secs);
        if (total < 60) {
            return "+" + total + "s";
        }
        if (total < 3600) {
            return withRemainder(total / 60, total % 60, "m", "s");
        }
        if (total < 86_400) {
            return withRemainder(total / 3600, (total % 3600) / 60, "h", "m");
        }
        return withRemainder(total / 86_400, (total % 86_400) / 3600, "d", "h");
    }

    private static String withRemainder(long major, long minor, String majorUnit, String minorUnit) {
        return minor == 0 ? "+" + major + majorUnit : "+" + major + majorUnit + " " + minor + minorUnit;
    }

    private String toFindingsJson(List<Finding> findings) {
        List<ReviewDetail.FindingView> views = findings.stream().map(this::toView).toList();
        try {
            return mapper.writeValueAsString(views);
        } catch (JsonProcessingException e) {
            LOG.warn("Failed to serialize findings", e);
            return "[]";
        }
    }

    private List<ReviewDetail.FindingView> parseFindings(String stored, String reviewId) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        String json;
        try {
            json = encryption.decryptString(stored, reviewId);
        } catch (RuntimeException notEncrypted) {
            json = stored; // legacy plaintext row
        }
        try {
            return mapper.readerForListOf(ReviewDetail.FindingView.class).readValue(json);
        } catch (Exception e) {
            LOG.debugf("Failed to parse findings_json: %s", e.getMessage());
            return List.of();
        }
    }

    /**
     * Same decrypt+parse as {@link #parseFindings}, but distinguishes "genuinely empty" from
     * "failed to parse" — empty {@link Optional} means failure, {@code Optional.of(List.of())} means
     * the column was legitimately absent/blank or decrypted to a real empty array. Needed only where
     * a failure must SKIP a write rather than silently degrade to an empty list: see
     * {@link #mergeColumnOrSkip}, where {@link #parseFindings}'s ordinary degrade-to-empty would turn
     * a decrypt/parse failure into a write that REPLACES the column with just one new finding,
     * destroying whatever was actually stored there. Never throws.
     */
    private Optional<List<ReviewDetail.FindingView>> tryParseFindings(String stored, String reviewId) {
        if (stored == null || stored.isBlank()) {
            return Optional.of(List.of());
        }
        String json;
        try {
            json = encryption.decryptString(stored, reviewId);
        } catch (RuntimeException notEncrypted) {
            json = stored; // legacy plaintext row
        }
        try {
            return Optional.of(mapper.readerForListOf(ReviewDetail.FindingView.class).readValue(json));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * loadDetail's lenient reader for {@code reconciliation_json} — same posture as {@link
     * #parseFindings}: a null column, decrypt failure, or parse failure all degrade to an empty
     * list rather than throwing. Renders {@code status} lower-case with spaces ("still open") and
     * sets {@code resolvedThread} from the thread index (false when the entry has no threadRef,
     * since {@code Set.contains(null)} is a safe false rather than a match).
     */
    private List<ReviewDetail.ReconciliationView> parseReconciliation(String stored, String reviewId,
                                                                       Set<String> resolvedRefs) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        String json;
        try {
            json = encryption.decryptString(stored, reviewId);
        } catch (RuntimeException notEncrypted) {
            json = stored; // legacy plaintext row
        }
        try {
            List<ReconciliationEntry> entries = mapper.readerForListOf(ReconciliationEntry.class).readValue(json);
            return entries.stream()
                    .map(e -> new ReviewDetail.ReconciliationView(e.sev(), e.loc(), e.msg(),
                            statusDisplay(e.status()), e.note(), e.threadRef(),
                            resolvedRefs.contains(e.threadRef()), e.origin()))
                    .toList();
        } catch (Exception e) {
            LOG.debugf("Failed to parse reconciliation_json: %s", e.getMessage());
            return List.of();
        }
    }

    /** Reverse of storing {@code status.name()} in {@link #toReconciliationEntry}: "STILL_OPEN" -> "still open". */
    private static String statusDisplay(String status) {
        return status.toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    }

    private ReviewDetail.FindingView toView(Finding f) {
        String loc = f.range() == null ? f.path() : f.path() + ":" + f.range().startLine();
        return new ReviewDetail.FindingView(severitySlug(f.severity()), loc, f.message(), null);
    }

    static String severitySlug(Severity severity) {
        return switch (severity) {
            case BLOCKER -> "critical";
            case MAJOR -> "warning";
            case MINOR -> "suggestion";
            case INFO, NIT -> "nit";
        };
    }

    // ---- jdbc helper -------------------------------------------------------

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    private void update(String sql, Binder binder) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            binder.bind(ps);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("review_status write failed", e);
        }
    }
}
