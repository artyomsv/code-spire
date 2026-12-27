package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.orchestrator.readmodel.CheckCounts;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewListQuery;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewSummary;
import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;
import dev.codespire.orchestrator.web.PageParams;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The check counts of a waiting or skipped review (V140), from the write to the list row that shows them. */
@QuarkusTest
class ChecksProgressTest {

    private static final CheckCounts PENDING = new CheckCounts(4, 1, 9);
    private static final CheckCounts RED = new CheckCounts(9, 2, 9);

    @Inject ChecksProgress progress;
    @Inject ChecksWaitStore waits;
    @Inject ReviewProjection projection;
    @Inject DataSource dataSource;

    private final long pr = ReviewFixtures.newPr();
    private final String reviewId = ReviewFixtures.reviewIdFor(pr);
    private final String head = "TESTSHA" + pr;

    @BeforeEach
    void aWaitingReview() {
        ReviewFixtures.seedFailedReview(projection, pr);
        shows(ChecksWaitStatus.WAITING);
        waits.register(run(1, Stage.WAITING));
    }

    /** The module shares one database: no wait is left for another test's sweep. */
    @AfterEach
    void noWaitIsLeft() {
        execute("DELETE FROM review_checks_wait WHERE head_commit = ? AND review_id = ?", head);
    }

    @Test
    void aWaitingRowCarriesItsCountsAndKeepsItsPlace() {
        assertNull(row().checks(), "no read yet: unknown, not zero");
        Instant updated = row().updatedAt();
        progress.waiting(run(1, Stage.WAITING).run(), PENDING);
        assertEquals(PENDING, row().checks());
        assertEquals(updated, row().updatedAt(), "a finished check does not move the row");
        progress.waiting(run(1, Stage.WAITING).run(), null);
        assertNull(row().checks(), "a read that cannot tell makes them unknown again");
    }

    /** The counts keep the set they cover (V151): the same numbers over another set are a change the list shows. */
    @Test
    void theCountsKeepTheSetTheyCover() {
        CheckCounts required = new CheckCounts(1, 0, 2, CheckScope.REQUIRED);
        progress.waiting(run(1, Stage.WAITING).run(), required);
        assertEquals(required, row().checks());
        CheckCounts all = new CheckCounts(1, 0, 2, CheckScope.ALL);
        progress.waiting(run(1, Stage.WAITING).run(), all);
        assertEquals(all, row().checks());
    }

    /** A slow reader holds older counts than the read that skipped the run; they never replace the skip's. */
    @Test
    void aSkipKeepsTheCountsOfItsOwnRead() {
        progress.waiting(run(1, Stage.WAITING).run(), PENDING);
        state("skipped");
        shows("skipped");
        assertNull(row().checks(), "a skip whose own counts were not stored shows none");
        progress.skipped(run(1, Stage.WAITING).run(), RED);
        progress.waiting(run(1, Stage.WAITING).run(), PENDING);
        assertEquals(RED, row().checks());
    }

    @Test
    void aStartedReviewShowsNone() {
        progress.waiting(run(1, Stage.WAITING).run(), PENDING);
        state("started");
        shows("reviewing");
        assertNull(row().checks());
        shows("completed");
        assertNull(row().checks());
    }

    /** A re-run of the same head is another run: it starts with no counts, and the earlier run's reads change nothing. */
    @Test
    void aNewRoundStartsWithoutTheLastOnesCounts() {
        progress.waiting(run(1, Stage.WAITING).run(), PENDING);
        waits.register(run(2, Stage.WAITING));
        assertNull(row().checks());
        progress.waiting(run(1, Stage.WAITING).run(), PENDING);
        assertNull(row().checks());
    }

    private ReviewSummary row() {
        return projection.listPage(new ReviewListQuery(new PageParams(0, 1), null, head, false,
                ReviewListQuery.PullRequests.ANY_STATE, null)).items().getFirst();
    }

    private ChecksWait run(int round, Stage stage) {
        return new ChecksWait(reviewId, UUID.randomUUID(), head, round, false, Instant.now(), stage, null);
    }

    private void shows(String status) {
        execute("UPDATE review_status SET status = ? WHERE review_id = ?", status);
    }

    private void state(String state) {
        execute("UPDATE review_checks_wait SET state = ? WHERE review_id = ?", state);
    }

    private void execute(String sql, String value) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, value);
            statement.setString(2, reviewId);
            assertEquals(1, statement.executeUpdate());
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
