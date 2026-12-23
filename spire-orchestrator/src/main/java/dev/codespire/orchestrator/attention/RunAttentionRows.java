package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.factory.BlockedChanges;
import dev.codespire.orchestrator.factory.PoolHealth;
import dev.codespire.orchestrator.factory.SeatSentences;
import dev.codespire.orchestrator.work.BuildStoreAttentionRows;
import dev.codespire.orchestrator.work.FactoryQueueAttentionRows;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The factory's attention rows: a refused push, a dispatch nobody can confirm, and an exhausted
 * credential pool.
 *
 * <p>One row per run in both cases, like the per-review rows and for the same reason — each is a
 * discrete fact about a specific record, and "3 run(s) refused" throws away the paths, which are the
 * only thing that makes the row actionable. Past {@link #MAX_ROWS} the remainder is one summary row,
 * so a systemic fault cannot bury the individual rows above it.
 *
 * <p><b>They clear in different ways, and the difference is deliberate.</b> A refusal is over: the
 * run finished, nothing un-refuses it, so the row clears on an operator's acknowledgement
 * ({@code factory_run.attention_ack_at}) exactly as a failed review's does — otherwise it would be
 * this panel's first permanently-lit row, against the contract that fixing the cause removes it.
 *
 * <p>An unresolved dispatch is NOT over — a paid agent may be executing right now — so it carries no
 * acknowledgement at all. Silencing it would leave that run untracked, which is the opposite of what
 * the row is for. It clears when the dispatch is resolved, or when the run's own result arrives and
 * settles the question without anyone being asked. Both of those are "fixing the cause", so the
 * panel's contract holds by a different route rather than by an exception to it.
 */
@ApplicationScoped
public class RunAttentionRows {

    static final String CODE = "RUN_PUSH_GATE_REFUSED";

    private static final int MAX_ROWS = 5;

    /** One past the cap is fetched, so the summary row knows there is more without counting it all. */
    private static final String REFUSED_SQL = """
            SELECT run_id, blocked_changes, ended_at FROM factory_run
             WHERE status = 'push_gate_refused'
               AND (attention_ack_at IS NULL OR ended_at > attention_ack_at)
             ORDER BY ended_at DESC NULLS LAST, run_id
            """ + " LIMIT " + (MAX_ROWS + 1);

    static final String UNCERTAIN_CODE = "RUN_DISPATCH_UNCERTAIN";

    /**
     * Runs whose dispatch was published and never acknowledged (FR-F10).
     *
     * <p>No acknowledgement watermark, unlike the two ledger rows, and that is the point rather than
     * an omission: this describes CURRENT state, and resolving the dispatch — or the run's own result
     * arriving — takes the row away. A row an operator could silence without deciding anything would
     * leave a run that may be executing with nothing tracking it.
     */
    private static final String UNCERTAIN_SQL = """
            SELECT run_id, COALESCE(ended_at, started_at) AS since FROM factory_run
             WHERE status = 'dispatch_uncertain'
             ORDER BY since DESC NULLS LAST, run_id
            """ + " LIMIT " + (MAX_ROWS + 1);

    static final String POOL_CODE = "HARNESS_POOL_EXHAUSTED";

    static final String SEATS_CODE = "SEATS_RESTING";

    @Inject
    FactoryQueueAttentionRows queueRows;

    @Inject
    BuildStoreAttentionRows storeRows;

    void collect(Connection c, List<AttentionView> rows) throws SQLException {
        queueRows.collect(c, rows);
        storeRows.collect(c, rows);
        collectPushGateRefusals(c, rows);
        collectUncertainDispatches(c, rows);
        collectPoolExhaustion(c, rows);
        collectRestingSeats(c, rows);
    }

    /**
     * The pool's state, as one row per key kind rather than one per member (FR-F12).
     *
     * <p>Unlike the two above, this is not a fact about a run — it is a fact about the deployment,
     * and its consequence is that no run paid by that kind can start. So it counts rather than lists,
     * and it carries no acknowledgement: a member recovering or being replaced is what removes it,
     * which is the panel's contract met by the cause going away rather than by an operator silencing it.
     *
     * <p><b>Per kind</b>, because a harness is paid only with keys of its own vendor: a spent kind
     * blocks the harnesses it pays while another kind's keys still serve theirs. The row's subject is
     * the kind, so two spent kinds are two rows, and only when every kind is spent does the message say
     * that no factory run can start.
     *
     * <p>BLOCKING rather than WARNING, on the same reasoning the spend cap's row uses: severity
     * describes impact, not fault, and while this holds every run paid by that kind is refused.
     *
     * <p>Raised only when NOTHING is selectable, never when the pool is merely under strain. A pool
     * with one rested member and three rejected ones still starts every run, so a row there would be
     * a warning about a working system — the wallpaper this panel excludes. An empty pool raises
     * nothing either: a deployment that never runs the factory should not be nagged about a feature
     * it does not use, and the dispatch refusal already names what to configure to whoever tried.
     *
     * <p>A kind with a key over its budget, or with one that waits for a check at its provider's new address, has no row
     * here: {@link ProviderKeyAttentionRows} names that key's provider, and one cause is one row. A kind
     * whose keys a provider of reviews holds has none either, for the same reason.
     * Their runs are refused all the same, so both still count when no factory run can start.
     *
     * <p>The condition comes from {@link PoolHealth}, which is also what the selector's refusal
     * reads. It used to be a third copy of the same predicate here, and the copies had already
     * drifted: this row named the permanently-refused half of a mixed pool and the dispatch refusal
     * told the same operator that everything was merely rate limited, and to retry.
     */
    private void collectPoolExhaustion(Connection c, List<AttentionView> rows) throws SQLException {
        List<String> kinds = PoolHealth.kinds(c);
        List<SpentKind> spent = new ArrayList<>();
        for (String kind : kinds) {
            PoolHealth health = PoolHealth.read(c, Optional.of(kind));
            if (health.exhausted()) {
                spent.add(new SpentKind(kind, health));
            }
        }
        boolean nothingServes = spent.size() == kinds.size();
        for (SpentKind kind : spent) {
            if (hasRow(c, kind)) {
                rows.add(new AttentionView(POOL_CODE, Severity.BLOCKING, kind.kind(),
                        poolMessage(kind, nothingServes), "/settings/ai-providers"));
            }
        }
    }

    /** Whether this kind has a {@link #POOL_CODE} row, which then speaks for each refused key of the kind. */
    static boolean hasPoolRow(Connection c, String kind) throws SQLException {
        return hasRow(c, new SpentKind(kind, PoolHealth.read(c, Optional.of(kind))));
    }

    private static boolean hasRow(Connection c, SpentKind kind) throws SQLException {
        return kind.health().exhausted() && kind.health().overBudget() == 0 && kind.health().waiting() == 0
                && !ProviderKeyAttentionRows.reviewsUseKeysOf(c, kind.kind());
    }

    /**
     * One row per harness whose every signed-in seat rests on a usage limit. It is computed on read,
     * so it clears when the first rest ends. All seats rejected is not resting: that is the per-seat
     * "Sign in again" state, and nothing returns on its own.
     */
    private void collectRestingSeats(Connection c, List<AttentionView> rows) throws SQLException {
        for (String harness : PoolHealth.seatHarnesses(c)) {
            PoolHealth health = PoolHealth.readSeats(c, harness);
            if (health.exhausted() && health.returnsAt() != null) {
                rows.add(new AttentionView(SEATS_CODE, Severity.WARNING, harness,
                        SeatSentences.seatsRestingAttention(harness, health.returnsAt()), "/usage"));
            }
        }
    }

    /** A key kind with nothing selectable, and the health that says why. */
    private record SpentKind(String kind, PoolHealth health) {
    }

    private static String poolMessage(SpentKind spent, boolean nothingServes) {
        String kind = spent.kind();
        PoolHealth health = spent.health();
        String consequence = nothingServes ? "so no factory run can start"
                : "so no run paid with " + kind + " keys can start";
        if (health.resting() == 0) {
            return "All " + health.rejected() + " " + kind + " harness credential(s) were refused by their"
                    + " provider, " + consequence + ". Nothing recovers on its own — rotating onto a"
                    + " refused key spends a request per run to rediscover it is dead. Replace the keys,"
                    + " or clear one you have fixed.";
        }
        return "Every " + kind + " harness credential is exhausted, " + consequence + ". The earliest rate"
                + " limit lifts at " + health.returnsAt() + "." + health.permanentlyLostHalf();
    }

    private void collectPushGateRefusals(Connection c, List<AttentionView> rows) throws SQLException {
        int total = 0;
        int listed = 0;
        try (PreparedStatement ps = c.prepareStatement(REFUSED_SQL); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                total++;
                if (listed >= MAX_ROWS) {
                    continue;
                }
                listed++;
                String runId = rs.getString("run_id");
                // WITH the kind, which is the whole point of the column: "ci.yml was blocked"
                // does not say whether the factory edited that workflow or deleted it, and after
                // M2 dispatches agents at real findings that is the difference between a bad fix
                // and an attempt to remove what reviews the fix.
                String paths = BlockedChanges.describe(rs.getString("blocked_changes"));
                // The action is a UI route by the panel's contract; there is no run page yet, so it
                // is the dashboard root — the message carries the run id and the paths.
                // The gate judges the branch's cumulative tree, so a refusal can follow checkpoints
                // that were already pushed: the refused change was not delivered, but "nothing
                // reached the remote" would be false for every run that pushed before it tripped.
                rows.add(new AttentionView(CODE, Severity.WARNING, runId,
                        "The push gate refused run " + runId + ": it changed " + paths
                                + ". That change was not pushed; checkpoints this run pushed earlier may "
                                + "already be on its branch. Read the paths, then acknowledge this.",
                        "/",
                        RunAttentionLinks.dismissRefusedPush(runId))
                        .withSince(StoredTime.of(rs, "ended_at")));
            }
        }
        if (total > listed) {
            rows.add(new AttentionView(CODE, Severity.WARNING, null,
                    "Further run(s) refused at the push gate, not listed individually.", "/"));
        }
    }

    /**
     * A dispatch nobody can confirm, which only an operator or the run itself can settle.
     *
     * <p>Named individually because the resolution is per run and needs a person to look: at the
     * topic, at the worker's log, or at the forge for a branch. A count would tell an operator that
     * something is unresolved without telling them what to resolve.
     */
    private void collectUncertainDispatches(Connection c, List<AttentionView> rows) throws SQLException {
        int total = 0;
        int listed = 0;
        try (PreparedStatement ps = c.prepareStatement(UNCERTAIN_SQL); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                total++;
                if (listed >= MAX_ROWS) {
                    continue;
                }
                listed++;
                String runId = rs.getString("run_id");
                // NOT dismissable, unlike the gate-refusal row above. That one describes something
                // already over, which an operator reads and acknowledges; this one describes a run
                // that may be executing right now, and silencing it would leave that untracked.
                // Resolving the dispatch is what removes it, which is the panel's own contract.
                rows.add(new AttentionView(UNCERTAIN_CODE, Severity.WARNING, runId,
                        "Run " + runId + " was dispatched and never acknowledged, so whether"
                                + " it is running is unknown. It will NOT be retried on its own — retrying a"
                                + " run that did start puts a second agent on the same branch and pays for"
                                + " the model twice. If it started, its own result clears this. Otherwise"
                                + " POST {\"neverRan\": true} to /api/runs/" + runId + "/dispatch-resolution"
                                + " and then retry the original request.",
                        "/").withSince(StoredTime.of(rs, "since")));
            }
        }
        if (total > listed) {
            rows.add(new AttentionView(UNCERTAIN_CODE, Severity.WARNING, null,
                    "Further run(s) with an unacknowledged dispatch, not listed individually.", "/"));
        }
    }
}
