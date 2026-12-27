package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.factory.MachineAccounts;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * D9: the factory asks the forge for the reviewer bot, once per attempt and pull request. The answer is a receipt
 * (channel {@code factory}, delivery {@code reviewer-request:<attemptId>:<pr>}), so a restart does not ask twice. Only an
 * accepted request ends the asking: a person can repair the cause of a refusal, so a refused one is asked again.
 */
@ApplicationScoped
class WorkReviewerRequests {
    private static final Logger LOG = Logger.getLogger(WorkReviewerRequests.class);
    static final String CHANNEL = "factory";
    private static final String REQUESTED = "reviewer_requested";
    private static final String REFUSED = "reviewer_request_refused:";
    /** How long a refusal stands. The receipt holds its time, so neither a restart nor a second instance asks earlier. */
    static final int REFUSAL_MINUTES = 10;
    /** The outcome while one instance asks the forge, with the id of that try. */
    private static final String ASKING = "reviewer_request_asking:";
    /** A try with no answer after this belongs to a process that stopped. */
    private static final int ASKING_MINUTES = 5;
    /** Whether the stored answer no longer holds, so the forge may be asked again. Only the claim decides on it. */
    private static final String DUE = "(work_activity_receipt.outcome <> '" + REQUESTED + "' AND work_activity_receipt.created_at <= now()"
            + " - make_interval(mins => CASE WHEN work_activity_receipt.outcome LIKE '" + ASKING + "%' THEN " + ASKING_MINUTES
            + " ELSE " + REFUSAL_MINUTES + " END))";

    @Inject DataSource dataSource;
    @Inject WorkSourceRegistry sources;
    @Inject MachineAccounts accounts;
    @Inject RepositoryAccounts repositoryAccounts;
    @Inject ProviderClients clients;
    @Inject ReviewLifecycleService lifecycle;

    /** {@link #ensure(WorkItemEvent, int, BooleanSupplier)} with nothing to check before the forge is asked. */
    void ensure(WorkItemEvent item, int minimumRound) {
        ensure(item, minimumRound, () -> true);
    }

    /**
     * Nothing is asked once the bot has posted for this head: it would show as "re-requested" noise. A fault of the forge
     * is not an answer, so it leaves no receipt and the next pass asks again (M-5).
     *
     * <p>The try is claimed first, so nobody asks too early and two instances never ask at the same time. No connection is open while the forge
     * answers, and the answer is stored only while the claim is still this one's.
     *
     * @param minimumRound the first round whose post counts, for an attempt that needs a new review of the same head; else 0
     * @param stillWanted asked by the owner of the claim only, just before the request; false gives the claim back
     * @return whether nobody has to ask now: the review is posted, a receipt stands, or the forge answered this try
     */
    boolean ensure(WorkItemEvent item, int minimumRound, BooleanSupplier stillWanted) {
        if (minimumRound > 0 ? postedSince(item, minimumRound) : reviewPostedForHead(item)) return true;
        String claim = ASKING + UUID.randomUUID();
        if (!claimed(item, claim)) return true;
        String outcome = null;
        try {
            if (stillWanted.getAsBoolean()) outcome = request(item);
        } finally {
            if (outcome == null) giveBack(item, claim);
        }
        if (outcome != null) answered(item, claim, outcome);
        return outcome != null;
    }

    /** Why the forge does not ask the reviewer; empty when it does, or when the last try has no answer. */
    Optional<String> refusal(WorkItemEvent item) {
        return outcome(item).filter(outcome -> !REQUESTED.equals(outcome) && !outcome.startsWith(ASKING))
                .map(outcome -> outcome.startsWith(REFUSED) ? outcome.substring(REFUSED.length()) : outcome);
    }

    private static String delivery(WorkItemEvent item) {
        return "reviewer-request:" + item.progress().attemptId() + ":" + item.progress().execution().pullRequest().number();
    }

