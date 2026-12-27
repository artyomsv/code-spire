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

    @Inject DataSource dataSource;
    @Inject WorkSourceRegistry sources;
    @Inject MachineAccounts accounts;
    @Inject RepositoryAccounts repositoryAccounts;
    @Inject ProviderClients clients;
    @Inject ReviewLifecycleService lifecycle;

    /** @param settled whether nothing is to be asked now: the request was accepted, or its refusal is still recent */
    private record Receipt(String outcome, boolean settled) {}

    /**
     * Nothing is asked once the bot has posted for this head: it would show as "re-requested" noise. A fault of the forge
     * is not an answer, so it leaves no receipt and the next pass asks again (M-5).
     *
     * @param minimumRound the first round whose post counts, for an attempt that needs a new review of the same head; else 0
     */
    void ensure(WorkItemEvent item, int minimumRound) {
        try (Connection c = dataSource.getConnection()) {
            if (read(c, item).filter(Receipt::settled).isPresent()) return;
            if (minimumRound > 0 ? postedSince(item, minimumRound) : reviewPostedForHead(c, item)) return;
            String outcome = request(item);
            if (outcome != null) store(c, item, outcome);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** Why the forge does not ask the reviewer; empty when it does, or when it gave no answer yet. */
    Optional<String> refusal(WorkItemEvent item) {
        try (Connection c = dataSource.getConnection()) {
            return read(c, item).map(Receipt::outcome).filter(outcome -> !REQUESTED.equals(outcome))
                    .map(outcome -> outcome.startsWith(REFUSED) ? outcome.substring(REFUSED.length()) : outcome);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static String delivery(WorkItemEvent item) {
        return "reviewer-request:" + item.progress().attemptId() + ":" + item.progress().execution().pullRequest().number();
    }

    private static Optional<Receipt> read(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT outcome, outcome=? OR created_at > now() - make_interval(mins => ?) AS settled
                  FROM work_activity_receipt WHERE work_item_id=? AND channel=? AND delivery_id=?
                """)) {
            ps.setString(1, REQUESTED);
            ps.setInt(2, REFUSAL_MINUTES);
            ps.setString(3, item.workItemId());
            ps.setString(4, CHANNEL);
            ps.setString(5, delivery(item));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Receipt(rs.getString("outcome"), rs.getBoolean("settled"))) : Optional.empty();
            }
        }
    }

    /** A later answer replaces a refusal and its time, and never an accepted request. */
    private static void store(Connection c, WorkItemEvent item, String outcome) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_activity_receipt(work_item_id,channel,delivery_id,outcome) VALUES (?,?,?,?)
                ON CONFLICT (work_item_id,channel,delivery_id) DO UPDATE SET outcome=excluded.outcome, created_at=now()
                  WHERE work_activity_receipt.outcome <> ?
                """)) {
            ps.setString(1, item.workItemId());
            ps.setString(2, CHANNEL);
            ps.setString(3, delivery(item));
            ps.setString(4, outcome);
            ps.setString(5, REQUESTED);
            ps.executeUpdate();
        }
    }

    /** On row absence or a different head, not on the observed reason: that string is the same for no row and a degraded one. */
    private static boolean reviewPostedForHead(Connection c, WorkItemEvent item) throws SQLException {
        WorkExecution execution = item.progress().execution();
        try (PreparedStatement ps = c.prepareStatement("SELECT commit_sha,status FROM review_status WHERE repository_id=? AND pr_id=?")) {
            ps.setObject(1, item.repositoryId());
            ps.setLong(2, execution.pullRequest().number());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && execution.head().equals(rs.getString("commit_sha"))
                        && !WorkReviewStatusReader.UNDER_WAY.contains(rs.getString("status"));
            }
        }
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
            LOG.warnf("work item %s: the forge refused to request reviewer %s on %s (%s); it is asked again in %d minutes",
                    item.workItemId(), login, review, refusal.getMessage(), REFUSAL_MINUTES);
            return REFUSED + refusal.getMessage();
        } catch (RuntimeException fault) {
            LOG.warnf(WithoutText.of(fault), "work item %s: requesting reviewer %s on %s failed (%s); it is tried again on the next pass",
                    item.workItemId(), login, review, fault.getClass().getSimpleName());
            return null;
        }
    }
}
