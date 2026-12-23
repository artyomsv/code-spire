package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.orchestrator.web.PageParams;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Select the page before loading any event histories. Counts span every status in the same repository. */
@ApplicationScoped
class WorkItemListQuery {
    private static final String EVERY_REPOSITORY = " FROM work_item WHERE TRUE";
    /** A plain equality, so a generic prepared plan can use the index V155 adds. */
    private static final String ONE_REPOSITORY = " FROM work_item WHERE repository_id = ?";
    private static final String STATUSES = " AND COALESCE(workflow_status = ANY(?::text[]), workflow_status <> 'not_eligible')";

    ListPage<String> list(Connection connection, WorkItemSnapshot.Query query) throws SQLException {
        PageParams page = query.page();
        String key = query.repository();
        boolean scoped = key != null && !key.isEmpty();
        UUID repository = scoped ? repositoryOf(key) : null;
        if (scoped && repository == null) return new ListPage<>(List.of(), 0, page.offset(), page.limit(), Map.of("all", 0L));
        Array filter = query.statuses() == null ? null : connection.createArrayOf("text", query.statuses());
        Filters filters = new Filters(repository, filter);
        long total = total(connection, filters);
        Map<String, Long> counts = counts(connection, filters);
        return new ListPage<>(ids(connection, filters, page), total, page.offset(), page.limit(), counts);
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
                "SELECT workflow_status, count(*)" + filters.scope() + " GROUP BY workflow_status")) {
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
                "SELECT id" + filters.scope() + STATUSES + " ORDER BY updated_at DESC, id LIMIT ? OFFSET ?")) {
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
