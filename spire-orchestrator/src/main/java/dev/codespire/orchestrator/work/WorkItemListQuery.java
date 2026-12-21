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
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.sql.DataSource;

/** Select the page before loading any event histories. Counts span every status in the same repository. */
@ApplicationScoped
class WorkItemListQuery {
    private static final String SCOPE = " FROM work_item WHERE (?::uuid IS NULL OR repository_id = ?)";
    private static final String FILTERED = SCOPE + " AND (?::text[] IS NULL OR workflow_status = ANY(?::text[]))";

    @Inject DataSource dataSource;

    ListPage<String> list(PageParams page, String[] statuses, String key) {
        UUID repository;
        try {
            repository = key == null || key.isEmpty() ? null : UUID.fromString(key);
        } catch (IllegalArgumentException invalid) {
            return new ListPage<>(List.of(), 0, page.offset(), page.limit(), Map.of());
        }
        try (Connection connection = dataSource.getConnection()) {
            Array filter = statuses == null ? null : connection.createArrayOf("text", statuses);
            Filters filters = new Filters(repository, filter);
            long total = total(connection, filters);
            Map<String, Long> counts = counts(connection, filters);
            return new ListPage<>(ids(connection, filters, page), total, page.offset(), page.limit(), counts);
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    private record Filters(UUID repository, Array statuses) {
        void bindScope(PreparedStatement query) throws SQLException {
            query.setObject(1, repository);
            query.setObject(2, repository);
        }

        void bindAll(PreparedStatement query) throws SQLException {
            bindScope(query);
            query.setArray(3, statuses);
            query.setArray(4, statuses);
        }
    }

    private long total(Connection connection, Filters filters) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT count(*)" + FILTERED)) {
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
                "SELECT workflow_status, count(*)" + SCOPE + " GROUP BY workflow_status")) {
            filters.bindScope(query);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) counts.put(rows.getString(1), rows.getLong(2));
            }
        }
        return counts;
    }

    private List<String> ids(Connection connection, Filters filters, PageParams page) throws SQLException {
        List<String> ids = new ArrayList<>();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT id" + FILTERED + " ORDER BY updated_at DESC, id LIMIT ? OFFSET ?")) {
            filters.bindAll(query);
            query.setInt(5, page.limit());
            query.setInt(6, page.offset());
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) ids.add(rows.getString(1));
            }
        }
        return ids;
    }
}
