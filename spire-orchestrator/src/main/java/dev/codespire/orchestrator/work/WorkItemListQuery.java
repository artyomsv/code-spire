package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.orchestrator.web.PageParams;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Select the page before loading any event histories. Counts span every status in the same repository, whatever the search,
 * as on the reviews list.
 *
 * <p>This is the one place that decides whether an {@code awaiting_input} item waits for the factory or for a person
 * (artyomsv/code-spire#613): the filter, the counts and the mark on each row all read {@link #UNDER_PREPARATION}.
 */
@ApplicationScoped
class WorkItemListQuery {
    private static final String EVERY_REPOSITORY = " FROM work_item WHERE NOT left_out";
    /** A plain equality, so a generic prepared plan can use the index V155 adds. */
    private static final String ONE_REPOSITORY = " FROM work_item WHERE repository_id = ? AND NOT left_out";
    /** The status the list gives an item that waits for the factory's own next step and for nobody else. */
    static final String PREPARING = "preparing";
    /**
     * What {@link WorkPreparationSweep} and {@link WorkDraftSweep} select: the wait before a task is composed, before a
     * specification is written, and between a specification its profile approved and the plan. An attempt row with a counted
     * try says that one failed, so such an item is a person's again. A row with none is a wait for a rate limit, which ends
     * by itself (artyomsv/code-spire#638). An open gate is never here: no profile answers one.
     */
    private static final String UNDER_PREPARATION = """
            (workflow_status = 'awaiting_input'
             AND (preparation_mode = 'composed' AND phase = 'spec' AND reason = 'specification_required'
                  OR preparation_mode = 'generated' AND (phase = 'spec' AND reason = 'specification_to_write'
                                                         OR phase = 'plan' AND reason = 'plan_to_write'
                  OR reason = 'draft_retry_pending' AND EXISTS (
                      SELECT 1 FROM work_prepare_effect e JOIN work_phase_attempt p ON p.id = e.attempt_id
                       WHERE e.work_item_id = work_item.id AND NOT work_item.left_out
                         AND p.work_item_id = e.work_item_id AND p.generation = e.generation
                         AND p.phase = work_item.phase AND p.state = 'completed'
                         AND e.state = 'done' AND e.result_processed AND e.failure_transient
                         AND e.retry_ordinal = 1 + (SELECT count(*) FROM work_prepare_effect prior
                             WHERE prior.work_item_id = e.work_item_id AND prior.generation = e.generation
                               AND prior.kind = e.kind AND prior.transient_of IS NOT NULL)
                         AND e.generation = work_item.generation AND e.kind = upper(work_item.phase)
                         AND e.retry_revision = work_item.revision AND e.retry_at IS NOT NULL)))
             AND NOT EXISTS (SELECT 1 FROM work_item_preparation_attempt a
                              WHERE a.work_item_id = work_item.id AND a.generation = work_item.generation
                                AND a.attempts > 0))""";
    /** The status an item is filtered and counted by: its workflow status, or {@link #PREPARING}. */
    static final String LIST_STATUS = "CASE WHEN " + UNDER_PREPARATION + " THEN '" + PREPARING + "' ELSE workflow_status END";
    private static final String STATUSES = " AND COALESCE(" + LIST_STATUS + " = ANY(?::text[]), workflow_status <> 'not_eligible')";
    private static final String ORDER = " ORDER BY updated_at DESC, id";

    @Inject
    WorkItemSearch search;

    ListPage<String> list(Connection connection, WorkItemSnapshot.Query query) throws SQLException {
        PageParams page = query.page();
        String key = query.repository();
        boolean scoped = key != null && !key.isEmpty();
        UUID repository = scoped ? repositoryOf(key) : null;
        if (scoped && repository == null) return new ListPage<>(List.of(), 0, page.offset(), page.limit(), Map.of("all", 0L));
        Array filter = query.statuses() == null ? null : connection.createArrayOf("text", query.statuses());
        Filters filters = new Filters(repository, filter);
        Map<String, Long> counts = counts(connection, filters);
        if (query.search() != null) {
            List<String> found = search.matching(connection, candidates(connection, filters), query.search());
            return new ListPage<>(cut(found, page), found.size(), page.offset(), page.limit(), counts);
        }
        long total = total(connection, filters);
        return new ListPage<>(ids(connection, filters, page), total, page.offset(), page.limit(), counts);
    }

    private static List<String> cut(List<String> ids, PageParams page) {
        return ids.stream().skip(page.offset()).limit(page.limit()).toList();
    }

    /** Every item the repository and status filters select, in the order of the list. */
    private List<WorkItemSearch.Candidate> candidates(Connection connection, Filters filters) throws SQLException {
        List<WorkItemSearch.Candidate> candidates = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id, issue_key" + filters.scope() + STATUSES + ORDER)) {
            filters.bindAll(query);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) candidates.add(new WorkItemSearch.Candidate(rows.getString(1), rows.getString(2)));
            }
        }
        return candidates;
    }

    /** Which of these items wait for the factory's own next step, by the rule the filter and the counts use. */
    Set<String> preparing(Connection connection, List<String> ids) throws SQLException {
        Set<String> preparing = new HashSet<>();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id FROM work_item WHERE id = ANY(?::text[]) AND " + UNDER_PREPARATION)) {
            query.setArray(1, connection.createArrayOf("text", ids.toArray()));
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) preparing.add(rows.getString(1));
            }
        }
        return preparing;
    }

    /**
     * Why each item's present generation is not prepared yet: its last try failed, or it waits for a rate limit and
     * {@code attempts} is 0. An item with neither is absent. Read beside
     * {@link #preparing} on one connection, or an answer could call an item prepared and name its failure at once.
     */
    Map<String, WorkPreparationAttempts.Health> preparationHealth(Connection connection, List<String> ids) throws SQLException {
        Map<String, WorkPreparationAttempts.Health> health = new HashMap<>();
        try (PreparedStatement query = connection.prepareStatement("""
                SELECT a.work_item_id, a.reason, a.attempts, a.last_at, a.retry_after
                  FROM work_item_preparation_attempt a
                  JOIN work_item i ON i.id = a.work_item_id AND i.generation = a.generation
                 WHERE a.work_item_id = ANY(?::text[])""")) {
            query.setArray(1, connection.createArrayOf("text", ids.toArray()));
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    health.put(rows.getString(1), new WorkPreparationAttempts.Health(rows.getString(2), rows.getInt(3),
                            rows.getTimestamp(4).toInstant(), rows.getTimestamp(5).toInstant()));
                }
            }
        }
        return health;
    }

    /** The repository a key names, or null. {@code UUID.fromString} also reads shortened groups, which name none. */
    private static UUID repositoryOf(String key) {
        try {
            UUID repository = UUID.fromString(key);
            return repository.toString().equalsIgnoreCase(key) ? repository : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private record Filters(UUID repository, Array statuses) {
        String scope() {
            return repository == null ? EVERY_REPOSITORY : ONE_REPOSITORY;
        }

        /** Binds the scope's parameter, if it has one, and answers the next free position. */
        int bindScope(PreparedStatement query) throws SQLException {
            if (repository == null) return 1;
            query.setObject(1, repository);
            return 2;
        }

        int bindAll(PreparedStatement query) throws SQLException {
            int next = bindScope(query);
            query.setArray(next, statuses);
            return next + 1;
        }
    }

    private long total(Connection connection, Filters filters) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT count(*)" + filters.scope() + STATUSES)) {
            filters.bindAll(query);
            try (ResultSet rows = query.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private Map<String, Long> counts(Connection connection, Filters filters) throws SQLException {
        Map<String, Long> counts = new TreeMap<>();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT " + LIST_STATUS + ", count(*)" + filters.scope() + " GROUP BY 1")) {
            filters.bindScope(query);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) counts.put(rows.getString(1), rows.getLong(2));
            }
        }
        long all = counts.entrySet().stream()
                .filter(entry -> !"not_eligible".equals(entry.getKey()))
                .mapToLong(Map.Entry::getValue).sum();
        counts.put("all", all);
        return counts;
    }

    private List<String> ids(Connection connection, Filters filters, PageParams page) throws SQLException {
        List<String> ids = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id" + filters.scope() + STATUSES + ORDER + " LIMIT ? OFFSET ?")) {
            int next = filters.bindAll(query);
            query.setInt(next, page.limit());
            query.setInt(next + 1, page.offset());
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) ids.add(rows.getString(1));
            }
        }
        return ids;
    }
}
