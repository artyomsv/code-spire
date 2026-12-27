package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.review.checks.ChecksWaitDecision;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The attention rows of reviews themselves: stalled, failed, and finished with nothing usable. */
@ApplicationScoped
class ReviewAttentionRows {

    /** Past this many affected reviews the rest collapse into one row: an outage must not bury the BLOCKING rows. */
    private static final int MAX_REVIEW_ROWS = 5;

    @ConfigProperty(name = "spire.attention.stuck-minutes")
    int stuckMinutes;

    /**
     * Past a review run's own wall clock: the unit start, the drain and the finish (review quality increment 6c). A
     * review with a REVIEW or RECONCILE run in flight is not stalled until then: the review row does not move while
     * it runs. The run's row says it is in flight and with which allowance; it is written at admission, before the
     * command is sent, and ends when the run does, so neither a finished run, a later round, a crash nor a lowered
     * configuration moves the wait (review of PR #495).
     */
    static final long ACTIVE_RUN_MARGIN_SECONDS = 600;

    /** The allowance assumed for a review run admitted before its row kept one: the default run worker cap. */
    static final long LEGACY_RUN_WALL_CLOCK_SECONDS = 1800;

    /** Minutes past the stuck limit before a review waiting for its checks counts as stalled (V121). */
    static final int CHECKS_WAIT_MARGIN = (int) ChecksWaitDecision.TIMEOUT
            .plus(ChecksWaitDecision.SWEEP).toMinutes();

    void collect(Connection c, List<AttentionView> rows) throws SQLException {
        stoppedRows(c, rows);
        degradedReviewRows(c, rows);
    }

    /**
     * Non-terminal reviews that have stopped moving, and recent terminal failures.
     *
     * <p>Restricted to {@code pr_state = 'OPEN'}: cancel-on-close should already have ended a review whose PR was
     * merged or closed, and a failed review of one cannot be run again, so nobody can act on it
     * (artyomsv/code-spire#777). Both rows are aggregates carrying a count: one stalled broker should not produce thirty rows.
     *
     * <p>{@code review_status.status} is the READ MODEL's lowercase vocabulary ({@code ReviewProjection}), NOT
     * {@code ReviewState.Status}'s enum names: comparing against the enum spelling made every completed review on an
     * open PR read as stuck and hid a failed one, so both predicates fold case. {@code superseded}, {@code refused} and
     * {@code skipped} (checks failed, V121) are terminal too. A review {@code waiting_for_checks} is expected to sit
     * until CI finishes or the 60-minute timeout, so it counts as stalled only {@link #CHECKS_WAIT_MARGIN} minutes
     * later (the timeout plus a missed sweep).
     *
     * <p>A failed review that restarts by itself (V139) is not raised while its restart is pending: nobody has to act
     * yet. The round is compared, so a later round's failure is never hidden by an earlier one's restart.
     *
     * <p>EVERY query here excludes archived reviews: nothing makes a failed review un-fail, so archiving it IS the
     * resolution, and a row that survived it would be permanently lit, against the contract that fixing the cause
     * removes the row.
     */
    private void stoppedRows(Connection c, List<AttentionView> rows) throws SQLException {
        rows.addAll(perReviewRows(c, """
                SELECT workspace, slug, pr_id, updated_at FROM review_status
                 WHERE lower(status) NOT IN ('completed', 'failed', 'cancelled', 'superseded', 'refused', 'skipped')
                   AND pr_state = 'OPEN'
                   AND archived_at IS NULL
                   AND updated_at < now() - make_interval(mins => ? + CASE lower(status)
                       WHEN 'waiting_for_checks' THEN %d ELSE 0 END)
                   AND (attention_ack_at IS NULL OR updated_at > attention_ack_at)
                   AND NOT EXISTS (SELECT 1 FROM factory_run r
                                    WHERE r.review_id = review_status.review_id
                                      AND r.kind IN ('REVIEW', 'RECONCILE')
                                      AND r.ended_at IS NULL
                                      AND r.started_at > now() - make_interval(secs =>
                                          COALESCE(r.wall_clock_seconds, %d) + %d))
                 ORDER BY updated_at DESC, review_id
                """.formatted(CHECKS_WAIT_MARGIN, LEGACY_RUN_WALL_CLOCK_SECONDS, ACTIVE_RUN_MARGIN_SECONDS),
                stuckMinutes, "REVIEW_STUCK",
                "This review has not progressed for over " + stuckMinutes
                        + " minutes — a webhook delivery path or a worker may be down.",
                "review(s) stalled"));

        rows.addAll(perReviewRows(c, """
                SELECT workspace, slug, pr_id, updated_at FROM review_status
                 WHERE lower(status) = 'failed'
                   AND pr_state = 'OPEN'
                   AND archived_at IS NULL
                   AND (attention_ack_at IS NULL OR updated_at > attention_ack_at)
                   AND NOT EXISTS (SELECT 1 FROM review_restart r
                                    WHERE r.review_id = review_status.review_id
                                      AND r.round = review_status.run_round
                                      AND r.state IN ('scheduled', 'starting'))
                 ORDER BY updated_at DESC, review_id
                """, null, "REVIEW_FAILED",
                "This review failed. Open it for the reason, then re-run it or dismiss this.",
                "review(s) failed"));
    }

