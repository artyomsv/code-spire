package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.repository.BlockingRule;
import dev.codespire.encryption.EncryptionService;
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
    private static final Set<String> SEVERITIES = Set.of("critical", "warning", "suggestion", "nit");
    private static final Set<String> RECONCILED = Set.of("RESOLVED", "STILL_OPEN", "ACKNOWLEDGED", "SUPERSEDED", "UNCHANGED");
    /** The review waits for checks that cannot start: the forge runs none on a pull request that conflicts with its base. */
    static final String CONFLICT = "review_waits_on_conflict";
    private static final String QUERY = "SELECT rs.*, (SELECT w.conflicting FROM review_checks_wait w WHERE w.review_id=rs.review_id"
            + " AND w.head_commit=rs.commit_sha AND w.state='waiting') AS conflicting FROM review_status rs WHERE repository_id=? AND pr_id=?";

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
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
    @Inject dev.codespire.orchestrator.lifecycle.ReviewLifecycleService lifecycle;

    /**
     * @param reason why the review is not a result on the delivered head, or null when it is one
     * @param runToken the run whose result the row held: what the findings read after must still belong to
     */
    record Observation(String review, String workspace, String slug, String reason, String runToken, int round, boolean open) {}

    Observation now(WorkItemEvent item, int minimumRound) {
        Observation result = now(item);
        if (minimumRound == 0) return result;
        if (result.round() >= minimumRound) {
            if (result.reason() != null) return result;
            // A delayed terminal event can mark the new header completed before this round posts.
            var state = lifecycle.currentState(result.review());
            if (state.round() == result.round() && state.status() == dev.codespire.contract.lifecycle.ReviewState.Status.COMPLETED
                    && item.progress().execution().head().equals(state.currentCommit())) return result;
        }
        return new Observation(result.review(), result.workspace(), result.slug(), "review_result_pending",
                null, result.round(), result.open());
    }

    Observation now(WorkItemEvent item) {
        try (Connection c = dataSource.getConnection()) {
            return read(c, item, QUERY);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** {@link #now} under a share lock on the row, held until the caller's transaction ends. */
    Observation locked(Connection c, WorkItemEvent item) throws SQLException {
        return read(c, item, QUERY + " FOR SHARE");
    }

    private Observation read(Connection c, WorkItemEvent item, String query) throws SQLException {
        WorkExecution execution = item.progress().execution();
        try (PreparedStatement ps = c.prepareStatement(query)) {
            ps.setObject(1, item.repositoryId());
            ps.setLong(2, execution.pullRequest().number());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return new Observation(null, null, null, "review_result_pending", null, 0, false);
                return new Observation(rs.getString("review_id"), rs.getString("workspace"), rs.getString("slug"),
                        reasonOf(rs, execution.head()), rs.getString("run_token"), rs.getInt("run_round"), open(rs));
            }
        }
    }

    private String reasonOf(ResultSet rs, String head) throws SQLException {
        // A review of this head that is still running, or that failed, says so: "the review and its posted
        // result do not both cover this build" is true then, and told the operator nothing (item #41).
        String status = rs.getString("status");
        if (!head.equals(rs.getString("commit_sha"))) return "review_head_not_observed";
        if ("failed".equals(status)) return "review_failed";
        // Only a review on its way is in progress. Refused, cancelled, superseded and observed reviews are
        // over, and saying "reviewing now" about them for ever is what item #41 set out to stop.
        if (ChecksWaitStatus.WAITING.equals(status) && rs.getBoolean("conflicting")) return CONFLICT;
        if (UNDER_WAY.contains(status)) return "review_in_progress";
        if (!"completed".equals(status)) return "review_" + status;
        if (!head.equals(rs.getString("last_posted_commit"))) return "review_head_not_observed";
        if (rs.getBoolean("degraded")) return "review_result_pending";
        if (!open(rs)) return "review_pr_not_open";
        return evidenceReadable(rs) ? null : "review_evidence_unreadable";
    }

    private static boolean open(ResultSet rs) throws SQLException {
        return "OPEN".equals(rs.getString("pr_state")) && rs.getTimestamp("archived_at") == null;
    }

    private boolean evidenceReadable(ResultSet rs) throws SQLException {
        String review = rs.getString("review_id");
        String reconciliation = rs.getString("reconciliation_json");
        return findingsReadable(rs.getString("findings_json"), review) && findingsReadable(rs.getString("open_findings_json"), review)
                && (reconciliation == null || reconciliationReadable(reconciliation, review));
    }

    private boolean findingsReadable(String stored, String review) {
        JsonNode entries = stored == null ? null : decoded(stored, review);
        if (entries == null) return false;
        for (JsonNode entry : entries) if (!finding(entry)) return false;
        return true;
    }

    private boolean reconciliationReadable(String stored, String review) {
        JsonNode entries = decoded(stored, review);
        if (entries == null) return false;
        for (JsonNode entry : entries)
            if (!finding(entry) || !RECONCILED.contains(entry.path("status").asText())) return false;
        return true;
    }

    private static boolean finding(JsonNode entry) {
        return entry.isObject() && entry.path("loc").isTextual() && entry.path("msg").isTextual()
                && SEVERITIES.contains(entry.path("sev").asText());
    }

    /** The stored list, or null when it is not one. A row written before encryption is read as it is. */
    private JsonNode decoded(String stored, String review) {
        String json;
        try { json = encryption.decryptString(stored, review); } catch (RuntimeException legacy) { json = stored; }
        try {
            JsonNode array = mapper.readTree(json);
            return array.isArray() ? array : null;
        } catch (java.io.IOException | RuntimeException unreadable) { return null; }
    }
}
