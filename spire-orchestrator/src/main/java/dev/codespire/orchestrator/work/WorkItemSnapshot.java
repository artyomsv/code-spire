package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkDraftLifecycle;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.eventstore.JdbcEventStore;
import dev.codespire.orchestrator.factory.WorkItemCostReader;
import dev.codespire.orchestrator.factory.WorkItemCostReader.Costs;
import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.orchestrator.web.PageParams;
import dev.codespire.orchestrator.web.SearchText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * What the work-item screens show together and what must therefore be of one moment: which items a page has, how each
 * one stands, why its preparation failed, its builds, and its place in the line. Read apart, a build that is sent in
 * between would be shown as sent and as waiting in one answer.
 */
@ApplicationScoped
class WorkItemSnapshot {
    private static final Logger LOG = Logger.getLogger(WorkItemSnapshot.class);

    /**
     * The states, the reasons and the store are those of the bell's rows ({@link BuildStoreAttentionRows},
     * {@link WorkAttentionRows}), so the item and the bell agree. An older run worker gives the store as the reason also for
     * a build that is on its disk, and that waits for no store.
     */
    private static final String BUILDS = """
            SELECT b.attempt_id, b.state, b.run_id, b.reason, b.generation,
              (SELECT max(d.reason) FROM work_delivery_effect d WHERE d.run_id = b.run_id AND d.generation = b.generation
                AND d.state IN ('pending', 'publishing') AND (d.reason IN (?, ?) OR d.reason = ?
                AND EXISTS (SELECT 1 FROM factory_run r WHERE r.run_id = d.run_id AND r.held_store_id IS NOT NULL)))
            FROM work_run_effect b WHERE b.work_item_id = ? ORDER BY b.created_at, b.attempt_id
            """;

    /**
     * The items a page asks for.
     *
     * @param search what the number, the title or a label name must have, or null for every item
     */
    record Query(PageParams page, String[] statuses, String repository, SearchText search) {
    }

    /**
     * One item as it stands: its history, builds, run costs and ticket title. The history is empty when there is no such
     * item.
     *
     * @param events the whole history for one item. For a row of a list the newest event alone ({@link #ofRow})
     * @param preparing the item waits for the factory's own next step, as {@link WorkItemListQuery} decides it
     * @param preparationHealth why the last automatic try failed, or null; while {@code preparing} is set, only a wait for a rate limit
     * @param title the ticket's title, or null when none is stored or it cannot be decrypted
     * @param fallback the item as its row alone tells it, for when no view can be made of its history; only a search gives one
     * @param pullRequest what was read last of the item's pull request; null before the first read, and always in a list
     */
    record Facts(String id, List<EventEnvelope> events, List<WorkItemResource.Build> builds, Costs costs, boolean preparing,
                 WorkPreparationAttempts.Health preparationHealth, String title, UnreadableWorkItem fallback,
                 WorkPullRequestStates.State pullRequest, List<WorkDraftHistory.Phase> draftRetries) {
    }

    /** What is read once for every item of an answer. */
    private record Shared(Map<String, Costs> prices, Set<String> preparing,
                          Map<String, WorkPreparationAttempts.Health> preparationHealth, Map<String, String> titles) {
    }

    /** What was read, and the places of that moment by item id. */
    record Moment<T>(T read, Map<String, FactoryQueueView.Place> places) {
    }

    /** An item's events with the item they are of, so that one item never gets the builds and costs of another. */
    private record Stream(String id, List<EventEnvelope> events) {
    }

    private record Raw<T>(T read, FactoryQueueView.Found queue) {
    }

    @Inject
    ReadSnapshot snapshots;

    @Inject
    FactoryQueueView queue;

    @Inject
    WorkItemListQuery items;

    @Inject
    WorkItemStore store;

    @Inject
    JdbcEventStore log;

    @Inject
    WorkItemCostReader costs;

    @Inject
    WorkItemTitles titles;

    @Inject
    WorkPullRequestStates pullRequests;

    @Inject
    WorkItemSearchSlots searches;

    /** A search waits for its turn before it takes a connection. */
    Moment<ListPage<Facts>> page(Query query) {
        return query.search() == null ? read(query) : searches.run(() -> read(query));
    }

