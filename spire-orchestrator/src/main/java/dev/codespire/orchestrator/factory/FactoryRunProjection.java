package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunIds;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.work.HarnessPayer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.orchestrator.web.PageParams;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;

/**
 * The {@code factory_run} read model.
 *
 * <p>Two rules that are not obvious. A gate refusal is {@code push_gate_refused}, never
 * {@code failed}: the run did correct work that was deliberately not delivered, and a status saying
 * otherwise sends an operator hunting for a bug that does not exist. And every write is
 * idempotent on redelivery — a result reaches this projection through a channel that acks on
 * receipt, so the same {@code RunFinished} can arrive twice, and the second must change nothing.
 */
@ApplicationScoped
public class FactoryRunProjection {

    private static final Logger LOG = Logger.getLogger(FactoryRunProjection.class);

    static final String QUEUED = "queued";

    static final String RUNNING = "running";

    static final String AWAITING_DELIVERY = "awaiting_delivery";

    static final String SUCCEEDED = "succeeded";

    static final String FAILED = "failed";

    static final String PUSH_GATE_REFUSED = "push_gate_refused";

    /**
     * The command was published and the broker never acknowledged it, so nobody knows if it landed.
     *
     * <p>Not {@link #FAILED}. A failed dispatch is re-armable by {@link #queued}, which is right when
     * the record never left and expensive when it did — the operator's identical retry publishes a
     * second command, and if the first one landed after all, two agents work the same branch and the
     * model is paid twice. An elapsed acknowledgement says nothing about the record, so recording it
     * as a definite miss was a guess made in the direction that costs money.
     *
     * <p><b>Live, not terminal.</b> If the record did land, that run's own {@code RunStarted} is on
     * its way, and a result only applies to a live row — so making this terminal would drop the
     * result of a run that really is executing, which is the exact thing being uncertain about.
     * Reality resolves most of these with nobody being asked; the operator's resolution is for the
     * ones where nothing ever arrives.
     */
    static final String DISPATCH_UNCERTAIN = "dispatch_uncertain";

    /**
     * An operator stopped this run, so it is not a failure.
     *
     * <p>Reserved in the V43 status set at M0 and written by nothing until now: every cancelled run
     * was projected {@link #FAILED}, which tells the operator who pressed the button that the thing
     * they stopped broke. The worker already goes to the trouble of recording the cancellation
     * separately from acting on it, precisely so the killed agent's non-zero exit is not read as a
     * fault — and then the projection discarded that distinction one layer up.
     *
     * <p>The same argument as {@link #PUSH_GATE_REFUSED}, only stronger: there the run did correct
     * work that was deliberately not delivered, here the operator IS the cause. The cause is still
     * stored beside it, so the row says both what happened and who ended it.
     */
    static final String CANCELLED = "cancelled";

    /**
     * Finished, and there was nothing to deliver: the agent exited cleanly and committed nothing.
     *
     * <p>A status rather than a failure, for the reason {@link #PUSH_GATE_REFUSED} is one. The run
     * did what it was asked; calling it failed sends an operator hunting for a bug that does not
     * exist. It used to be written as {@link #SUCCEEDED}, indistinguishable in the list from a run
     * whose branch is on the remote.
     */
    static final String DELIVERED_NOTHING = "delivered_nothing";

    /**
     * The work is on the branch, and the agent's own outcome was never observed.
     *
     * <p>It overran its wall clock, or the runtime could not read its exit — and the publisher had
     * already pushed. Neither neighbouring status tells the truth: {@link #FAILED} hides a branch
     * that really is on the remote, and {@link #SUCCEEDED} asserts a clean delivery for a run whose
     * agent was killed mid-thought, so a half-written change reviews like a finished one.
     *
     * <p>Terminal, and not retryable — retrying puts a second agent on the branch the first may
     * still be holding.
     */
    static final String DELIVERED_UNFINISHED = "delivered_unfinished";

    /** The one failure cause a retried {@link #queued} re-arms — see {@link #dispatchFailed}. */
    static final String DISPATCH_FAILED = "DISPATCH_FAILED";

    /**
     * Every status a row may hold, for a caller that has to VALIDATE one rather than write one.
     *
     * <p>Listed here so the runs endpoint can refuse an unknown filter value instead of silently
     * returning everything. A mistyped status that answers "all runs" reads as "nothing is stuck",
     * which is the most dangerous possible answer to the question that page is opened to ask.
     *
     * <p>Hand-maintained, and {@code FactoryRunStatusesAreCompleteTest} DERIVES the same set by
     * reflecting over the constants above rather than trusting this line. A tenth status added
     * without a tenth entry here would otherwise be unfilterable and nothing would notice.
     */
    public static final Set<String> STATUSES = Set.of(QUEUED, RUNNING, SUCCEEDED, FAILED,
            PUSH_GATE_REFUSED, DISPATCH_UNCERTAIN, CANCELLED, DELIVERED_NOTHING,
            DELIVERED_UNFINISHED, AWAITING_DELIVERY);

    /** The harness this run was dispatched on, or empty when the row cannot be read. */
    public Optional<String> harnessOf(String runId) {
        return RunHarnessRead.of(dataSource, runId);
    }

