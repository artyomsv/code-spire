package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.repository.BlockingRule;
import dev.codespire.orchestrator.readmodel.ReviewEvidence;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import javax.sql.DataSource;

/** What the reviewer's row says about the pull request an item delivered, and why it is not yet a result. */
@ApplicationScoped
public class WorkReviewStatusReader {
    /** A review on its way: received, running, or waiting for its head's checks (V121). */
    static final Set<String> UNDER_WAY = Set.of("received", "reviewing", ChecksWaitStatus.WAITING);
    /** The review waits for checks that cannot start: the forge runs none on a pull request that conflicts with its base. */
    static final String CONFLICT = "review_waits_on_conflict";
    private static final String HEADER = "SELECT rs.review_id, rs.workspace, rs.slug, rs.commit_sha, rs.run_token, rs.run_round,"
            + " rs.status, rs.pr_state, rs.archived_at, rs.last_posted_commit, rs.degraded,"
            + " rs.post_state, rs.post_wait_reason, rs.post_resume_at, rs.retry_at, ";
    private static final String DETAILS = "rs.findings_json, rs.open_findings_json, rs.reconciliation_json, ";
    private static final String SOURCE = "CASE WHEN rs.post_state='failed' THEN"
            + " (SELECT p.post FROM review_post_pending p WHERE p.review_id=rs.review_id"
            + " AND p.commit_sha=rs.commit_sha AND p.run_token=rs.run_token) END AS held_post,"
            + " (SELECT w.conflicting FROM review_checks_wait w WHERE w.review_id=rs.review_id"
            + " AND w.head_commit=rs.commit_sha AND w.state='waiting') AS conflicting FROM review_status rs WHERE repository_id=? AND pr_id=?";

    private static final String DISPLAY = HEADER + SOURCE;
    private static final String WITH_EVIDENCE = HEADER + DETAILS + SOURCE;
    private static final String LOCKED = WITH_EVIDENCE + " FOR SHARE";

    @Inject dev.codespire.orchestrator.pipeline.HeldPosts posts;

    /** The repository's "Block approval at" (V115): the level the land gate counts open findings at. */
    @Inject dev.codespire.orchestrator.repository.RepositoryRegistry repositories;
    /** The posted reviews of a pull request: which step of the severity ladder the round is on (V134, V146). */
    @Inject dev.codespire.orchestrator.llm.ReviewRuns runs;
    @Inject dev.codespire.orchestrator.readmodel.ReviewProjection reviews;
    /**
     * The rule the open findings that hold the item's pull request are counted with: the one the last posted verdict was
     * decided with (V115, severity ladder); an unknown repository counts at BLOCKER, the rule before the setting.
     */
    BlockingRule ruleOf(WorkItemEvent item,String reviewId) {
        dev.codespire.orchestrator.repository.BlockApprovalAt level=repositories.blockApprovalAt(item.repositoryId())
                .orElse(dev.codespire.orchestrator.repository.BlockApprovalAt.DEFAULT);
        // At every level, not only Minor: a finding in a document does not hold a repository at Major either.
        return BlockingRule.of(level,
                new dev.codespire.orchestrator.pipeline.ReviewRounds(runs,reviews,repositories).lastPosted(reviewId).orElse(null));
    }

    @Inject DataSource dataSource;
    @Inject dev.codespire.orchestrator.lifecycle.ReviewLifecycleService lifecycle;
    @Inject ReviewEvidence evidence;

    /**
     * @param reason why the review is not a result on the delivered head, or null when it is one
     * @param runToken the run whose result the row held: what the findings read after must still belong to
     */
    record Observation(String review, String workspace, String slug, String reason, String runToken, int round, boolean open,
                       java.time.Instant postNextAttemptAt) {}

    record Display(String reason, java.time.Instant postNextAttemptAt) {}

    /** A deadline can move without a workflow event. Replace only posting reasons between sweep passes. */
    Display display(WorkItemEvent item) {
        WorkExecution execution = item.progress().execution();
        if ("review".equals(item.phase()) && "active".equals(item.workflowStatus())
                && execution != null && execution.pullRequest() != null) {
            Observation current = observe(item, DISPLAY);
            if (posting(current.reason()) || posting(item.reason())) {
                return new Display(current.reason() == null ? "review_result_pending" : current.reason(),
                        current.postNextAttemptAt());
            }
        }
        return new Display(item.reason(), null);
    }

    private static boolean posting(String reason) {
        return reason != null && reason.startsWith("review_post_");
    }

