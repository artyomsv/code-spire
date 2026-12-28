package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.readmodel.ReviewListQuery.PullRequests;
import dev.codespire.orchestrator.web.PageParams;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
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
 * {@code CANARY-} title and searches for it; counts, which cover every review, are compared as deltas.
 */
@QuarkusTest
class ReviewListPageIT {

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
            ReviewPage answer = live(new PageParams(page * 50, 50), null, marker);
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
        assertEquals(expected, idsOf(live(new PageParams(0, 50), null, marker)));
        assertEquals(expected, idsOf(live(new PageParams(0, 50), null, marker)));
        assertEquals(expected.subList(1, 3), idsOf(live(new PageParams(1, 50), null, marker)));
    }

    @Test
    void eachChipFiltersAndCountsCoverEveryChip() throws Exception {
        String marker = marker();
        Map<String, Long> before = live(new PageParams(0, 1), null, null).counts();
        for (String status : ReviewChip.KNOWN_STATUSES) {
            seed(marker, status);
        }
        String degraded = seed(marker, "completed");
        sql("UPDATE review_status SET degraded = TRUE WHERE review_id = ?", degraded);
        sql("UPDATE review_status SET degraded = TRUE WHERE review_id = ?", seed(marker, "reviewing"));

        Map<String, Long> expected = Map.of("reviewing", 3L, "completed", 1L, "failed", 3L, "closed", 4L, "all", 11L);
        for (ReviewChip chip : ReviewChip.values()) {
            assertEquals(expected.get(chip.id()), live(new PageParams(0, 50), chip, marker).total(), chip.id());
        }
        ReviewPage everything = live(new PageParams(0, 50), null, marker);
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
            assertEquals(List.of(id), idsOf(live(new PageParams(0, 50), null, unique + "-" + field)), field);
        }
        assertEquals(List.of(id), idsOf(live(new PageParams(0, 50), null, marker.toLowerCase())), "title, any case");
        long pr = Long.parseLong(id.substring(id.lastIndexOf('#') + 1));
        assertTrue(idsOf(live(new PageParams(0, 200), null, Long.toString(pr))).contains(id), "pr number");
    }

    @Test
    void wildcardsInASearchAreMatchedAsText() throws Exception {
        String marker = marker();
        String percent = seed(marker + " 50% off", "completed");
        seed(marker + " 50x off", "completed");
        String underscore = seed(marker + " a_b", "completed");
        seed(marker + " axb", "completed");

        assertEquals(List.of(percent), idsOf(live(new PageParams(0, 50), null, marker + " 50%")));
        assertEquals(List.of(underscore), idsOf(live(new PageParams(0, 50), null, marker + " a_b")));
    }

    @Test
    void archivedReviewsAreInScopeOnlyWhenAsked() throws Exception {
        String marker = marker();
        Map<String, Long> before = withArchived(new PageParams(0, 1), null, null).counts();
        String live = seed(marker, "completed");
        String archived = seed(marker, "completed");
        sql("UPDATE review_status SET archived_at = now() WHERE review_id = ?", archived);

        assertEquals(List.of(live), idsOf(live(new PageParams(0, 50), null, marker)));
        ReviewPage withArchived = withArchived(new PageParams(0, 50), null, marker);
        assertEquals(2, withArchived.total());
        assertEquals(before.get("all") + 2, withArchived.counts().get("all"));
    }

    /** Merged and closed pull requests leave the rows, the total and the counts; an archived row follows its own choice. */
    @Test
    void openOnlyLeavesOutMergedAndClosedPullRequests() throws Exception {
        String marker = marker();
        Map<String, Long> before = openLive(null).counts();
        String open = seed(marker, "completed");
        String merged = seed(marker, "completed");
        String closed = seed(marker, "failed");
        String archived = seed(marker, "completed");
        sql("UPDATE review_status SET pr_state = 'MERGED' WHERE review_id = ?", merged);
        sql("UPDATE review_status SET pr_state = 'CLOSED' WHERE review_id = ?", closed);
        sql("UPDATE review_status SET pr_state = 'MERGED', archived_at = now() WHERE review_id = ?", archived);

        ReviewPage answer = openLive(marker);
        assertEquals(List.of(open), idsOf(answer));
        assertEquals(1, answer.total());
        assertEquals(before.get("all") + 1, answer.counts().get("all"));
        assertEquals(before.get("completed") + 1, answer.counts().get("completed"));
        assertEquals(before.get("failed"), answer.counts().get("failed"));
        assertEquals(Set.of(open, archived), Set.copyOf(idsOf(openAndArchived(marker))));
        assertEquals(Set.of(open, merged, closed), Set.copyOf(idsOf(live(new PageParams(0, 50), null, marker))));
    }

    /** The repository is a scope: the rows, the total and the chip counts follow it; the menu still lists the others. */
    @Test
    void aRepositoryNarrowsTheRowsAndTheCountsButNotTheMenu() throws Exception {
        String marker = marker();
        String slug = "CANARY-" + UUID.randomUUID();
        String mine = seed(marker, "completed");
        sql("UPDATE review_status SET slug = ? WHERE review_id = ?", slug, mine);
        String other = seed(marker, "failed");
        String otherForge = seed(marker, "completed");
        sql("UPDATE review_status SET slug = ?, provider_type = 'gitlab' WHERE review_id = ?", slug, otherForge);

        String key = "github:" + ReviewFixtures.WS + "/" + slug;
        ReviewPage answer = inRepository(key, marker, false);
        assertEquals(List.of(mine), idsOf(answer));
        assertEquals(1, answer.total());
        assertEquals(1L, answer.counts().get("all"));
        assertEquals(1L, answer.counts().get("completed"));
        assertEquals(0L, answer.counts().get("failed"));
        List<String> keys = answer.repositories().stream().map(ReviewPage.Repository::key).toList();
        assertTrue(keys.containsAll(List.of(key, "gitlab:" + ReviewFixtures.WS + "/" + slug,
                "github:" + ReviewFixtures.WS + "/" + ReviewFixtures.REPO)), keys.toString());
        assertTrue(idsOf(inRepository(null, marker, false)).contains(other), "no repository: every one");
        assertEquals(0, inRepository("github:CANARY-none/CANARY-none", marker, false).total());

        sql("UPDATE review_status SET archived_at = now() WHERE review_id = ?", mine);
        assertTrue(inRepository(null, marker, false).repositories().stream().noneMatch(r -> r.key().equals(key)),
                "a repository with archived reviews only is not in the live menu");
        assertEquals(List.of(mine), idsOf(inRepository(key, marker, true)));
    }

    @Test
    void aPagePastTheEndIsEmptyAndKeepsTheRealTotal() throws Exception {
        String marker = marker();
        seed(marker, "completed");
        ReviewPage answer = live(new PageParams(200, 50), null, marker);
        assertTrue(answer.items().isEmpty());
        assertEquals(1, answer.total());
    }

    /** A page of live reviews only, as the list asks by default. */
    private ReviewPage live(PageParams page, ReviewChip chip, String search) {
        return projection.listPage(new ReviewListQuery(page, chip, search, false, PullRequests.ANY_STATE, null));
    }

    /** A page that includes archived reviews, as Show archived asks. */
    private ReviewPage withArchived(PageParams page, ReviewChip chip, String search) {
        return projection.listPage(new ReviewListQuery(page, chip, search, true, PullRequests.ANY_STATE, null));
    }

    /** A page of open pull requests, as the list asks before Show merged and closed. */
    private ReviewPage openLive(String search) {
        return projection.listPage(new ReviewListQuery(new PageParams(0, 50), null, search, false, PullRequests.OPEN, null));
    }

    private ReviewPage openAndArchived(String search) {
        return projection.listPage(new ReviewListQuery(new PageParams(0, 50), null, search, true, PullRequests.OPEN, null));
    }

    private ReviewPage inRepository(String key, String search, boolean includeArchived) {
        return projection.listPage(new ReviewListQuery(new PageParams(0, 50), null, search, includeArchived,
                PullRequests.ANY_STATE, key));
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