    /**
     * The model this run was dispatched with, or empty when the row cannot be read.
     *
     * <p>Read from the run's own row rather than carried on the result, because the result is
     * emitted by the worker and the model is the ORCHESTRATOR's fact: it chose it at dispatch,
     * and a worker echoing it back would let the two disagree with nothing to say which is right.
     */
    public Optional<String> modelOf(String runId) {
        String sql = "SELECT model FROM factory_run WHERE run_id = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString("model")) : Optional.empty();
            }
        } catch (SQLException e) {
            // Empty, not a throw: the caller is recording a charge for money already spent, and
            // a throw here would dead-letter the result and lose the run's outcome as well.
            LOG.errorf(e, "run %s: its model could not be read for the charge ledger", runId);
            return Optional.empty();
        }
    }

    /**
     * Which pool member this run was dispatched with, or empty when the row names none.
     *
     * <p>Empty for a run dispatched before the pool existed, and for a row that cannot be read.
     * The caller must treat both the same way and mark nothing: guessing a member here would take
     * a working key out of rotation on the strength of a run that never used it.
     */
    /**
     * How a run paid: {@code API_KEY} or {@code SUBSCRIPTION}, empty for a run this deployment never
     * queued. Unlike the credential, a re-arm cannot clear it.
     *
     * @throws IllegalStateException when the row cannot be read. Not "empty": an unreadable row read as
     *     an API key would price a subscription run at a key's rates.
     */
    public Optional<String> paidByOf(String runId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT paid_by FROM factory_run WHERE run_id = ?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString("paid_by")) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("How run " + runId + " paid could not be read", e);
        }
    }

    /**
     * What this run was dispatched to do, empty for a run this deployment never queued.
     *
     * @throws IllegalStateException when the row cannot be read. Not "empty": an unreadable specification
     *     run read as a build would charge its spend to the wrong capability.
     */
    public Optional<RunKind> kindOf(String runId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT kind FROM factory_run WHERE run_id = ?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(RunKind.valueOf(rs.getString("kind"))) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("What run " + runId + " was dispatched to do could not be read", e);
        }
    }

    /**
     * Which review call a review run answers, read from its row (harness reviews, step 4): a {@code RunFailed} carries
     * no binding, and a {@code RunReviewArtifact}'s must equal this one. Empty for a run that is not a review run.
     */
    public Optional<dev.codespire.contract.review.ReviewRunBinding> reviewBindingOf(String runId) {
        String sql = "SELECT review_id, kind, review_pr_id, base_commit, review_call_slot, review_round"
                + " FROM factory_run WHERE run_id = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !RunKind.valueOf(rs.getString("kind")).isReview()) return Optional.empty();
                return Optional.of(new dev.codespire.contract.review.ReviewRunBinding(rs.getString("review_id"),
                        dev.codespire.contract.review.ReviewRunBinding.Kind.valueOf(rs.getString("kind")),
                        rs.getLong("review_pr_id"), rs.getString("base_commit"), rs.getString("review_call_slot"),
                        rs.getInt("review_round")));
            }
        } catch (SQLException e) {
            // A throw, as kindOf: an unreadable review row read as "not a review run" would charge it as a run.
            throw new IllegalStateException("Which review call run " + runId + " answers could not be read", e);
        }
    }

    /**
     * The live review runs of one review (harness reviews, step 4), for a cancel: every one, or only those of round
     * {@code upToRound} or earlier when it is not null (a supersede ends a round, never a commit, which a forced re-run
     * keeps). Live by the same rule a result projects by, so a run whose dispatch is still unresolved is cancelled too and
     * never starts. A factory run of the same review (a fix) is never returned. A reply run ({@code FOLLOWUP}) answers a
     * thread, not a round, so a supersede never returns it; a close does (harness reviews, step 7).
     */
    public List<String> liveReviewRuns(String reviewId, Integer upToRound) {
        String sql = "SELECT run_id FROM factory_run WHERE review_id = ? AND kind IN ('REVIEW', 'RECONCILE', 'FOLLOWUP')"
                + " AND (CAST(? AS INT) IS NULL OR (review_round <= ? AND kind <> 'FOLLOWUP')) AND " + LIVE;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, reviewId);
            ps.setObject(2, upToRound, java.sql.Types.INTEGER);
            ps.setObject(3, upToRound, java.sql.Types.INTEGER);
            try (ResultSet rs = ps.executeQuery()) {
                List<String> runIds = new ArrayList<>();
                while (rs.next()) {
                    runIds.add(rs.getString(1));
                }
                return runIds;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The live review runs of " + reviewId + " could not be read", e);
        }
    }

    /**
     * A review run of {@code reviewId} already recorded for {@code callSlot}, in any status (harness reviews, step 7): a
     * reply's slot is its thread and turn, so a second prepare of one turn, after a push changed the head the run id
     * carries, finds the first run here and sends none. A throw on a failed read: a guessed "none" would fund twice.
     */
    public Optional<String> reviewRunWithSlot(String reviewId, String callSlot) {
        String sql = "SELECT run_id FROM factory_run WHERE review_id = ? AND review_call_slot = ?"
                + " AND kind IN ('REVIEW', 'RECONCILE', 'FOLLOWUP') ORDER BY started_at LIMIT 1";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, reviewId);
            ps.setString(2, callSlot);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The review runs of " + reviewId + " for call " + callSlot
                    + " could not be read", e);
        }
    }

    public Optional<UUID> harnessCredentialOf(String runId) {
        String sql = "SELECT harness_credential_id FROM factory_run WHERE run_id = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.ofNullable(rs.getObject("harness_credential_id", UUID.class))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            LOG.errorf(e, "run %s: its harness credential could not be read", runId);
            return Optional.empty();
        }
    }

    /**
     * What the read model knows about one run.
     *
     * @param unitId the sandbox's own id, null until the worker creates one. The route to a unit
     *               kept for inspection — the container label was the documented workaround
     *               precisely because this used to be discarded.
     * @param failure the same failure in words and in parts, null for a run with no failure cause
     * @param reviewRound the round of the review this run answers, null for a run that is no review run
     */
    public record RunView(String runId, String status, String pushedRef,
                          List<RunResult.BlockedChange> blocked,
                          String failureCause, String failureDetail, String unitId,
                          String prUrl, String prError, Instant agentStartedAt,
                          String kind, String harness, String model, String credentialLabel, String credentialType,
                          String credentialAuthMode, String providerType,
                          String workspace, String slug, String subject, int attempt,
                          String baseBranch, String baseCommit, String branch, String pushedAs,
                          String reviewId, String findingRef, String taskSummary,
                          Instant startedAt, Instant endedAt, RunCost cost, RunSpend spend, RunPublication publication,
                          RunFailure failure, Integer reviewRound) {
    }

    /**
     * Held-build facts, distinct from a remote push and from a completed work item. {@code stepIndex} is the plan step the
     * run built (0-based) and {@code stepTotal} the item's plan length, both null for a build that is no plan step (§6.9).
     * {@code heldIn} is {@code DISK} or {@code STORE}, null while the build is not finished. {@code heldWhy} is one word for
     * why it is on a disk although a build store was selected, and null when none was.
     */
    public record RunPublication(String workItemId,String checkpointHead,Instant readyAt,Long activeWallSeconds,Integer stepIndex,Integer stepTotal,
                                 String heldIn,String heldWhy) {}

    /**
     * One row of the runs list — a LIST shape, deliberately not {@link RunView}.
     *
     * <p>That record answers "what happened to this one run" and is the detail endpoint's wire
     * contract; this answers "what is going on". Adding components to the detail record to serve a
     * list would change a shipped wire shape for a reader that does not want them, and would drag
     * the blocked-change list into a page that renders fifty rows.
     *
     * @param reviewId set for a fix and for a review run ({@code REVIEW}, {@code RECONCILE},
     *     {@code FOLLOWUP}); {@code findingRef} set for a fix only. Both null for every other kind:
     *     V107's CHECK refuses any other row that names either, and this read must not invent them
     *     back: a blank here would render as a broken join rather than as "this run had no review"
     * @param cost unknown until the charge lands, and unknown forever if the model could not be
     *     priced. Never zero for either — see {@link RunCost}
     * @param prUrl and {@code prError} — what came of proposing the branch. A run that pushed and
     *     could not be proposed stays {@code succeeded}, because the work IS on the remote, so
     *     without these two the list shows the same row either way and the missing delivery step is
     *     discoverable only in SQL or a server log. Both null on a fix run, which proposes nothing,
     *     and on a run that pushed nothing
     */
    public record RunListEntry(String runId, String status, String kind, String harness,
                               String model, String branch, String pushedRef, String reviewId,
                               String findingRef, String failureCause, Instant startedAt,
                               Instant endedAt, RunCost cost, String prUrl, String prError,
                               Instant agentStartedAt, RunPublication publication, RunCost listCost) {
    }

    /**
     * What to list. Every field null means "no filter", which is the default page.
     *
     * <p>A record rather than four parameters for the naming and for putting the {@code limit}
     * invariant in one place. <b>It does NOT remove the transposition hazard</b>, which an earlier
     * version of this javadoc claimed: a canonical constructor is positional, so the call site can
     * still swap two Strings. What actually polices that is
     * {@code FactoryRunListTest.eachFilterNarrowsRatherThanAnsweringEverything}, which asserts each
     * filter separately against rows differing on the other two — swap two at the call site and it
     * turns red.
     *
     * @param page which rows; {@link PageParams} holds the bounds every list shares
     */
    public record RunFilter(String status, String kind, String reviewId, PageParams page) {

        public RunFilter {
            Objects.requireNonNull(page, "page");
        }
    }

    /**
     * The runs list, newest first.
     *
     * <p><b>The cost is joined in SQL rather than fetched per row.</b> A per-row lookup over a
     * fifty-row page is fifty round trips for a column, and the aggregate has to be computed
     * server-side anyway to stay unknown-aware: {@code SUM} skips NULL, so the count of null lines
     * is what distinguishes "cost nothing" from "nobody knows what it cost".
     *
     * <p>Ordered by {@code started_at DESC} with the run id as a tiebreak, so two runs dispatched in
     * the same millisecond order deterministically rather than arbitrarily.
     */
    public List<RunListEntry> list(RunFilter filter) {
        return page(filter).items();
    }

    /**
     * One page of the runs list: its rows, how many runs the filter selects, and runs per status over every run.
     *
     * <p>The page of ids is read first and only those runs are summed from the ledger, so a page costs its own rows,
     * not the table's. The three reads are separate statements; a run that changes between them is put right by the
     * row frame its change sends.
     */
    public ListPage<RunListEntry> page(RunFilter filter) {
        try (Connection c = dataSource.getConnection()) {
            List<String> ids = pageIds(c, filter);
            long total = count(c, filter);
            return new ListPage<>(rowsOf(c, ids), total, filter.page().offset(), filter.page().limit(), statusCounts(c));
        } catch (SQLException e) {
            throw new IllegalStateException("could not list factory runs", e);
        }
    }

    /** The push shares the page's query and mapper, including unknown-aware cost. */
    public Optional<RunListEntry> listOne(String runId) {
        try (Connection c = dataSource.getConnection()) {
            return rowsOf(c, List.of(runId)).stream().findFirst();
        } catch (SQLException e) {
            throw new IllegalStateException("could not read factory run " + runId, e);
        }
    }

    /**
     * One fixed filter: a null value matches every run, so the SQL text never changes with the request. A text block
     * drops its leading indent, so the space before WHERE is the caller's.
     */
    private static final String FILTER = """
             WHERE (CAST(? AS text) IS NULL OR r.status = ?)
               AND (CAST(? AS text) IS NULL OR r.kind = ?)
               AND (CAST(? AS text) IS NULL OR r.review_id = ?)""";
    private static final String PAGE_IDS_SQL = "SELECT r.run_id FROM factory_run r " + FILTER
            + " ORDER BY r.started_at DESC, r.run_id DESC LIMIT ? OFFSET ?";
    private static final String COUNT_SQL = "SELECT count(*) FROM factory_run r " + FILTER;

    private static List<String> pageIds(Connection c, RunFilter filter) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(PAGE_IDS_SQL)) {
            int next = bind(ps, filter);
            ps.setInt(next, filter.page().limit());
            ps.setInt(next + 1, filter.page().offset());
            List<String> ids = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getString(1));
                }
            }
            return ids;
        }
    }

    private static long count(Connection c, RunFilter filter) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(COUNT_SQL)) {
            bind(ps, filter);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** Runs per status over every run, whatever the filter. */
    private static Map<String, Long> statusCounts(Connection c) throws SQLException {
        Map<String, Long> counts = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT status, count(*) FROM factory_run GROUP BY status");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                counts.put(rs.getString(1), rs.getLong(2));
            }
        }
        return counts;
    }

    /** Binds each filter value twice, for the null test and the match; returns the next parameter index. */
    private static int bind(PreparedStatement ps, RunFilter filter) throws SQLException {
        String[] values = {filter.status(), filter.kind(), filter.reviewId()};
        int next = 1;
        for (String value : values) {
            ps.setString(next++, value);
            ps.setString(next++, value);
        }
        return next;
    }

    /** These runs' list rows, in the order given. */
    private List<RunListEntry> rowsOf(Connection c, List<String> runIds) throws SQLException {
        if (runIds.isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("""
                SELECT r.run_id, r.status, r.kind, r.harness, r.model, r.branch,
                       r.pushed_ref, r.review_id, r.finding_ref, r.failure_cause,
                       r.started_at, r.ended_at, r.pr_url, r.pr_error, r.agent_started_at,
                       r.work_item_id, r.checkpoint_head, r.work_ready_at, r.active_wall_seconds,
                       r.step_index, w.step_total, r.held_in, r.held_why, r.asked_store_id,
                       charge.priced_millicents, charge.unpriced_lines, charge.line_count,
                       charge.seat_lines, charge.unlisted_lines, charge.list_cost
                  FROM factory_run r
                 CROSS JOIN LATERAL (
                        SELECT SUM(c.cost_millicents) AS priced_millicents,
                               COUNT(*) FILTER (WHERE c.cost_millicents IS NULL) AS unpriced_lines,
                               COUNT(*) AS line_count,
                """ + RunSpendReader.SEAT_COLUMNS + """
                          FROM llm_charge c
                         -- archived_at filtered like every other llm_charge read
                         -- (ReviewProjection does it in four places). NOTHING writes the column
                         -- today -- V32 reserves it for a future purge -- so this predicate is
                         -- inert right now and looks dead. It is here because the day purge lands,
                         -- this page would total lines every other cost surface excludes, and the
                         -- two would disagree about what one run cost.
                         WHERE
                """ + RunSpendReader.CHARGES_OF_RUN + """
                  ) charge
                  LEFT JOIN work_item w ON w.id = r.work_item_id
                 WHERE r.run_id = ANY(?)
                """);
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            ps.setArray(1, c.createArrayOf("text", runIds.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                Map<String, RunListEntry> rows = new HashMap<>();
                while (rs.next()) {
                    rows.put(rs.getString("run_id"), new RunListEntry(rs.getString("run_id"), rs.getString("status"),
                            rs.getString("kind"), rs.getString("harness"), rs.getString("model"),
                            rs.getString("branch"), rs.getString("pushed_ref"),
                            rs.getString("review_id"), rs.getString("finding_ref"),
                            rs.getString("failure_cause"), instant(rs, "started_at"),
                            instant(rs, "ended_at"), costOf(rs), rs.getString("pr_url"),
                            rs.getString("pr_error"), instant(rs, "agent_started_at"), RunPlaces.publicationOf(rs),
                            RunSpendReader.listCost(rs.getLong("seat_lines"), rs.getLong("unlisted_lines"),
                                    rs.getLong("list_cost"))));
                }
                return runIds.stream().filter(rows::containsKey).map(rows::get).toList();
            }
        }
    }

    /**
     * A run costs what its priced lines came to, and only when EVERY line is priced.
     *
     * <p>Three ways to be unknown and they all arrive here as the same answer: no charge row at all
     * (the run has not finished, or reported no usage), or at least one line the pricer could not
     * value. The last is the one a plain {@code SUM} hides — it skips NULL and returns the priced
     * remainder, which is a number that looks like a total and is not one.
     */
    private static RunCost costOf(ResultSet rs) throws SQLException {
        long lines = rs.getLong("line_count");
        // Read IMMEDIATELY, and into a local. wasNull() describes the last column read, so the
        // previous shape was correct only because it sat to the left of another getLong in the
        // same short-circuit expression -- a correctness that depends on operand order, which any
        // reordering-for-readability would have silently broken.
        boolean noChargeRows = rs.wasNull();
        if (noChargeRows) {
            return RunCost.unknown();
        }
        // The ordinary "no charge yet": the LATERAL aggregate has no GROUP BY, so it answers one row with a
        // count of 0 for a run that has none, never an absent row.
        if (lines == 0) {
            return RunCost.unknown();
        }
        if (rs.getLong("unpriced_lines") > 0) {
            return RunCost.unknown();
        }
        long priced = rs.getLong("priced_millicents");
        // Defensive for the same reason: with line_count > 0 and no unpriced lines, every summed
        // value is non-null, so SUM cannot be. Neither of these two can be tested through list().
        return rs.wasNull() ? RunCost.unknown() : RunCost.of(priced);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }

    @Inject
    DataSource dataSource;

    /**
     * What a queued row is made of — the dispatch's own inputs, before any result.
     *
     * @param harnessCredentialId which pool member this run was dispatched with. Recorded so a
     *                            credential failure can mark the right member dead, and so the run's
     *                            charges are attributable to the key that paid for them.
     *                            Deliberately NOT part of the re-arm comparison: a retry may
     *                            legitimately draw a different member, which is the rotation working
     *                            rather than a different request.
     * @param paidBy              {@code API_KEY} or {@code SUBSCRIPTION}: how the run pays, which decides
     *                            how it is charged. Kept apart from the credential because a re-arm
     *                            can clear that and must not change this (M3.5 part F).
     * @param stepIndex           which plan step this run builds (0-based), or null for a run that is
     *                            not a plan step (A18). Part of the re-arm comparison, like the kind.
     * @param review              the review call a review run answers (harness reviews, step 4), or null
     *                            for any other kind. Set only through {@link #asReviewFor}; V107 refuses
     *                            a review row without its slot and pull request, and any other row with them.
     * @param credentialVersion   which secret of the credential the run was given ({@code PoolMember.secretVersion}),
     *                            so its refusal is never read as one of a secret entered since. Null when not known.
     *                            Like the credential, not part of the re-arm comparison: when either differs,
     *                            both are cleared, until the run's start names the pair that ran.
     */
    public record QueuedRun(String runId, String harness, String model, String baseBranch,
                            String baseCommit, String branch, String pushedAs,
                            UUID harnessCredentialId, String kind, String reviewId,
                            String findingRef, String commentId, String paidBy, Integer stepIndex,
                            dev.codespire.contract.review.ReviewRunBinding review, Long wallClockSeconds,
                            Integer credentialVersion) {

        public QueuedRun {
            paidBy = dev.codespire.contract.work.PayWith.normalise(paidBy);
        }

        /** Without a recorded wall clock: every run but a review run (review quality increment 6c). */
        public QueuedRun(String runId, String harness, String model, String baseBranch,
                         String baseCommit, String branch, String pushedAs,
                         UUID harnessCredentialId, String kind, String reviewId,
                         String findingRef, String commentId, String paidBy, Integer stepIndex,
                         dev.codespire.contract.review.ReviewRunBinding review) {
            this(runId, harness, model, baseBranch, baseCommit, branch, pushedAs, harnessCredentialId, kind, reviewId,
                    findingRef, commentId, paidBy, stepIndex, review, null, null);
        }

        /** The same row with the version of the secret its command carries. */
        public QueuedRun withCredentialVersion(Integer version) {
            return new QueuedRun(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, kind, reviewId, findingRef, commentId, paidBy, stepIndex, review,
                    wallClockSeconds, version);
        }

        /**
         * The same row with the wall clock its command was given, so REVIEW_STUCK waits for that run's own allowance
         * (review of PR #495).
         */
        public QueuedRun withWallClock(long seconds) {
            return new QueuedRun(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, kind, reviewId, findingRef, commentId, paidBy, stepIndex, review, seconds,
                    credentialVersion);
        }

        /** A run that answers no review call. */
        public QueuedRun(String runId, String harness, String model, String baseBranch,
                         String baseCommit, String branch, String pushedAs,
                         UUID harnessCredentialId, String kind, String reviewId,
                         String findingRef, String commentId, String paidBy, Integer stepIndex) {
            this(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, kind, reviewId, findingRef, commentId, paidBy, stepIndex, null);
        }

        /** A run that is not a plan step. */
        public QueuedRun(String runId, String harness, String model, String baseBranch,
                         String baseCommit, String branch, String pushedAs,
                         UUID harnessCredentialId, String kind, String reviewId,
                         String findingRef, String commentId, String paidBy) {
            this(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, kind, reviewId, findingRef, commentId, paidBy, null);
        }

        /** Every run before M3.5 part F paid with an API key. */
        public QueuedRun(String runId, String harness, String model, String baseBranch,
                         String baseCommit, String branch, String pushedAs,
                         UUID harnessCredentialId, String kind, String reviewId,
                         String findingRef, String commentId) {
            this(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, kind, reviewId, findingRef, commentId, null, null);
        }

        /** The same row, paid by a signed-in subscription seat. */
        public QueuedRun paidBySubscription() {
            return new QueuedRun(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, kind, reviewId, findingRef, commentId,
                    dev.codespire.contract.work.PayWith.SUBSCRIPTION, stepIndex, review, wallClockSeconds,
                    credentialVersion);
        }

        /**
         * The same row, dispatched as another kind of run: a specification or plan run (M4).
         *
         * <p>A wither for the reason {@link #asFixFor} gives. FIX goes through that one instead, because a
         * fix must name the review, the finding and the comment, which V54 and V56 refuse it without.
         */
        public QueuedRun ofKind(RunKind runKind) {
            if (runKind == RunKind.FIX) {
                throw new IllegalArgumentException("a fix run is recorded through asFixFor, which names "
                        + "the review, the finding and the comment it fixes");
            }
            if (runKind.isReview()) {
                throw new IllegalArgumentException("a review run is recorded through asReviewFor, which names "
                        + "the review call it answers");
            }
            return new QueuedRun(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, runKind.name(), reviewId, findingRef, commentId, paidBy, stepIndex, review,
                    wallClockSeconds, credentialVersion);
        }

        /** The same row, recorded as a review run answering {@code binding} (harness reviews, step 4). */
        public QueuedRun asReviewFor(dev.codespire.contract.review.ReviewRunBinding binding) {
            // The base commit IS the reviewed head, so the row cannot name one head and the binding another.
            return new QueuedRun(runId, harness, model, baseBranch, binding.commit(), branch, pushedAs,
                    harnessCredentialId, binding.kind().name(), binding.reviewId(), null, null, paidBy, stepIndex,
                    binding, wallClockSeconds, credentialVersion);
        }

        /** The same row, recorded as building plan step {@code step} (0-based). */
        public QueuedRun atStep(int step) {
            if (step < 0) {
                throw new IllegalArgumentException("a plan step is 0-based, so " + step + " names none");
            }
            return new QueuedRun(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, kind, reviewId, findingRef, commentId, paidBy, step, review, wallClockSeconds,
                    credentialVersion);
        }

        /** A build run: what every dispatch was before M2, and what the REST endpoint still sends. */
        public QueuedRun(String runId, String harness, String model, String baseBranch,
                         String baseCommit, String branch, String pushedAs,
                         UUID harnessCredentialId) {
            this(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, RunKind.BUILD.name(), null, null, null);
        }

        /**
         * The same row, recorded as a fix for one finding (FR-F32).
         *
         * <p>A wither because adding components to a record leaves every shorter constructor
         * valid — so a rebuild site keeps compiling while silently dropping them, which is the
         * trap this repository records. Enumerating them once here is what it does instead.
         *
         * <p>V54 refuses a FIX row that names neither, and refuses a non-FIX row that names
         * either, so a caller cannot half-apply this. V56 adds the third: a FIX row must name
         * the comment as well, so a row the cap counts can never be one the claim cannot see.
         *
         * @param commentId the comment that asked, and the claim that stops it buying twice. Not
         *     optional: without it a redelivered command derives a HIGHER attempt through
         *     {@code nextAttempt} — which counts the row the first delivery wrote — so it derives a
         *     different run id and sails past the {@code ON CONFLICT (run_id)} guard that catches
         *     every other duplicate. The numbering defeats the one mechanism that would have
         *     stopped it, which is why the claim is a column of its own
         */
        public QueuedRun asFixFor(String reviewId, String findingRef, String commentId) {
            // Refused here rather than one layer away as a constraint violation, which is the same
            // argument ExecuteRun's compact constructor makes. isBlank rather than isEmpty because
            // V54 uses btrim(...) <> '' -- matching it exactly is what keeps the two from drifting.
            if (reviewId == null || reviewId.isBlank() || findingRef == null || findingRef.isBlank()) {
                throw new IllegalArgumentException("a fix run must name the review and the finding "
                        + "it fixes, or neither cap can count it");
            }
            if (commentId == null || commentId.isBlank()) {
                throw new IllegalArgumentException("a fix run must name the comment that asked for "
                        + "it, or a redelivery of that comment buys a second run with no symptom");
            }
            return new QueuedRun(runId, harness, model, baseBranch, baseCommit, branch, pushedAs,
                    harnessCredentialId, RunKind.FIX.name(), reviewId, findingRef, commentId, paidBy, stepIndex, null,
                    wallClockSeconds, credentialVersion);
        }
    }

    /**
     * A row is still "live" — a result may project onto it — while queued, running, or awaiting a
     * dispatch resolution, and also while it carries EITHER dispatch failure cause.
     *
     * <p>All four cases share one fact: the real {@code RunStarted} may still be on its way. A
     * dispatch failure means the broker did not acknowledge, not that the record was lost, and the
     * worker consumes one command at a time, so a result routinely arrives after the row was marked.
     * A result correcting such a row clears the failure it superseded.
     *
     * <p><b>{@code DISPATCH_UNCERTAIN} belongs here, and leaving it out was a defect.</b> An operator
     * resolving "the run did start" wrote that cause — and the row then stopped accepting the very
     * result they had just asserted was coming, so the branch reached the remote with no row pointing
     * at it. The asymmetry gave it away: resolving "it never ran" left the row live, so the answer
     * that ASSERTS a run is executing was the one that discarded its outcome.
     *
     * <p>Being live is not being re-armable. {@link #queued} re-arms on its own guard, which names
     * {@code DISPATCH_FAILED} alone, so admitting the uncertain cause here publishes nothing.
     */
    private static final String LIVE = "(status IN ('" + QUEUED + "', '" + RUNNING + "', '"
            + DISPATCH_UNCERTAIN + "', '" + AWAITING_DELIVERY + "') "
            + "OR (status = '" + FAILED + "' AND failure_cause IN ('" + DISPATCH_FAILED + "', '"
            + RunFailureCause.DISPATCH_UNCERTAIN.name() + "')))";

    /**
     * A queued row, written BEFORE the command is dispatched so a run can never exist unrecorded.
     *
     * <p>Idempotent on the run id, with one deliberate exception: a row whose dispatch the broker
     * never acknowledged ({@link #DISPATCH_FAILED}) is re-armed to queued — and ONLY by the identical
     * request. "Never acknowledged" means the first command may well have landed and be the one
     * that runs; the worker's claim then drops the retry. A re-arm that took the retry's parameters
     * would leave that first run's result on a row describing a different base commit, model or
     * account. A differing retry therefore matches no row here and is refused by the caller. Any
     * other existing row is left alone — a succeeded or refused run must not be reopened.
     *
     * <p>An uncertain dispatch is NOT re-armed, and that is the fail-closed half: the guard below
     * names {@link #DISPATCH_FAILED} alone, so a row whose command may already be on the topic is
     * refused rather than published a second time.
     *
     * @return whether a row was written or re-armed. {@code false} means the run already exists in
     *     a state this must not overwrite (queued, running, awaiting a dispatch resolution, or
     *     finished either way) — the caller must refuse rather than dispatch, because the claim
     *     store would then drop the command as a redelivery and the operator would hold a 201 for a
     *     run that never runs.
     */
    /**
     * @param taskSummary one bounded line saying what the run is for, or null when there is none.
     *     A SEPARATE parameter rather than a component of {@link QueuedRun}: that record has a
     *     shorter convenience constructor, so a new component would stay compiling at both call
     *     sites while silently arriving null — the exact shape CLAUDE.md records as having dropped
     *     a wire field at every rebuild site. A missing argument is a compile error instead.
     */
    public Optional<UUID> repositoryIdOf(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT repository_id FROM factory_run WHERE run_id = ?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getObject(1, UUID.class)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read run repository", e);
        }
    }

    public boolean queued(QueuedRun row, String taskSummary, UUID repositoryId) {
        boolean changed;
        try (Connection c = dataSource.getConnection()) {
            changed = queued(new QueuedIn(c, row, taskSummary, repositoryId));
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to record run " + row.runId(), e);
        }
        if (changed) push(row.runId());
        return changed;
    }

    /**
     * The same write on the caller's connection, inside its transaction: a harness review run is admitted under a lock
     * its cancellation shares, so the row and the check that allowed it commit together (ADR-050). The caller announces
     * the row with {@link #queuedCommitted} once its transaction has committed; a push before the commit would show a
     * row that may yet be rolled back.
     */
    public boolean queued(QueuedIn write) throws SQLException {
        QueuedRun row = write.row();
        String runId = row.runId();
        String harness = row.harness();
        String model = row.model();
        String baseBranch = row.baseBranch();
        String baseCommit = row.baseCommit();
        String branch = row.branch();
        String pushedAs = row.pushedAs();
        RunIds.Parsed parsed = RunIds.parse(runId);
        String sql = """
                INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status,
                                         harness, model, base_branch, base_commit, branch, pushed_as,
                                         harness_credential_id, kind, review_id, finding_ref,
                                         comment_id, task_summary, repository_id, paid_by, step_index,
                                         review_call_slot, review_pr_id, review_round, wall_clock_seconds,
                                         credential_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (run_id) DO UPDATE
                   -- The credential stays on a re-arm when both commands carry the same member and the
                   -- same secret of it, and is NULLED when they differ. The re-arm exists because the
                   -- FIRST command may be the one that runs: an unacknowledged dispatch is re-armed
                   -- while its original may already be on the topic. With one member there is nothing
                   -- to choose, and dropping it would keep the run's cost out of that key's budget.
                   --
                   -- With two, either name is a guess. The run executing with member A would report
                   -- its key refused, the row would name member B, and the pool would retire a HEALTHY
                   -- key while leaving the dead one in rotation -- and charge A's spend to B. So the
                   -- row names nobody until a result of the worker says which command ran
                   -- (`namePayer`), and `harnessCredentialOf` reads empty as "mark nothing".
                   -- The summary follows the retry, and is deliberately NOT part of the comparison
                   -- below. The PROMPT has never been compared, so a retry carrying a different one
                   -- is accepted and the run executes the new prompt; leaving the old summary in
                   -- place would then title a pull request with work the run was not asked to do.
                   -- Comparing it instead would refuse the ordinary "fix the prompt and retry",
                   -- which is a legitimate flow and one the prompt's own absence from the identity
                   -- already permits. So the row follows the work rather than contradicting it, and
                   -- what remains true is stated plainly: a re-arm CAN change what the run does.
                   -- The wall clock keeps the larger of the two commands' (review quality 6c, review of PR #495):
                   -- either may be the one that runs, so REVIEW_STUCK waits for the longer.
                   SET status = EXCLUDED.status, failure_cause = NULL, failure_detail = NULL, failure_facts = NULL,
                       ended_at = NULL,
                       harness_credential_id = CASE WHEN factory_run.harness_credential_id IS NOT DISTINCT FROM EXCLUDED.harness_credential_id
                                 AND factory_run.credential_version IS NOT DISTINCT FROM EXCLUDED.credential_version
                            THEN factory_run.harness_credential_id END,
                       credential_version = CASE WHEN factory_run.harness_credential_id IS NOT DISTINCT FROM EXCLUDED.harness_credential_id
                                 AND factory_run.credential_version IS NOT DISTINCT FROM EXCLUDED.credential_version
                            THEN factory_run.credential_version END,
                       task_summary = EXCLUDED.task_summary,
                       wall_clock_seconds = GREATEST(factory_run.wall_clock_seconds, EXCLUDED.wall_clock_seconds)
                 WHERE factory_run.status = ?
                   -- How the run pays is part of what it IS: a retry that pays another way is a
                   -- different request, refused like any other differing component.
                   AND factory_run.paid_by = EXCLUDED.paid_by AND factory_run.failure_cause = ?
                   AND factory_run.harness = EXCLUDED.harness AND factory_run.model = EXCLUDED.model
                   AND factory_run.base_branch = EXCLUDED.base_branch AND factory_run.base_commit = EXCLUDED.base_commit
                   AND factory_run.branch = EXCLUDED.branch
                   AND factory_run.pushed_as IS NOT DISTINCT FROM EXCLUDED.pushed_as
                   -- What the run is FOR and what it fixes, compared like every other component of
                   -- its identity. Without these three the method's own stated property -- "a
                   -- differing retry matches no row here and is refused by the caller" -- was
                   -- silently false for them: a BUILD row re-armed as FIX would stay BUILD, so
                   -- NEITHER cap would count it, which is the cap failing open in the direction
                   -- V54 exists to prevent.
                   AND factory_run.repository_id IS NOT DISTINCT FROM EXCLUDED.repository_id
                   AND factory_run.kind = EXCLUDED.kind
                   AND factory_run.review_id IS NOT DISTINCT FROM EXCLUDED.review_id
                   AND factory_run.finding_ref IS NOT DISTINCT FROM EXCLUDED.finding_ref
                   -- And the comment, for the same reason as the three above: a re-arm that changed
                   -- it would move a claim from one request to another while the unique index --
                   -- which is an INDEX, not a row comparison -- saw nothing move.
                   AND factory_run.comment_id IS NOT DISTINCT FROM EXCLUDED.comment_id
                   -- And the plan step, which is part of what the run IS like its kind: a retry for
                   -- another step re-armed here would leave this step's result on a row naming that one.
                   AND factory_run.step_index IS NOT DISTINCT FROM EXCLUDED.step_index
                   -- And the review call, for the reason the kind is compared: a retry answering another call
                   -- re-armed here would leave this call's answer charged under that one.
                   AND factory_run.review_call_slot IS NOT DISTINCT FROM EXCLUDED.review_call_slot
                   AND factory_run.review_pr_id IS NOT DISTINCT FROM EXCLUDED.review_pr_id
                   AND factory_run.review_round IS NOT DISTINCT FROM EXCLUDED.review_round
                """;
        try (PreparedStatement ps = write.connection().prepareStatement(sql)) {
            ps.setString(1, runId);
            ps.setString(2, parsed.scmType().providerType());
            ps.setString(3, parsed.workspace());
            ps.setString(4, parsed.slug());
            ps.setString(5, parsed.subject());
            ps.setInt(6, parsed.attempt());
            ps.setString(7, QUEUED);
            ps.setString(8, harness);
            ps.setString(9, model);
            ps.setString(10, baseBranch);
            ps.setString(11, baseCommit);
            ps.setString(12, branch);
            ps.setString(13, pushedAs);
            ps.setObject(14, row.harnessCredentialId());
            // What the run is FOR, and what it is fixing. V54 refuses a FIX row naming neither and a
            // non-FIX row naming either, so these three cannot be half-applied by a caller.
            ps.setString(15, row.kind());
            ps.setString(16, row.reviewId());
            ps.setString(17, row.findingRef());
            ps.setString(18, row.commentId());
            // Kept from the dispatch because nothing later can reconstruct it: the prompt is not a
            // column, and a finished run knows only a branch name and a list of paths.
            ps.setString(19, write.taskSummary());
            ps.setObject(20, write.repositoryId());
            ps.setString(21, row.paidBy());
            ps.setObject(22, row.stepIndex(), java.sql.Types.INTEGER);
            ps.setString(23, row.review() == null ? null : row.review().callSlot());
            ps.setObject(24, row.review() == null ? null : row.review().prId(), java.sql.Types.BIGINT);
            ps.setObject(25, row.review() == null ? null : row.review().round(), java.sql.Types.INTEGER);
            // The review run's allowance; a re-arm keeps the larger, since either command may be the one that runs.
            ps.setObject(26, row.wallClockSeconds(), java.sql.Types.BIGINT);
            ps.setObject(27, row.credentialVersion(), java.sql.Types.INTEGER);
            ps.setString(28, FAILED);
            ps.setString(29, DISPATCH_FAILED);
            // 1 on insert and on a re-arm; 0 when ON CONFLICT matched a row the WHERE declined to
            // touch. That 0 used to be discarded, and the dispatch went ahead anyway.
            return ps.executeUpdate() == 1;
        }
    }

    /** Announce a row written through {@link #queued(QueuedIn)} after its commit. */
    public void queuedCommitted(String runId) {
        push(runId);
    }

    /**
     * A queued row written on the caller's connection, inside its transaction (a review run's admission, ADR-050).
     *
     * @param taskSummary as {@link #queued(QueuedRun, String, UUID)} takes it, or null when there is none
     */
    public record QueuedIn(Connection connection, QueuedRun row, String taskSummary, UUID repositoryId) {
    }

    /**
     * What a finished run needs in order to propose its work, from the row the dispatch wrote.
     *
     * @param kind BUILD or FIX. A fix run pushes onto the pull request's OWN branch (ADR-040), so
     *     it has nothing to open and asking a forge to open one would be a second proposal for a
     *     change that is already proposed
     * @param taskSummary null when the dispatch stored none; the body builder prints its own
     *     wording for an absent task rather than inventing one
     */
    public record PullRequestPlan(String kind, String baseBranch, String branch, String taskSummary,
                                  Long prNumber,String workItemId) {
        public PullRequestPlan(String kind,String baseBranch,String branch,String taskSummary,Long prNumber) {
            this(kind,baseBranch,branch,taskSummary,prNumber,null);
        }

        /** A run that already has one does not get a second: the forge is asked once. */
        public boolean alreadyProposed() {
            return prNumber != null;
        }
    }

    private static final String PULL_REQUEST_PLAN = """
            SELECT kind, base_branch, branch, task_summary, pr_number, work_item_id FROM factory_run
             WHERE run_id = ?
            """;

    /**
     * The plan for one run, or empty when no row exists.
     *
     * <p><b>Throws on a read fault rather than answering empty</b>, for the reason
     * {@link #fixRunFor} states: empty here reads as "nothing to propose", and an unreadable table
     * must not be able to say that — the run would be recorded as having proposed nothing while its
     * branch sits on the remote unmentioned.
     */
    public Optional<PullRequestPlan> pullRequestPlanOf(String runId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(PULL_REQUEST_PLAN)) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                // wasNull() reports on the LAST column read, so it is consumed here and not in the
                // argument list below: the reads there happen first, and the answer would then be
                // about task_summary. It was, and the cost was a silent one — a queued row with a
                // task and no pull request reported pr_number = 0, alreadyProposed() said yes, and
                // the first live run pushed a branch that nothing ever proposed, with no log line
                // and no error to find it by.
                long number = rs.getLong("pr_number");
                Long proposed = rs.wasNull() ? null : number;
                return Optional.of(new PullRequestPlan(rs.getString("kind"), rs.getString("base_branch"),
                        rs.getString("branch"), rs.getString("task_summary"), proposed,rs.getString("work_item_id")));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the pull-request plan for " + runId, e);
        }
    }

    /**
     * Record the pull request a run proposed, clearing any earlier failure to propose one.
     *
     * <p>Clearing is deliberate: the failure column answers "why is there no pull request", and
     * once there is one the question is gone. A retry that succeeds must not leave the reason its
     * predecessor failed sitting beside a live link.
     */
    public void pullRequestOpened(String runId, long number, String url) {
        update("UPDATE factory_run SET pr_number = ?, pr_url = ?, pr_error = NULL WHERE run_id = ?",
                ps -> {
                    ps.setLong(1, number);
                    ps.setString(2, url);
                    ps.setString(3, runId);
                }, runId, "record the pull request for");
        push(runId);
    }

    /**
     * Record WHY a finished run has no pull request.
     *
     * <p>The run keeps its status. It pushed; that is what succeeded means here, and a proposal
     * that could not be made afterwards does not unmake it.
     */
    public void pullRequestFailed(String runId, String detail) {
        update("UPDATE factory_run SET pr_error = ? WHERE run_id = ?", ps -> {
            ps.setString(1, detail);
            ps.setString(2, runId);
        }, runId, "record the pull-request failure for");
        push(runId);
    }

    /** One small write, with the same failure wording as every other. */
    private void update(String sql, SqlWrite write, String runId, String what) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            write.accept(ps);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to " + what + " " + runId, e);
        }
    }

    /** A prepared-statement filler that may throw, since {@link java.util.function.Consumer} may not. */
    @FunctionalInterface
    private interface SqlWrite {
        void accept(PreparedStatement ps) throws SQLException;
    }

    private static final String FIX_RUN_FOR_COMMENT = """
            SELECT run_id FROM factory_run
             WHERE kind = 'FIX' AND review_id = ? AND comment_id = ?
            """;

    /**
     * The fix run a comment already bought, or empty when it has bought none.
     *
     * <p><b>Scoped to the review, because the comment id is the FORGE's.</b> Every ingress passes
     * the forge's own id through, and it is unique within one forge and nowhere else — two
     * providers, or two self-hosted GitLabs whose note ids both start at 1, collide. Unscoped, that
     * collision refuses a legitimate {@code /fix} while naming another workspace's run id in this
     * review's durable history.
     *
     * <p>The read half of the claim V56 adds. It exists so a redelivered {@code /fix} produces a
     * REFUSAL naming the run rather than a constraint violation: the index is the backstop for a
     * race that should not be reachable (one review keys to one partition and one consumer, in
     * order), and a dead-lettered record is the right answer to a race and the wrong one to an
     * ordinary redelivery.
     *
     * <p><b>Throws on a read fault rather than answering empty</b>, unlike most of this class.
     * Empty here means "nothing has been paid for yet", which is the answer that AUTHORISES a paid
     * run. An unreadable table must not be able to say that — {@code FixRuns} takes the identical
     * posture for the identical reason, and both are the ADR-023 rule applied to a guard rather
     * than to a number.
     */
    public Optional<String> fixRunFor(String reviewId, String commentId) {
        if (reviewId == null || reviewId.isBlank()) {
            throw new IllegalArgumentException("a fix claim is scoped to its review: a comment id "
                    + "is the forge's own and collides across forges");
        }
        if (commentId == null || commentId.isBlank()) {
            // Not a lookup that can succeed: the index is partial ON comment_id IS NOT NULL, so
            // every blank would collide in the answer while colliding with nothing in the table.
            throw new IllegalArgumentException("a fix claim needs the comment that asked for it");
        }
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(FIX_RUN_FOR_COMMENT)) {
            ps.setString(1, reviewId);
            ps.setString(2, commentId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString("run_id")) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not read the fix claim for comment " + commentId
                    + " on " + reviewId, e);
        }
    }

    public void apply(RunResult result) {
        namePayer(result); // before the caller charges the result: the charge reads the key from the row
        switch (result) {
            case RunResult.RunStarted started -> started(started.runId(), started.providerRunId());
            case RunResult.RunWorkReady ready -> workReady(ready);
            case RunWorkArtifact artifact -> answered(artifact.runId(), artifact.activeWallSeconds());
            // Over the cap or not: an over-cap answer is a degraded review, never a failed paid run.
            case dev.codespire.contract.event.RunReviewArtifact review -> answered(review.runId(), review.activeWallSeconds());
            case RunResult.RunFinished finished -> finished(finished);
            case RunResult.RunFailed failed -> failed(failed);
            // Neither an outcome nor a charge: the credential feedback keeps it on the pool member.
            case dev.codespire.contract.event.RunCredentialObserved observed -> { }
            case dev.codespire.contract.event.RunWorkStoreUnavailable delayed -> { }
        }
        RunEgressRecords.record(dataSource, result);
        push(result.runId());
    }

    private void workReady(RunResult.RunWorkReady ready) {
        RunPlaces.record(dataSource, ready);
        // A terminal publication may arrive first on redelivery. Preserve its status while
        // recording the independent build evidence needed by delivery and the operator view.
        update("""
                UPDATE factory_run SET work_ready_at=COALESCE(work_ready_at,now()),
                    checkpoint_head=COALESCE(checkpoint_head,?),active_wall_seconds=COALESCE(active_wall_seconds,?)
                WHERE run_id=? AND (checkpoint_head IS NULL OR checkpoint_head=?)
                  AND EXISTS (SELECT 1 FROM work_run_effect b WHERE b.run_id=factory_run.run_id
                      AND b.work_item_id=? AND b.generation=? AND b.attempt_id=? AND b.preparation_binding=?)
                """, ready.runId(), ready.head(), ready.activeWallSeconds(), ready.runId(), ready.head(),
                ready.work().workItemId(), ready.work().generation(), ready.work().buildAttemptId(),ready.work().preparationBinding());
        update("""
                UPDATE factory_run SET status='awaiting_delivery',work_ready_at=COALESCE(work_ready_at,now()),
                    checkpoint_head=COALESCE(checkpoint_head,?),active_wall_seconds=COALESCE(active_wall_seconds,?),
                    failure_cause=NULL,failure_detail=NULL,failure_facts=NULL,ended_at=NULL
                WHERE run_id=? AND (checkpoint_head IS NULL OR checkpoint_head=?)
                  AND EXISTS (SELECT 1 FROM work_run_effect e WHERE e.run_id=factory_run.run_id
                      AND e.work_item_id=? AND e.generation=? AND e.attempt_id=? AND e.preparation_binding=?)
                  AND
                """ + LIVE, ready.runId(), ready.head(), ready.activeWallSeconds(), ready.runId(), ready.head(),
                ready.work().workItemId(), ready.work().generation(), ready.work().buildAttemptId(),ready.work().preparationBinding());
    }

    /**
     * A specification or plan run handed back its artifact (M4 slice 3): it did what it was for, and pushed nothing.
     * The text itself is not stored here; the draft's own effect row holds it, encrypted (slice 6).
     */
    /** A read-only run's answer (a draft or a review): it finished with nothing pushed. */
    private void answered(String runId, long activeWallSeconds) {
        update("UPDATE factory_run SET status = ?, pushed_ref = NULL, active_wall_seconds = ?, failure_cause = NULL,"
                        + " failure_detail = NULL, failure_facts = NULL, ended_at = now() WHERE run_id = ? AND " + LIVE,
                runId, SUCCEEDED, activeWallSeconds, runId);
    }

    /**
     * The member that pays, from the worker that ran the command. Only for a row that names none: a re-arm with another
     * member left it empty because either command could be the one that runs. A member removed since stays unnamed.
     * Any result may say it: a refused start leaves the terminal result as the only one that does.
     */
    private void namePayer(RunResult result) {
        HarnessPayer payer = result.payer();
        if (payer == null) {
            return;
        }
        update("UPDATE factory_run SET harness_credential_id = k.id, credential_version = ?"
                        + " FROM harness_credential k WHERE k.id::text = ? AND factory_run.run_id = ?"
                        + " AND factory_run.harness_credential_id IS NULL",
                result.runId(), payer.secretVersion(), payer.credentialId(), result.runId());
    }

    private void started(String runId, String unitId) {
        // Recorded unconditionally, and BEFORE the status transition below, because the two
        // answer different questions: the unit id says where to look, and it is worth having
        // even for a row the status guard declines to reopen. A redelivery writes the same value.
        update("UPDATE factory_run SET unit_id = ? WHERE run_id = ?", runId, unitId, runId);
        // A queued run starts — and so does one whose dispatch the broker never acknowledged: the
        // RunStarted IS the acknowledgement. A redelivered RunStarted after RunFinished must not
        // drag a terminal row back to running, and a terminal row has an ended_at the CHECK would
        // refuse anyway; only the DISPATCH_FAILED shape of "terminal" is reopened.
        // Both dispatch shapes are reopened here, and this is what usually resolves them: the
        // RunStarted IS the acknowledgement the broker never gave us, so the ambiguity ends as a
        // fact rather than as somebody's decision. The failed/DISPATCH_UNCERTAIN shape is included
        // for the same reason it is in LIVE -- an operator who answered "it did start" must not
        // thereby stop the row hearing the start.
        // Keep the first observed start, including when recovering a dispatch state. A late start
        // must not invent a timestamp on a terminal run, so it belongs in this guarded update.
        update("UPDATE factory_run SET status = ?, failure_cause = NULL, failure_detail = NULL, failure_facts = NULL, ended_at = NULL"
                        + ", agent_started_at = COALESCE(agent_started_at, now())"
                        + " WHERE run_id = ? AND (status IN (?, ?) OR (status = ? AND failure_cause IN (?, ?)))",
                runId, RUNNING, runId, QUEUED, DISPATCH_UNCERTAIN, FAILED, DISPATCH_FAILED,
                RunFailureCause.DISPATCH_UNCERTAIN.name());
    }

    private void finished(RunResult.RunFinished finished) {
        if (finished.refused()) {
            update("UPDATE factory_run SET status = ?, blocked_changes = ?, failure_cause = NULL, failure_detail = NULL,"
                            + " failure_facts = NULL, ended_at = now() WHERE run_id = ? AND " + LIVE,
                    finished.runId(), PUSH_GATE_REFUSED, BlockedChanges.toJson(finished.blocked()),
                    finished.runId());
            return;
        }
        String status;
        if (finished.pushedRef() == null) {
            status = DELIVERED_NOTHING;
        } else if (finished.agentUnobserved()) {
            // Both facts, because either alone misleads. Ranked ahead of SUCCEEDED rather than
            // decorating it: an operator reads the status, and a decoration on a green row is not
            // read at all.
            status = DELIVERED_UNFINISHED;
        } else {
            status = SUCCEEDED;
        }
        update("UPDATE factory_run SET status = ?, pushed_ref = ?, failure_cause = NULL, failure_detail = NULL,"
                        + " failure_facts = NULL, ended_at = now() WHERE run_id = ? AND " + LIVE,
                finished.runId(), status, finished.pushedRef(), finished.runId());
    }

    /**
     * Normalized through {@link RunFailureCause} before it is stored, never written raw.
     *
     * <p>The cause arrives as a string from three producers with three vocabularies, and V46
     * constrains the column to the closed set. Writing {@code failed.cause()} straight through would
     * make a producer's unrecognised spelling a constraint violation — thrown inside a result
     * handler, after the run has already been paid for, which is how this project once
     * dead-lettered a charged review. Mapping to {@code UNCLASSIFIED} records the failure honestly
     * and keeps the producer's own word in the detail beside it.
     */
    private void failed(RunResult.RunFailed failed) {
        RunFailureCause cause = RunFailureCause.of(failed.cause());
        String detail = cause == RunFailureCause.UNCLASSIFIED
                ? unrecognised(failed.cause(), failed.detail())
                : failed.detail();
        // A cancellation is not a failure, and the status is how an operator reads the row at a
        // glance. The worker relabels the killed agent's exit to CANCELLED for exactly this reason;
        // writing FAILED here threw that away and told whoever stopped the run that it broke.
        String status = cause == RunFailureCause.CANCELLED ? CANCELLED : FAILED;
        update("UPDATE factory_run SET status = ?, failure_cause = ?, failure_detail = ?, failure_facts = ?,"
                        + " ended_at = now() WHERE run_id = ? AND " + LIVE,
                failed.runId(), status, cause.name(), detail, RunFailure.toJson(failed.facts()), failed.runId());
    }

    /** Keeps the producer's own spelling readable when this version does not know it. */
    private static String unrecognised(String rawCause, String detail) {
        String prefix = "unrecognised cause '" + rawCause + "'";
        return detail == null || detail.isBlank() ? prefix : prefix + ": " + detail;
    }

    /**
     * The row was written but the broker never acknowledged the command, so whether the run exists
     * on the bus is UNKNOWN — an ack timeout does not mean the record was lost. Marked rather than
     * deleted, because a deleted row is exactly the unrecorded run the write order in
     * {@link #queued} exists to prevent. That method re-arms precisely this row, so the operator's
     * retry of the same request either starts the run or, if the first dispatch did land after all,
     * lets the worker's claim drop the duplicate while its results project onto the re-armed row.
     */
    public void dispatchFailed(String runId, String detail) {
        // This statement's WHERE is a state guard, so a zero row count is a refusal rather than
        // the redelivery `update` reports for the event-driven writes. Ignored here on purpose:
        // the row having moved on means a result already told us more than we were about to.
        // Guarded on QUEUED alone, deliberately not FAIL_SQL's (queued, running) pair. The emitter's
        // ack wait is 10s and the producer's own delivery timeout is 120s, so a slow broker can time
        // the ack out AFTER the record landed and a worker already started the run: its RunStarted
        // has moved the row to running. Marking that row failed would have its real result — which
        // only projects onto a queued or running row — silently dropped, and the operator's retry
        // would re-arm the row under a run that is still executing.
        update("""
                UPDATE factory_run SET status = ?, failure_cause = ?, failure_detail = ?, ended_at = now()
                 WHERE run_id = ? AND status = ?
                """, runId, FAILED, RunFailureCause.DISPATCH_FAILED.name(), detail, runId, QUEUED);
        push(runId);
    }

    /**
     * The broker never answered, so whether the run exists is UNKNOWN (FR-F10).
     *
     * <p>Guarded on {@link #QUEUED} for the reason {@link #dispatchFailed} is: an acknowledgement can
     * elapse after the record landed and a worker already started the run, whose {@code RunStarted}
     * has moved this row to running. Marking that row would put a live run into a state an operator
     * is asked to resolve, about a question reality has already answered.
     *
     * <p>No {@code ended_at}: the run has not ended, it is unresolved. The V51 CHECK enforces the
     * pairing, so writing one here fails loudly rather than producing a row that claims a finish time
     * while still waiting for its own result.
     */
    public void dispatchUncertain(String runId, String detail) {
        // A state guard, like dispatchFailed above: zero rows means the row moved on, which is
        // reality answering the question this write was about to ask an operator.
        update("""
                UPDATE factory_run SET status = ?, failure_cause = ?, failure_detail = ?
                 WHERE run_id = ? AND status = ?
                """, runId, DISPATCH_UNCERTAIN, RunFailureCause.DISPATCH_UNCERTAIN.name(), detail,
                runId, QUEUED);
        push(runId);
    }

    /**
     * The operator found that no run was started, so the row becomes retryable.
     *
     * <p>Writes the re-armable {@link #DISPATCH_FAILED} shape, which means the operator's ordinary
     * retry starts the run through the path that already exists rather than through a second
     * mechanism invented for this.
     *
     * @return false when the row is gone or no longer awaiting a resolution
     */
    public boolean resolveAsNeverRan(String runId) {
        return resolve(runId, RunFailureCause.DISPATCH_FAILED.name(),
                "an operator confirmed no run was started; retry the original request to start one");
    }

    /**
     * The operator found that a run WAS started, so the row is closed and never published again.
     *
     * <p>Nothing re-arms this shape, because publishing again for a run that really happened is the
     * duplicate the whole uncertain state exists to prevent. The row stays inside {@link #LIVE}
     * though: the result the operator has just asserted is coming must still be able to land.
     */
    public boolean resolveAsStarted(String runId) {
        return resolve(runId, RunFailureCause.DISPATCH_UNCERTAIN.name(),
                "an operator confirmed the run did start, so it is not published again");
    }

    /**
     * The one write, and the one guard.
     *
     * <p>Two named methods over this rather than a boolean parameter: the answer was branched on
     * three separate times in a single request — here for the cause, in the resource for the stored
     * detail, and again for the log line — so one decision lived in three places free to disagree.
     * And {@code resolveDispatch(id, false, …)} at a call site says nothing about the fact that
     * {@code false} is the answer permanently forbidding the retry.
     *
     * <p>Guarded on {@link #DISPATCH_UNCERTAIN}, so a run that resolved itself — the common case,
     * where the record did land and its {@code RunStarted} arrived — cannot be overwritten by a
     * decision made before the operator refreshed the page. Zero rows here is that refusal, not a
     * redelivery.
     */
    private boolean resolve(String runId, String cause, String detail) {
        boolean changed = update("""
                UPDATE factory_run SET status = ?, failure_cause = ?, failure_detail = ?, ended_at = now()
                 WHERE run_id = ? AND status = ?
                """, runId, FAILED, cause, detail, runId, DISPATCH_UNCERTAIN) == 1;
        if (changed) push(runId);
        return changed;
    }

    /**
     * Clears the run's attention row. Only {@code attention_ack_at} moves — the row's own timestamps
     * stay, so the predicate {@code ended_at > attention_ack_at} keeps its meaning.
     *
     * @return false when no such run exists
     */
    public boolean acknowledgeAttention(String runId) {
        boolean changed;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE factory_run SET attention_ack_at = now() WHERE run_id = ?")) {
            ps.setString(1, runId);
            changed = ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to acknowledge attention for run " + runId, e);
        }
        if (changed) push(runId);
        return changed;
    }

    @Inject
    RunsBroadcaster broadcaster;

    /** A review run's charge lands after its terminal push, written from another package: push the row again. */
    public void pushAfterCharge(String runId) {
        push(runId);
    }

    /** Called only after the write completes and its connection is released. */
    protected void push(String runId) {
        try {
            broadcaster.push(runId);
        } catch (RuntimeException failure) {
            // The write already committed. A live-feed fault must never turn it into a failed write.
            LOG.debugf(failure, "run %s: live update dropped", runId);
        }
    }

    /**
     * Apply one statement, and report how many rows it moved.
     *
     * <p>A terminal-state write that touches no row is a REDELIVERY, not an error — the first
     * delivery already moved the row. Logged at debug so a genuine ordering fault is still
     * traceable.
     *
     * <p>What zero MEANS depends on the statement: for the event-driven writes it is that
     * redelivery, and for a statement whose WHERE carries a state guard it is a refusal the caller
     * acts on. Each guarded call site says which it is, because the count alone cannot.
     *
     * @return rows touched
     */
    private int update(String sql, String runId, Object... params) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            int touched = ps.executeUpdate();
            if (touched == 0) {
                LOG.debugf("run %s: result touched no row (redelivery, or already terminal)", runId);
            }
            return touched;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to project a result for run " + runId, e);
        }
    }

    /** Existence alone, without reading the definition or aggregating the charge ledger. */
    public boolean exists(String runId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM factory_run WHERE run_id = ?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to check run " + runId, e);
        }
    }

    public Optional<RunView> find(String runId) {
        // The credential names WHO paid for this run and how it is billed. Its secret is never
        // selected here; the label, type and auth mode are the operator metadata that name the key.
        String sql = """
                SELECT r.status, r.pushed_ref, r.blocked_changes, r.failure_cause, r.failure_detail, r.failure_facts, r.unit_id,
                       r.pr_url, r.pr_error, r.agent_started_at, r.kind, r.harness, r.model, r.provider_type,
                       r.workspace, r.slug, r.subject, r.attempt, r.base_branch, r.base_commit, r.branch, r.pushed_as,
                       r.review_id, r.review_round, r.finding_ref, r.task_summary, r.started_at, r.ended_at,
                       r.work_item_id, r.checkpoint_head, r.work_ready_at, r.active_wall_seconds,
                       r.step_index, w.step_total, r.held_in, r.held_why, r.asked_store_id,
                       h.label AS credential_label, h.type AS credential_type, h.auth_mode AS credential_auth_mode
                  FROM factory_run r
                  LEFT JOIN harness_credential h ON h.id = r.harness_credential_id
                  LEFT JOIN work_item w ON w.id = r.work_item_id
                 WHERE r.run_id = ?
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                // PgJDBC keeps each PreparedStatement's ResultSet independent. The spend query
                // deliberately shares this connection without advancing or replacing rs.
                RunSpend spend = RunSpendReader.read(c, runId);
                return Optional.of(readView(runId, rs, spend));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read run " + runId, e);
        }
    }

    /** One canonical construction site: no shorter constructor can silently drop detail fields. */
    private static RunView readView(String runId, ResultSet rs, RunSpend spend) throws SQLException {
        return new RunView(runId, rs.getString("status"), rs.getString("pushed_ref"),
                BlockedChanges.fromJson(rs.getString("blocked_changes")),
                rs.getString("failure_cause"), rs.getString("failure_detail"),
                rs.getString("unit_id"), rs.getString("pr_url"), rs.getString("pr_error"),
                instant(rs, "agent_started_at"), rs.getString("kind"), rs.getString("harness"),
                rs.getString("model"), rs.getString("credential_label"), rs.getString("credential_type"),
                rs.getString("credential_auth_mode"), rs.getString("provider_type"), rs.getString("workspace"),
                rs.getString("slug"), rs.getString("subject"), rs.getInt("attempt"),
                rs.getString("base_branch"), rs.getString("base_commit"), rs.getString("branch"),
                rs.getString("pushed_as"), rs.getString("review_id"), rs.getString("finding_ref"),
                rs.getString("task_summary"), instant(rs, "started_at"), instant(rs, "ended_at"),
                spend.cost(), spend, RunPlaces.publicationOf(rs),
                RunFailure.of(new RunFailure.Row(rs.getString("failure_cause"), rs.getString("failure_facts"),
                        RunKind.valueOf(rs.getString("kind")), rs.getString("pushed_ref"))),
                rs.getObject("review_round", Integer.class));
    }
}
