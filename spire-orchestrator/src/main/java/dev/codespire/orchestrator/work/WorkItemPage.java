package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.orchestrator.web.PageParams;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;

/** Select the page before loading its runs, so the ledger query can cover the whole page. */
@ApplicationScoped
class WorkItemPage {
    @Inject DataSource dataSource;

    ListPage<String> ids(String offset, String limit, String status) {
        // counts: items per workflow status across every page, so a filter can say how many rows it holds before it is
        // chosen, and a band can say how many items need a person.
        PageParams page = PageParams.parse(offset, limit);
        // A screen groups several statuses under one filter ("needs you" is approval, input and
        // suspension), so the filter accepts a comma-separated set rather than one status.
        String[] statuses = status == null || status.isBlank() ? null
                : Arrays.stream(status.split(",")).map(String::trim).filter(value -> !value.isEmpty()).distinct().toArray(String[]::new);
        if (statuses != null && (statuses.length == 0 || statuses.length > 10)) throw new BadRequestException("Name between one and ten workflow statuses");
        try (Connection c = dataSource.getConnection()) {
            java.sql.Array filter = statuses == null ? null : c.createArrayOf("text", statuses);
            long total = total(c, filter);
            return new ListPage<>(pageIds(c, filter, page), total, page.offset(), page.limit(), statusCounts(c));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static Map<String, Long> statusCounts(Connection c) throws SQLException {
        Map<String, Long> counts = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT workflow_status,count(*) FROM work_item GROUP BY workflow_status");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) counts.put(rs.getString(1), rs.getLong(2));
        }
        return counts;
    }

    private static long total(Connection c, java.sql.Array filter) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM work_item WHERE (?::text[] IS NULL OR workflow_status = ANY(?::text[]))")) {
            ps.setArray(1, filter);
            ps.setArray(2, filter);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static List<String> pageIds(Connection c, java.sql.Array filter, PageParams page) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id FROM work_item WHERE (?::text[] IS NULL OR workflow_status = ANY(?::text[]))
                ORDER BY updated_at DESC,id LIMIT ? OFFSET ?
                """)) {
            ps.setArray(1, filter);
            ps.setArray(2, filter);
            ps.setInt(3, page.limit());
            ps.setInt(4, page.offset());
            try (ResultSet rs = ps.executeQuery()) {
                List<String> items = new ArrayList<>();
                while (rs.next()) items.add(rs.getString(1));
                return items;
            }
        }
    }
}
