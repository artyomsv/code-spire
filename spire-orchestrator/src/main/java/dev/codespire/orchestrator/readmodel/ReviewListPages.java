package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.web.LikePattern;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Cuts the reviews list into pages: which reviews are on a page, how many the chip and the search select, and the
 * counts and tiles over every review in scope.
 *
 * <p>The page of ids is read first and only those reviews are summed from the ledger, so a page costs its own rows,
 * not the table's. The id page, the total and the counts are separate statements: a review that changes between them
 * is put right by the change notice that its change sends (the design accepts that drift).
 */
final class ReviewListPages {

    private static final String LIVE = "rs.archived_at IS NULL";
    private static final String CHIP = ReviewChip.SQL + " = ?";
    /** The fields the list showed a match on before the server cut pages; {@code repo} is the slug. */
    private static final List<String> SEARCHED = List.of("rs.slug", "rs.pr_id::text", "rs.author", "rs.commit_sha",
            "rs.title", "rs.source_branch");
    private static final String SEARCH = "(" + String.join(" OR ",
            SEARCHED.stream().map(field -> field + " ILIKE ? ESCAPE '\\'").toList()) + ")";
    private static final String ORDER = " ORDER BY rs.updated_at DESC, rs.review_id DESC";

    private final DataSource dataSource;

    ReviewListPages(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    ReviewPage read(ReviewListQuery query, Function<List<String>, List<ReviewSummary>> summaries) {
        Filter filter = Filter.of(query);
        List<String> ids;
        long total;
        Figures figures;
        try (Connection c = dataSource.getConnection()) {
            ids = pageIds(c, filter, query);
            total = total(c, filter);
            figures = figures(c, query);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read a page of reviews", e);
        }
        return new ReviewPage(summaries.apply(ids), total, query.page().offset(), query.page().limit(),
                figures.counts(), figures.tiles());
    }

    private static List<String> pageIds(Connection c, Filter filter, ReviewListQuery query) throws SQLException {
        String sql = "SELECT rs.review_id FROM review_status rs" + filter.where() + ORDER + " LIMIT ? OFFSET ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            int next = filter.bind(ps);
            ps.setInt(next, query.page().limit());
            ps.setInt(next + 1, query.page().offset());
            List<String> ids = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getString(1));
                }
            }
            return ids;
        }
    }

    private static long total(Connection c, Filter filter) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM review_status rs" + filter.where())) {
            filter.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /** Counts per chip and the tiles, over the scope alone: neither the chip nor the search narrows them. */
    private static Figures figures(Connection c, ReviewListQuery query) throws SQLException {
        String sql = "SELECT x.chip, count(*), count(*) FILTER (WHERE x.status = 'reviewing'),"
                + " count(*) FILTER (WHERE x.chip = 'completed' AND x.updated_at >= ?)"
                + " FROM (SELECT " + ReviewChip.SQL + " AS chip, rs.status, rs.updated_at FROM review_status rs"
                + (query.includeArchived() ? "" : " WHERE " + LIVE) + ") x GROUP BY x.chip";
        Map<String, Long> counts = new HashMap<>();
        long all = 0;
        long inFlight = 0;
        long completedToday = 0;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, OffsetDateTime.ofInstant(query.todayFrom(), ZoneOffset.UTC));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    counts.put(rs.getString(1), rs.getLong(2));
                    all += rs.getLong(2);
                    inFlight += rs.getLong(3);
                    completedToday += rs.getLong(4);
                }
            }
        }
        return Figures.of(counts, all, inFlight, completedToday);
    }

    private record Figures(Map<String, Long> counts, ReviewPage.Tiles tiles) {

        static Figures of(Map<String, Long> found, long all, long inFlight, long completedToday) {
            Map<String, Long> counts = new HashMap<>();
            counts.put(ReviewChip.ALL, all);
            for (ReviewChip chip : ReviewChip.values()) {
                counts.put(chip.id(), found.getOrDefault(chip.id(), 0L));
            }
            long needsAttention = counts.get(ReviewChip.NEEDS_ATTENTION.id());
            return new Figures(counts, new ReviewPage.Tiles(inFlight, completedToday, needsAttention));
        }
    }

    /** The WHERE clause of a page and its total, and the values it binds, in order. */
    private record Filter(List<String> conditions, List<String> values) {

        static Filter of(ReviewListQuery query) {
            List<String> conditions = new ArrayList<>();
            List<String> values = new ArrayList<>();
            if (!query.includeArchived()) {
                conditions.add(LIVE);
            }
            if (query.chip() != null) {
                conditions.add(CHIP);
                values.add(query.chip().id());
            }
            if (query.search() != null) {
                conditions.add(SEARCH);
                String pattern = LikePattern.contains(query.search());
                SEARCHED.forEach(field -> values.add(pattern));
            }
            return new Filter(conditions, values);
        }

        String where() {
            return conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions);
        }

        /** Binds the values from the first parameter; answers the next free parameter index. */
        int bind(PreparedStatement ps) throws SQLException {
            for (int i = 0; i < values.size(); i++) {
                ps.setString(i + 1, values.get(i));
            }
            return values.size() + 1;
        }
    }
}
