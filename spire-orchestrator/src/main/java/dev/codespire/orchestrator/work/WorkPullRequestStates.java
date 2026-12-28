package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.Size;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * What {@link WorkPullRequestWatch} read of an item's pull request last (V198), for the Deliver step of the item page.
 * Nothing decides on it: land and the automatic tries read the forge themselves.
 */
@ApplicationScoped
class WorkPullRequestStates {
    private static final Logger LOG = Logger.getLogger(WorkPullRequestStates.class);
    /** GitHub's merge state of a pull request that conflicts with its base. */
    private static final String CONFLICTS = "dirty";
    /** The lander's mark for a check history that it could not read whole. It is an entry of the failed checks, and no check. */
    private static final String HISTORY_INCOMPLETE = "history_incomplete";
    private static final String INCOMPLETE = "INCOMPLETE";
    private static final String UPSERT = """
            INSERT INTO work_pull_request_state AS stored (work_item_id, pr_number, state, merged, draft, head_sha, head_branch,
                base_branch, conflict, checks_state, checks_done, checks_total, checks_failed, checks_inconclusive,
                additions, deletions, changed_files, commits, opened_at, read_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (work_item_id, pr_number) DO UPDATE SET state = EXCLUDED.state, merged = EXCLUDED.merged,
                draft = EXCLUDED.draft, head_sha = EXCLUDED.head_sha, head_branch = EXCLUDED.head_branch,
                base_branch = EXCLUDED.base_branch, conflict = EXCLUDED.conflict, checks_state = EXCLUDED.checks_state,
                checks_done = EXCLUDED.checks_done, checks_total = EXCLUDED.checks_total,
                checks_failed = EXCLUDED.checks_failed, checks_inconclusive = EXCLUDED.checks_inconclusive,
                additions = EXCLUDED.additions, deletions = EXCLUDED.deletions, changed_files = EXCLUDED.changed_files,
                commits = EXCLUDED.commits, opened_at = EXCLUDED.opened_at, read_at = EXCLUDED.read_at
            WHERE stored.read_at <= EXCLUDED.read_at
            """;

    @Inject
    DataSource dataSource;

    /** One read of pull request {@code number} that began at {@code began}, by the database's clock ({@link #now}). */
    record Read(long number, LandState pullRequest, Instant began) {
    }

    /**
     * The checks of the head. {@code failed} is at most {@code PullRequestLander.MAX_FAILED_CHECKS}; {@code inconclusive}
     * ended without a verdict. Both are part of {@code done}. {@code state} is the lander's verdict, or {@code INCOMPLETE} when
     * there are more checks than one read returns, so the numbers are of those that were read.
     */
    record Checks(String state, int done, int total, int failed, int inconclusive) {
    }

    /** {@code draft}, {@code conflict}, {@code checks} and {@code size} are null when the read did not say. */
    record State(long number, String state, boolean merged, Boolean draft, String headSha, String headBranch, String baseBranch,
                 Boolean conflict, Checks checks, Size size, Instant readAt) {
    }

    /** The time to take before a read of the forge begins; null when the database does not say it, and then nothing is kept. */
    Instant now() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT clock_timestamp()");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getTimestamp(1).toInstant();
        } catch (SQLException failure) {
            LOG.warnf(WithoutText.of(failure), "A read of a pull request will not be kept for its item page");
            return null;
        }
    }

    /** Keeps the read unless a newer one is kept. It never throws: what the page shows must not stop the watch. */
    void record(String workItemId, Read read) {
        if (read.began() == null) return;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(UPSERT)) {
            ps.setString(1, workItemId);
            bindState(ps, read);
            bindChecks(ps, read.pullRequest().checks());
            bindSize(ps, read.pullRequest().size());
            ps.setTimestamp(20, Timestamp.from(read.began()));
            ps.executeUpdate();
        } catch (SQLException failure) {
            // The database quotes the whole row, and a branch name is a person's text.
            LOG.warnf(WithoutText.of(failure), "Work item %s: the state of pull request %d was not kept for its page", workItemId, read.number());
        }
    }

    private static void bindState(PreparedStatement ps, Read read) throws SQLException {
        LandState pr = read.pullRequest();
        ps.setLong(2, read.number());
        ps.setString(3, pr.state());
        ps.setBoolean(4, pr.merged());
        ps.setObject(5, pr.draft(), Types.BOOLEAN);
        ps.setString(6, pr.headSha());
        ps.setString(7, pr.headBranch());
        ps.setString(8, pr.baseBranch());
        ps.setObject(9, conflict(pr), Types.BOOLEAN);
    }

    /** Null while the forge works it out, or when it says no without naming a conflict. */
    private static Boolean conflict(LandState pr) {
        if (CONFLICTS.equals(pr.mergeableState())) return Boolean.TRUE;
        return Boolean.TRUE.equals(pr.mergeable()) ? Boolean.FALSE : null;
    }

    private static void bindChecks(PreparedStatement ps, CheckSummary checks) throws SQLException {
        int marks = checks == null ? 0 : (int) checks.failed().stream().filter(check -> HISTORY_INCOMPLETE.equals(check.conclusion())).count();
        ps.setString(10, checks == null ? null : marks > 0 ? INCOMPLETE : checks.state().name());
        ps.setInt(11, checks == null ? 0 : checks.done());
        ps.setInt(12, checks == null ? 0 : checks.total());
        ps.setInt(13, checks == null ? 0 : checks.failed().size() - marks);
        ps.setInt(14, checks == null ? 0 : checks.inconclusive());
    }

    private static void bindSize(PreparedStatement ps, Size size) throws SQLException {
        ps.setObject(15, size == null ? null : size.additions(), Types.INTEGER);
        ps.setObject(16, size == null ? null : size.deletions(), Types.INTEGER);
        ps.setObject(17, size == null ? null : size.changedFiles(), Types.INTEGER);
        ps.setObject(18, size == null ? null : size.commits(), Types.INTEGER);
        ps.setTimestamp(19, size == null || size.openedAt() == null ? null : Timestamp.from(size.openedAt()));
    }

    /** What is kept of this pull request, or null before its first read. */
    static State read(Connection c, String workItemId, long number) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM work_pull_request_state WHERE work_item_id = ? AND pr_number = ?")) {
            ps.setString(1, workItemId);
            ps.setLong(2, number);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? state(rs) : null;
            }
        }
    }

    private static State state(ResultSet rs) throws SQLException {
        String checks = rs.getString("checks_state");
        return new State(rs.getLong("pr_number"), rs.getString("state"), rs.getBoolean("merged"), rs.getObject("draft", Boolean.class),
                rs.getString("head_sha"), rs.getString("head_branch"), rs.getString("base_branch"), rs.getObject("conflict", Boolean.class),
                checks == null ? null : new Checks(checks, rs.getInt("checks_done"), rs.getInt("checks_total"),
                        rs.getInt("checks_failed"), rs.getInt("checks_inconclusive")),
                size(rs), rs.getTimestamp("read_at").toInstant());
    }

    private static Size size(ResultSet rs) throws SQLException {
        if (rs.getObject("additions") == null) return null;
        Timestamp opened = rs.getTimestamp("opened_at");
        return new Size(rs.getInt("additions"), rs.getInt("deletions"), rs.getInt("changed_files"), rs.getInt("commits"),
                opened == null ? null : opened.toInstant());
    }
}
