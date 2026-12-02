package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.web.PageParams;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One page of the reviews list. The module shares one database, so every test marks its own reviews with a unique
 * {@code CANARY-} title and searches for it; counts and tiles, which cover every review, are compared as deltas.
 */
@QuarkusTest
class ReviewListPageIT {

    private static final Instant LONG_AGO = Instant.parse("1970-01-01T00:00:00Z");

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    @Test
    void pagesDoNotOverlapAndCoverEveryRow() throws Exception {
        String marker = marker();
        for (int i = 0; i < 120; i++) {
            seed(marker, "completed");
        }
        Set<String> seen = new HashSet<>();
        int[] sizes = {50, 50, 20};
        for (int page = 0; page < sizes.length; page++) {
            ReviewPage answer = read(new PageParams(page * 50, 50), null, marker, false);
            assertEquals(sizes[page], answer.items().size());
            assertEquals(120, answer.total());
            answer.items().forEach(row -> assertTrue(seen.add(row.id()), "a row on two pages: " + row.id()));
        }
        assertEquals(120, seen.size());
    }

    @Test
    void rowsWithOneUpdateTimeAreOrderedByIdAndStayInPlace() throws Exception {
        String marker = marker();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ids.add(seed(marker, "completed"));
        }
        sql("UPDATE review_status SET updated_at = ? WHERE title LIKE ?", Instant.parse("2026-01-01T00:00:00Z"), marker + "%");
        List<String> expected = ids.stream().sorted((a, b) -> b.compareTo(a)).toList();
        assertEquals(expected, idsOf(read(new PageParams(0, 50), null, marker, false)));
        assertEquals(expected, idsOf(read(new PageParams(0, 50), null, marker, false)));
        assertEquals(expected.subList(1, 3), idsOf(read(new PageParams(1, 50), null, marker, false)));
    }

    @Test
    void eachChipFiltersAndCountsCoverEveryChip() throws Exception {
        String marker = marker();
        Map<String, Long> before = read(new PageParams(0, 1), null, null, false).counts();
        for (String status : ReviewChip.KNOWN_STATUSES) {
            seed(marker, status);
        }
        String degraded = seed(marker, "completed");
        sql("UPDATE review_status SET degraded = TRUE WHERE review_id = ?", degraded);
        sql("UPDATE review_status SET degraded = TRUE WHERE review_id = ?", seed(marker, "reviewing"));

        Map<String, Long> expected = Map.of("reviewing", 3L, "completed", 1L, "failed", 3L, "closed", 4L, "all", 11L);
        for (ReviewChip chip : ReviewChip.values()) {
            assertEquals(expected.get(chip.id()), read(new PageParams(0, 50), chip, marker, false).total(), chip.id());
        }
        ReviewPage everything = read(new PageParams(0, 50), null, marker, false);
        assertEquals(11, everything.total());
        expected.forEach((chip, added) -> assertEquals(before.get(chip) + added, everything.counts().get(chip), chip));
    }

    @Test
    void theSearchMatchesEachField() throws Exception {
        String marker = marker();
        String id = seed(marker, "completed");
        String unique = "CANARY-" + UUID.randomUUID().toString().substring(0, 8);
        for (String field : List.of("slug", "author", "commit_sha", "source_branch")) {
            sql("UPDATE review_status SET " + field + " = ? WHERE review_id = ?", unique + "-" + field, id);
            assertEquals(List.of(id), idsOf(read(new PageParams(0, 50), null, unique + "-" + field, false)), field);
        }
        assertEquals(List.of(id), idsOf(read(new PageParams(0, 50), null, marker.toLowerCase(), false)), "title, any case");
        long pr = Long.parseLong(id.substring(id.lastIndexOf('#') + 1));
        assertTrue(idsOf(read(new PageParams(0, 200), null, Long.toString(pr), false)).contains(id), "pr number");
    }

    @Test
    void wildcardsInASearchAreMatchedAsText() throws Exception {
        String marker = marker();
        String percent = seed(marker + " 50% off", "completed");
        seed(marker + " 50x off", "completed");
        String underscore = seed(marker + " a_b", "completed");
        seed(marker + " axb", "completed");

        assertEquals(List.of(percent), idsOf(read(new PageParams(0, 50), null, marker + " 50%", false)));
        assertEquals(List.of(underscore), idsOf(read(new PageParams(0, 50), null, marker + " a_b", false)));
    }

    @Test
    void archivedReviewsAreInScopeOnlyWhenAsked() throws Exception {
        String marker = marker();
        Map<String, Long> before = read(new PageParams(0, 1), null, null, true).counts();
        String live = seed(marker, "completed");
        String archived = seed(marker, "completed");
        sql("UPDATE review_status SET archived_at = now() WHERE review_id = ?", archived);

        assertEquals(List.of(live), idsOf(read(new PageParams(0, 50), null, marker, false)));
        ReviewPage withArchived = read(new PageParams(0, 50), null, marker, true);
        assertEquals(2, withArchived.total());
        assertEquals(before.get("all") + 2, withArchived.counts().get("all"));
    }

    @Test
    void tilesCoverTheScopeWhateverTheChipAndSearch() throws Exception {
        String marker = marker();
        Instant todayFrom = Instant.now().minus(1, ChronoUnit.HOURS);
        ReviewPage.Tiles before = projection.listPage(query(new PageParams(0, 1), null, null, todayFrom)).tiles();
        seed(marker, "completed");
        sql("UPDATE review_status SET updated_at = ? WHERE review_id = ?", todayFrom.minus(1, ChronoUnit.HOURS),
                seed(marker, "completed"));
        seed(marker, "reviewing");
        seed(marker, "failed");

        ReviewPage.Tiles after = projection.listPage(query(new PageParams(0, 1), ReviewChip.CLOSED, "CANARY-none", todayFrom)).tiles();
        assertEquals(before.completedToday() + 1, after.completedToday());
        assertEquals(before.inFlight() + 1, after.inFlight());
        assertEquals(before.needsAttention() + 1, after.needsAttention());
    }

    @Test
    void aPagePastTheEndIsEmptyAndKeepsTheRealTotal() throws Exception {
        String marker = marker();
        seed(marker, "completed");
        ReviewPage answer = read(new PageParams(200, 50), null, marker, false);
        assertTrue(answer.items().isEmpty());
        assertEquals(1, answer.total());
    }

    private ReviewPage read(PageParams page, ReviewChip chip, String search, boolean includeArchived) {
        return projection.listPage(new ReviewListQuery(page, chip, search, includeArchived, LONG_AGO));
    }

    private static ReviewListQuery query(PageParams page, ReviewChip chip, String search, Instant todayFrom) {
        return new ReviewListQuery(page, chip, search, false, todayFrom);
    }

    private static String marker() {
        return "CANARY-" + UUID.randomUUID();
    }

    private static List<String> idsOf(ReviewPage page) {
        return page.items().stream().map(ReviewSummary::id).toList();
    }

    /** A review titled with the test's marker, built through the projection's own writer. */
    private String seed(String title, String status) {
        long pr = ReviewFixtures.newPr();
        String reviewId = ReviewFixtures.reviewIdFor(pr);
        projection.claimRepository(reviewId, ReviewFixtures.repositoryId(), ReviewFixtures.REPO_REF, pr);
        projection.registerHeader(reviewId, ReviewFixtures.REPO_REF, pr, title, "TEST-AUTHOR", "TEST-AUTHOR-ID",
                "TEST-SOURCE", "TEST-TARGET", "TESTSHA" + pr, "http://example.invalid/pr/" + pr, "github", status, 0);
        sql("UPDATE review_status SET status = ? WHERE review_id = ?", status, reviewId);
        return reviewId;
    }

    private void sql(String statement, Object... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(statement)) {
            for (int i = 0; i < values.length; i++) {
                Object value = values[i] instanceof Instant at ? java.sql.Timestamp.from(at) : values[i];
                ps.setObject(i + 1, value);
            }
            ps.executeUpdate();
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("TEST setup failed: " + statement, e);
        }
    }
}