    private Optional<String> outcome(WorkItemEvent item) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT outcome FROM work_activity_receipt WHERE work_item_id=? AND channel=? AND delivery_id=?")) {
            key(ps, 1, item);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString("outcome")) : Optional.empty();
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** One statement decides who asks: it takes a missing or a due receipt, and never an accepted request. */
    private boolean claimed(WorkItemEvent item, String claim) {
        return changed("INSERT INTO work_activity_receipt(outcome,work_item_id,channel,delivery_id) VALUES (?,?,?,?)"
                + " ON CONFLICT (work_item_id,channel,delivery_id) DO UPDATE SET outcome=excluded.outcome, created_at=now() WHERE " + DUE, item, claim);
    }

    /** A slow answer of a try that another one replaced changes nothing. */
    private void answered(WorkItemEvent item, String claim, String outcome) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("UPDATE work_activity_receipt"
                + " SET outcome=?, created_at=now() WHERE outcome=? AND work_item_id=? AND channel=? AND delivery_id=?")) {
            ps.setString(1, outcome);
            ps.setString(2, claim);
            key(ps, 3, item);
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private void giveBack(WorkItemEvent item, String claim) {
        changed("DELETE FROM work_activity_receipt WHERE outcome=? AND work_item_id=? AND channel=? AND delivery_id=?", item, claim);
    }

    /** Runs a statement whose first value is the claim and whose others are the key of the receipt. */
    private boolean changed(String sql, WorkItemEvent item, String claim) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, claim);
            key(ps, 2, item);
            return ps.executeUpdate() == 1;
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static void key(PreparedStatement ps, int first, WorkItemEvent item) throws SQLException {
        ps.setString(first, item.workItemId());
        ps.setString(first + 1, CHANNEL);
        ps.setString(first + 2, delivery(item));
    }

    /** On row absence or a different head, not on the observed reason: that string is the same for no row and a degraded one. */
    private boolean reviewPostedForHead(WorkItemEvent item) {
        WorkExecution execution = item.progress().execution();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT commit_sha,status FROM review_status WHERE repository_id=? AND pr_id=?")) {
            ps.setObject(1, item.repositoryId());
            ps.setLong(2, execution.pullRequest().number());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && execution.head().equals(rs.getString("commit_sha"))
                        && !WorkReviewStatusReader.UNDER_WAY.contains(rs.getString("status"));
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** The row cannot tell this: a late event of the round before marks it completed, and its posted commit is the same. */
    private boolean postedSince(WorkItemEvent item, int minimumRound) {
        ReviewState state = lifecycle.currentState(ReviewIds.reviewId(repositoryOf(item), item.progress().execution().pullRequest().number()));
        return state.round() >= minimumRound && state.status() == ReviewState.Status.COMPLETED
                && item.progress().execution().head().equals(state.currentCommit());
    }

    private RepoRef repositoryOf(WorkItemEvent item) {
        return sources.get(item.sourceId())
                .orElseThrow(() -> new IllegalStateException("Work source " + item.sourceId() + " is missing")).repository();
    }

    /** @return the receipt outcome, or null on a fault */
    private String request(WorkItemEvent item) {
        WorkExecution execution = item.progress().execution();
        String login = repositoryAccounts.resolve(item.repositoryId(), ProviderRole.REVIEWER).map(ScmProvider::botUsername).orElse("");
        if (login == null || login.isBlank()) return "reviewer_login_unknown";
        Optional<PullRequestSink> sink = accounts.resolve(item.repositoryId()).map(clients::pullRequestSink);
        if (sink.isEmpty()) return REFUSED + "factory_account_unavailable";
        RepoRef repo = repositoryOf(item);
        String review = ReviewIds.reviewId(repo, execution.pullRequest().number());
        try {
            sink.orElseThrow().requestReviewers(repo, execution.pullRequest(), List.of(login));
            return REQUESTED;
        } catch (PullRequestSink.DeliveryUnavailable refusal) {
            LOG.warnf(WithoutText.of(refusal), "work item %s: the forge refused to request reviewer %s on %s (%s); it is asked again in %d minutes",
                    item.workItemId(), login, review, refusal.getMessage(), REFUSAL_MINUTES);
            return REFUSED + refusal.getMessage();
        } catch (RuntimeException fault) {
            LOG.warnf(WithoutText.of(fault), "work item %s: requesting reviewer %s on %s failed (%s); it is tried again on the next pass",
                    item.workItemId(), login, review, fault.getClass().getSimpleName());
            return null;
        }
    }
}
