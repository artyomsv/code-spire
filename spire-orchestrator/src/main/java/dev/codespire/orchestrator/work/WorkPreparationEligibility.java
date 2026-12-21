package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkTicket;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/** Check the same item revision before composing and when registering the result. */
@ApplicationScoped
class WorkPreparationEligibility {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkSourceRegistry sources;
    @Inject RepositoryAccounts accounts;
    @Inject ProviderClients clients;
    @Inject dev.codespire.orchestrator.llm.LlmModelRegistry models;
    @Inject dev.codespire.orchestrator.llm.LlmModelPricer pricer;
    @Inject dev.codespire.orchestrator.factory.HarnessCatalogues catalogues;

    /** Read-then-write, so a slow forge cannot hold an item lock; the write re-checks under the lock. */
    private static final int MAX_ITEMS_PER_SWEEP = 5;

    /**
     * Items waiting for a specification whose last automatic attempt, if any, is due to be retried.
     *
     * <p>The workflow reason is the trigger, and the attempt row is the only thing that holds an item
     * back — writing a failure onto the item itself would make it stop matching this query for ever.
     *
     * <p>A repository with no build setup is NOT filtered out here. It is picked up and refused with
     * {@code build_defaults_missing}, because an item stuck for a reason nobody is told about is the
     * defect this slice exists to remove; the backoff keeps the cost of saying so down.
     */
    List<String> candidates() {
        List<String> ids = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT i.id FROM work_item i
                  LEFT JOIN work_item_preparation_attempt a
                         ON a.work_item_id = i.id AND a.generation = i.generation
                 WHERE i.phase = 'spec' AND i.workflow_status = 'awaiting_input'
                   AND i.reason = 'specification_required' AND i.preparation_mode = 'composed'
                   AND (a.retry_after IS NULL OR a.retry_after <= now())
                 -- Never-attempted items first, then whichever has been due longest. Ordering by the
                 -- item's own age instead let a cohort of old, permanently failing rows come due again
                 -- before selection ever reached a ticket somebody wrote this morning, and with a
                 -- five-item batch that cohort could hold every slot indefinitely.
                 ORDER BY (a.work_item_id IS NOT NULL), COALESCE(a.retry_after, i.updated_at), i.updated_at
                 LIMIT ?
                """)) {
            ps.setInt(1, MAX_ITEMS_PER_SWEEP);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) ids.add(rs.getString(1)); }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        return ids;
    }

    /**
     * The sweep's own trigger, as a predicate on an item rather than only as SQL.
     *
     * <p>{@code candidates()} asks the same question of the projection; this asks it of the snapshot the
     * attempt actually captured, so the two cannot disagree across the gap between them.
     */
    static boolean automatic(WorkItemEvent item) {
        return item.preparation() == null && item.draft() == null && "spec".equals(item.phase())
                && "awaiting_input".equals(item.workflowStatus())
                && "specification_required".equals(item.reason());
    }


    record Snapshot(WorkItemEvent item, long revision, String refusal) {}

    Snapshot capture(String id, long callerRevision, Mode mode) {
        var history = store.history(id);
        if (history.isEmpty()) return new Snapshot(null, 0, "work_item_unknown");
        var item = (WorkItemEvent) history.getLast().payload();
        String refusal = null;
        if (callerRevision > 0 && callerRevision != history.size()) refusal = "work_item_changed";
        else if (WorkItemStore.retired(history)) refusal = "preparation_unavailable";
        else if (mode == Mode.AUTO && item.preparation() != null) refusal = "already_prepared";
        else if (mode == Mode.AUTO && !automatic(item)) refusal = "work_item_changed";
        return new Snapshot(item, history.size(), refusal);
    }

    enum Mode { AUTO, COMPOSE }

    /**
     * What the dispatch will ask, asked before an approval is opened on it, from the database alone. Without this,
     * disabling a model after the setup was saved still produced a decision whose build was already refused. The
     * draft sweep asks the same before it starts a specification run (M4 slice 3).
     *
     * @return the refusal, or null when the setup may run
     */
    String localRefusal(BuildDefaults.Defaults setup) {
        if (!setup.set()) return "build_defaults_missing";
        boolean subscription = dev.codespire.contract.work.PayWith.SUBSCRIPTION.equals(setup.payWith());
        try {
            // A subscription is not priced per token, so the price list neither enables nor blocks it.
            if (!subscription && models.isDisabled(setup.model())) return "model_disabled";
            var unpriced = subscription ? java.util.List.<dev.codespire.contract.review.TokenType>of()
                    : pricer.unpricedTypes(setup.model(), setup.harness());
            if (!unpriced.isEmpty()) return "model_pricing_incomplete:"
                    + unpriced.stream().map(Enum::name).collect(java.util.stream.Collectors.joining(","));
            // The setup was checked against the image it was saved for; the harness may run another now.
            return catalogues.refusal(setup.harness(), setup.model(), setup.effort()).orElse(null);
        } catch (dev.codespire.orchestrator.llm.LlmModelRegistry.CatalogueUnavailable unavailable) {
            return "catalogue_unavailable";
        }
    }

    /** The head of the default base branch, through the repository's own account (decision 2A); a draft run reads it too. */
    String head(WorkItemEvent item, String branch) {
        var account = accounts.resolve(item.repositoryId(), ProviderRole.FACTORY)
                .or(() -> accounts.resolve(item.repositoryId(), ProviderRole.REVIEWER))
                .orElseThrow(() -> new IllegalStateException("repository_account_missing"));
        var source = sources.get(item.sourceId()).orElseThrow(() -> new IllegalStateException("source_unavailable"));
        RepoRef repository = source.repository();
        return clients.diffSource(account).fetchBranchHead(repository, branch);
    }

}
