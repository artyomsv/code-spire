package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.web.LikePattern;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Cuts the reviews list into pages: which reviews are on a page, how many the chip and the search select, and the
 * counts over every review in scope.
 *
 * <p>The page of ids is read first and only those reviews are summed from the ledger, so a page costs its own rows,
 * not the table's. The id page, the total and the counts are separate statements: a review that changes between them
 * is put right by the change notice that its change sends (the design accepts that drift).
 */
final class ReviewListPages {

    private static final String LIVE = "rs.archived_at IS NULL";
    /** An archived row stays in: whether it is listed is the archive choice's to say. */
    private static final String OPEN_OR_ARCHIVED = "(rs.pr_state = 'OPEN' OR rs.archived_at IS NOT NULL)";
    private static final String CHIP = ReviewChip.SQL + " = ?";
    /** The fields the list showed a match on before the server cut pages; {@code repo} is the slug. */
    private static final List<String> SEARCHED = List.of("rs.slug", "rs.pr_id::text", "rs.author", "rs.commit_sha",
            "rs.title", "rs.source_branch");
    private static final String SEARCH = "(" + String.join(" OR ",
            SEARCHED.stream().map(field -> field + " ILIKE ? ESCAPE '\\'").toList()) + ")";
    /** What a request names a repository by; a review recorded before its forge type was known has an empty one. */
    private static final String REPOSITORY_KEY = "(rs.provider_type || ':' || rs.workspace || '/' || rs.slug)";
    private static final String ORDER = " ORDER BY rs.updated_at DESC, rs.review_id DESC";

    private final DataSource dataSource;

    ReviewListPages(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    ReviewPage read(ReviewListQuery query, Function<List<String>, List<ReviewSummary>> summaries) {
        Filter filter = Filter.of(query);
        List<String> ids;
        long total;
        Map<String, Long> counts;
        List<ReviewPage.Repository> repositories;
        try (Connection c = dataSource.getConnection()) {
            ids = pageIds(c, filter, query);
            total = total(c, filter);
            counts = counts(c, Filter.scope(query));
            repositories = repositories(c, Filter.archiveChoice(query));
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read a page of reviews", e);
        }
        return new ReviewPage(summaries.apply(ids), total, query.page().offset(), query.page().limit(),
                counts, repositories);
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

    /** Counts per chip over the scope alone: neither the chip nor the search narrows them. */
    private static Map<String, Long> counts(Connection c, Filter scope) throws SQLException {
        String sql = "SELECT " + ReviewChip.SQL + " AS chip, count(*) FROM review_status rs" + scope.where()
                + " GROUP BY chip";
        Map<String, Long> counts = new HashMap<>();
        for (ReviewChip chip : ReviewChip.values()) {
            counts.put(chip.id(), 0L);
        }
        long all = 0;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            scope.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    counts.put(rs.getString(1), rs.getLong(2));
                    all += rs.getLong(2);
                }
            }
        }
        counts.put(ReviewChip.ALL, all);
        return counts;
    }

    /** Every repository with a review in the archive choice, the chosen one's neighbours included, by name. */
    private static List<ReviewPage.Repository> repositories(Connection c, Filter archiveChoice) throws SQLException {
        String sql = "SELECT DISTINCT " + REPOSITORY_KEY + " AS key, rs.provider_type, rs.workspace, rs.slug"
                + " FROM review_status rs" + archiveChoice.where()
                + " ORDER BY rs.workspace, rs.slug, rs.provider_type";
        List<ReviewPage.Repository> found = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            archiveChoice.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    found.add(new ReviewPage.Repository(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getString(4)));
                }
            }
        }
        return found;
    }

    /** The WHERE clause of a page and its total, and the values it binds, in order. */
    private record Filter(List<String> conditions, List<String> values) {

        static Filter archiveChoice(ReviewListQuery query) {
            return new Filter(query.includeArchived() ? List.of() : List.of(LIVE), List.of());
        }

        /** What the list is about: the archive choice, the pull requests' state and the repository. */
        static Filter scope(ReviewListQuery query) {
            List<String> conditions = new ArrayList<>(archiveChoice(query).conditions());
            List<String> values = new ArrayList<>();
            if (query.pullRequests() == ReviewListQuery.PullRequests.OPEN) {
                conditions.add(OPEN_OR_ARCHIVED);
            }
            if (query.repository() != null) {
                conditions.add(REPOSITORY_KEY + " = ?");
                values.add(query.repository());
            }
            return new Filter(conditions, values);
        }

        /** The scope, narrowed by the chip and the search. */
        static Filter of(ReviewListQuery query) {
            Filter scope = scope(query);
            List<String> conditions = new ArrayList<>(scope.conditions());
            List<String> values = new ArrayList<>(scope.values());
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