    /**
     * A run that reached the end of the pipeline having reviewed nothing, or having been cut off
     * part-way through its answer.
     *
     * <p>Not derivable from {@code findings_count = 0}, which a genuinely clean review writes too —
     * hence the dedicated column. Neither query in {@link #stoppedRows} sees it: the run completed,
     * so it is neither stalled nor failed.
     *
     * <p>The {@code status} predicate is load-bearing, not decoration. {@code degraded} is written
     * by the outcome projection alone, so it outlives the run that set it: round 2 in flight would
     * otherwise raise this row about a review happening right now, a round that later failed would
     * raise it alongside {@code REVIEW_FAILED} with stale advice, and a {@code refused} review —
     * which was never charged this round — would be told it had been.
     *
     * <p>The {@code pr_state} predicate is there because a re-run of a merged or closed pull request is refused. Without
     * it, the close itself would bring a dismissed row back: it moves {@code updated_at} (artyomsv/code-spire#777).
     */
    private void degradedReviewRows(Connection c, List<AttentionView> rows) throws SQLException {
        rows.addAll(perReviewRows(c, """
                SELECT workspace, slug, pr_id, updated_at FROM review_status
                 WHERE degraded
                   AND lower(status) = 'completed'
                   AND pr_state = 'OPEN'
                   AND archived_at IS NULL
                   AND (attention_ack_at IS NULL OR updated_at > attention_ack_at)
                 ORDER BY updated_at DESC, review_id
                """, null, "REVIEW_DEGRADED",
                "This review was charged but did not produce a usable result: the model's response "
                        + "was unparseable or cut off at its output limit. Re-run it, and if it "
                        + "repeats raise the model's output cap.",
                "review(s) produced no usable output"));
    }

    /**
     * One row per affected review, named and linked to its own detail page.
     *
     * <p>Deliberately not one aggregate row carrying a count. A failed review is a discrete event
     * about a specific record with a page to open, so collapsing several into "3 review(s) failed"
     * throws away the only thing that makes the row actionable. The flooding this originally guarded
     * against turned out to be a symptom of a defect rather than of real failures — a status
     * comparison that reported every completed review as stalled — so the guard is now a cap rather
     * than an unconditional collapse: past {@link #MAX_REVIEW_ROWS} the remainder becomes a single
     * summary row, which keeps a systemic outage from burying the configuration blockers above it.
     *
     * <p>The SQL must select newest first, with a unique tie-break: the cap keeps the first rows read, and the bell is
     * newest first, so a query read oldest first hides the newest review in the remainder.
     *
     * @param minutes bound for the stuck query's interval, or null when the SQL takes no parameter
     */
    private List<AttentionView> perReviewRows(Connection c, String sql, Integer minutes,
                                              String code, String message, String moreNoun)
            throws SQLException {
        List<AttentionView> found = new ArrayList<>();
        int total = 0;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            if (minutes != null) {
                ps.setInt(1, minutes);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    total++;
                    if (found.size() >= MAX_REVIEW_ROWS) {
                        continue;
                    }
                    String workspace = rs.getString("workspace");
                    String slug = rs.getString("slug");
                    long pr = rs.getLong("pr_id");
                    String repo = workspace + "/" + slug;
                    found.add(new AttentionView(code, Severity.WARNING, repo + "#" + pr, message,
                            "/r/" + workspace + "/" + slug + "/" + pr,
                            "/api/reviews/" + workspace + "/" + slug + "/" + pr + "/attention-ack")
                            .withSince(StoredTime.of(rs, "updated_at")));
                }
            }
        }
        int hidden = total - found.size();
        if (hidden > 0) {
            // Never silently truncate: a capped list that does not say so reads as "that is all of
            // them", which is exactly the wrong impression during a systemic outage.
            found.add(new AttentionView(code, Severity.WARNING, null,
                    hidden + " further " + moreNoun + ", not listed individually.", "/"));
        }
        return found;
    }
}
