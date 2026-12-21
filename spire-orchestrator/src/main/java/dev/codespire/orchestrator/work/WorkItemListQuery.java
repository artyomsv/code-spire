package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.orchestrator.web.PageParams;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;

/** Select IDs before hydrating histories so only the requested page needs a detail read. */
@ApplicationScoped
public class WorkItemListQuery {
    @Inject DataSource dataSource;

    public ListPage<String> list(PageParams page, String status) {
        Selection selection = Selection.parse(status);
        try (Connection connection = dataSource.getConnection()) {
            long total = selection.total(connection);
            List<String> ids = selection.ids(connection, page);
            return new ListPage<>(ids, total, page.offset(), page.limit(), counts(connection));
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    private Map<String, Long> counts(Connection connection) throws SQLException {
        Map<String, Long> counts = new HashMap<>();
        String sql = "SELECT workflow_status, count(*) FROM work_item GROUP BY workflow_status";
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) counts.put(rows.getString(1), rows.getLong(2));
        }
        long all = counts.entrySet().stream()
                .filter(entry -> !"not_eligible".equals(entry.getKey()))
                .mapToLong(Map.Entry::getValue).sum();
        counts.put("all", all);
        return counts;
    }

    private record Selection(List<String> statuses) {
        static Selection parse(String status) {
            if (status == null || status.isBlank()) return new Selection(List.of());
            List<String> statuses = Arrays.stream(status.split(",")).map(String::trim)
                    .filter(value -> !value.isEmpty()).distinct().toList();
            if (statuses.isEmpty() || statuses.size() > 10)
                throw new BadRequestException("Name between one and ten workflow statuses");
            return new Selection(statuses);
        }

        private String predicate() {
            return statuses.isEmpty() ? "workflow_status <> 'not_eligible'" : "workflow_status = ANY(?::text[])";
        }

        /** Return the next parameter index for pagination. */
        private int bind(PreparedStatement statement) throws SQLException {
            if (statuses.isEmpty()) return 1;
            statement.setArray(1, statement.getConnection().createArrayOf("text", statuses.toArray(String[]::new)));
            return 2;
        }

        long total(Connection connection) throws SQLException {
            String sql = "SELECT count(*) FROM work_item WHERE " + predicate();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement);
                try (ResultSet rows = statement.executeQuery()) {
                    rows.next();
                    return rows.getLong(1);
                }
            }
        }

        List<String> ids(Connection connection, PageParams page) throws SQLException {
            String sql = "SELECT id FROM work_item WHERE " + predicate() + " ORDER BY updated_at DESC, id LIMIT ? OFFSET ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                int index = bind(statement);
                statement.setInt(index, page.limit());
                statement.setInt(index + 1, page.offset());
                return readIds(statement);
            }
        }

        private List<String> readIds(PreparedStatement statement) throws SQLException {
            List<String> ids = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) ids.add(rows.getString(1));
            }
            return ids;
        }
    }
}