    /** The queue, the run costs and the titles are each read once for the whole page. */
    private Moment<ListPage<Facts>> read(Query query) {
        return moment(c -> {
            ListPage<String> ids = items.list(c, query);
            Shared shared = shared(c, ids.items());
            List<Facts> facts = new ArrayList<>();
            for (String id : ids.items()) {
                facts.add(query.search() == null ? facts(c, ofRow(c, id), shared) : found(c, id, shared));
            }
            return new ListPage<>(facts, ids.total(), ids.offset(), ids.limit(), ids.counts());
        });
    }

    /** @throws IllegalArgumentException when {@code id} is not the id of a work item */
    Moment<Facts> item(String id) {
        return moment(c -> withDetail(c, facts(c, new Stream(id, store.history(c, id)), shared(c, List.of(id)))));
    }

    /** The order is made after the transaction, so the connection is not held for it. */
    private <T> Moment<T> moment(ReadSnapshot.Work<T> work) {
        Raw<T> raw = snapshots.read(c -> {
            FactoryQueueView.Found line = queue.findIn(c);
            return new Raw<>(work.run(c), line);
        });
        return new Moment<>(raw.read(), raw.queue().shown().places());
    }

    private Shared shared(Connection c, List<String> ids) throws SQLException {
        return new Shared(costs.read(c, ids), items.preparing(c, ids), items.preparationHealth(c, ids),
                titles.read(c, ids));
    }

    /**
     * What a row of a list needs of the history: the newest event, which says how the item stands. An item can have hundreds
     * of events, each one encrypted, and a page of them took more than a second.
     */
    private Stream ofRow(Connection c, String id) throws SQLException {
        return new Stream(id, log.latest(c, id).stream().toList());
    }

    private Facts facts(Connection c, Stream item, Shared shared) throws SQLException {
        String id = item.id();
        return new Facts(id, item.events(), builds(c, id), shared.prices().getOrDefault(id, Costs.EMPTY),
                shared.preparing().contains(id), shared.preparationHealth().get(id), shared.titles().get(id), null, null, null);
    }

    private Facts withDetail(Connection c, Facts facts) throws SQLException {
        if (facts.events().isEmpty()) return facts;
        PullRequestRef delivered = DeliveredPullRequest.of(facts.events());
        List<WorkDraftHistory.Phase> drafts = WorkDraftHistory.read(c, facts.events(), facts.preparing());
        // The history can also reject a schedule tied to the wrong attempt at this revision.
        boolean preparing = facts.preparing();
        if (preparing && WorkDraftLifecycle.RETRY_PENDING.equals(
                ((WorkItemEvent) facts.events().getLast().payload()).reason()))
            preparing = drafts != null && drafts.stream().anyMatch(phase -> phase.earliestStart() != null);
        return new Facts(facts.id(), facts.events(), facts.builds(), facts.costs(), preparing, facts.preparationHealth(),
                facts.title(), facts.fallback(), delivered == null ? null : pullRequests.read(c, facts.id(), delivered.number()), drafts);
    }

    /**
     * An item that a search found. A damaged history must not hide the other items of the page, and leaving the item out would
     * make the total and the pages disagree with the rows. Whether an event that can be read is whole shows only when
     * {@link WorkItemResource} makes the view, so the row is read for every item.
     */
    private Facts found(Connection c, String id, Shared shared) throws SQLException {
        return new Facts(id, readable(c, id), builds(c, id), shared.prices().getOrDefault(id, Costs.EMPTY), shared.preparing().contains(id),
                shared.preparationHealth().get(id), shared.titles().get(id), UnreadableWorkItem.read(c, id), null, null);
    }

    /** What a row needs of the history, or nothing when it cannot be read. */
    private List<EventEnvelope> readable(Connection c, String id) throws SQLException {
        try {
            List<EventEnvelope> events = ofRow(c, id).events();
            if (events.isEmpty()) LOG.warnf("Work item %s has no history, so a search shows its row alone", id);
            return events;
        } catch (RuntimeException damaged) {
            // Without the exception: the message of a parser can quote the event.
            LOG.warnf("The history of work item %s cannot be read (%s), so a search shows its row alone", id,
                    damaged.getClass().getSimpleName());
            return List.of();
        }
    }

    private static List<WorkItemResource.Build> builds(Connection c, String id) throws SQLException {
        List<WorkItemResource.Build> builds = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(BUILDS)) {
            ps.setString(1, WorkDeliveryStores.NOT_READY);
            ps.setString(2, WorkDeliveryHosts.REASON);
            ps.setString(3, WorkDeliveryStores.REASON);
            ps.setString(4, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    builds.add(new WorkItemResource.Build(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getLong(5), rs.getString(6)));
                }
            }
        }
        return builds;
    }
}