    Observation now(WorkItemEvent item, int minimumRound) {
        Observation result = now(item);
        if (minimumRound == 0) return result;
        if (result.round() >= minimumRound) {
            if (result.reason() != null) return result;
            // A delayed terminal event can mark the new header completed before this round posts.
            dev.codespire.contract.lifecycle.ReviewState state = lifecycle.currentState(result.review());
            if (state.round() == result.round() && state.status() == dev.codespire.contract.lifecycle.ReviewState.Status.COMPLETED
                    && item.progress().execution().head().equals(state.currentCommit())) return result;
        }
        return new Observation(result.review(), result.workspace(), result.slug(), "review_result_pending",
                null, result.round(), result.open(), null);
    }

    Observation now(WorkItemEvent item) {
        return observe(item, WITH_EVIDENCE);
    }

    private Observation observe(WorkItemEvent item, String query) {
        try (Connection c = dataSource.getConnection()) {
            return read(c, item, query);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** Whether a later round runs, or was asked for. A delayed result of the round before can say completed on its row. */
    boolean superseded(Observation posted) {
        dev.codespire.contract.lifecycle.ReviewState state = lifecycle.currentState(posted.review());
        return state.isReviewing() || state.round() > posted.round();
    }

    /** {@link #now} under a share lock on the row, held until the caller's transaction ends. */
    Observation locked(Connection c, WorkItemEvent item) throws SQLException {
        return read(c, item, LOCKED);
    }

    private Observation read(Connection c, WorkItemEvent item, String query) throws SQLException {
        WorkExecution execution = item.progress().execution();
        try (PreparedStatement ps = c.prepareStatement(query)) {
            ps.setObject(1, item.repositoryId());
            ps.setLong(2, execution.pullRequest().number());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return new Observation(null, null, null, "review_result_pending", null, 0, false, null);
                String reason = reasonOf(rs, execution.head(), query);
                java.time.Instant next = posting(reason) && "pending".equals(rs.getString("post_state"))
                        ? rs.getTimestamp("post_resume_at").toInstant() : null;
                return new Observation(rs.getString("review_id"), rs.getString("workspace"), rs.getString("slug"),
                        reason, rs.getString("run_token"), rs.getInt("run_round"), open(rs), next);
            }
        }
    }

    private String reasonOf(ResultSet rs, String head, String query) throws SQLException {
        // A review of this head that is still running, or that failed, says so: "the review and its posted
        // result do not both cover this build" is true then, and told the operator nothing (item #41).
        String status = rs.getString("status");
        if (!head.equals(rs.getString("commit_sha"))) return "review_head_not_observed";
        if ("failed".equals(status)) {
            if (!"failed".equals(rs.getString("post_state"))) return "review_failed";
            return open(rs) && rs.getInt("run_round") > 0 && rs.getTimestamp("retry_at") == null
                    && posts.readable(new dev.codespire.orchestrator.pipeline.PostRun(
                            rs.getString("review_id"), head, rs.getString("run_token")), rs.getString("held_post"))
                    ? "review_post_failed" : "review_post_unavailable";
        }
        // retry_at also holds a dispatch lease. Only a scheduled posting pause has a visible deadline.
        if ("reviewing".equals(status) && "pending".equals(rs.getString("post_state"))
                && rs.getString("run_token") != null && rs.getTimestamp("post_resume_at") != null
                && rs.getTimestamp("retry_at") != null && rs.getTimestamp("archived_at") == null) {
            return switch (rs.getString("post_wait_reason")) {
                case "pacing" -> "review_post_pacing";
                case "content_creation" -> "review_post_content_creation";
                case "backoff" -> "review_post_backoff";
                case null, default -> "review_in_progress";
            };
        }
        // Only a review on its way is in progress. Refused, cancelled, superseded and observed reviews are
        // over, and saying "reviewing now" about them for ever is what item #41 set out to stop.
        if (ChecksWaitStatus.WAITING.equals(status) && rs.getBoolean("conflicting")) return CONFLICT;
        if (UNDER_WAY.contains(status)) return "review_in_progress";
        if (!"completed".equals(status)) return "review_" + status;
        if (!head.equals(rs.getString("last_posted_commit"))) return "review_head_not_observed";
        if (rs.getBoolean("degraded")) return "review_result_pending";
        if (!open(rs)) return "review_pr_not_open";
        return DISPLAY.equals(query) || evidenceReadable(rs) ? null : "review_evidence_unreadable";
    }

    private static boolean open(ResultSet rs) throws SQLException {
        return "OPEN".equals(rs.getString("pr_state")) && rs.getTimestamp("archived_at") == null;
    }

    private boolean evidenceReadable(ResultSet rs) throws SQLException {
        return evidence.complete(new ReviewEvidence.Stored(rs.getString("review_id"), rs.getString("findings_json"),
                rs.getString("open_findings_json"), rs.getString("reconciliation_json")));
    }
}
