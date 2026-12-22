package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.scm.RepoRef;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The conflict of a waiting review (V158), from the write to the list row and the detail page that name it. */
@QuarkusTest
class ChecksConflictsTest {

    private static final MergeState CONFLICT = new MergeState(true, "TEST-main", "c".repeat(40));
    private static final MergeState MERGEABLE = new MergeState(false, "TEST-main", "c".repeat(40));

    @Inject ChecksConflicts conflicts;
    @Inject ChecksWaitStore waits;
    @Inject ReviewProjection projection;
    @Inject DataSource dataSource;

    private final long pr = ReviewFixtures.newPr();
    private final String reviewId = ReviewFixtures.reviewIdFor(pr);
    private final String head = "TESTSHA" + pr;

    @BeforeEach
    void aWaitingReview() {
        ReviewFixtures.seedFailedReview(projection, pr);
        execute("UPDATE review_status SET status = ? WHERE review_id = ?", ChecksWaitStatus.WAITING);
        waits.register(run(1));
    }

    /** The module shares one database: no wait is left for another test's sweep. */
    @AfterEach
    void noWaitIsLeft() {
        execute("DELETE FROM review_checks_wait WHERE head_commit = ? AND review_id = ?", head);
    }

    @Test
    void theListAndTheDetailNameTheConflictUntilItIsGone() {
        assertFalse(row().waitsOnConflict());
        conflicts.record(run(1).run(), CONFLICT);
        assertTrue(row().waitsOnConflict());
        assertTrue(detailWaitsOnConflict());
        conflicts.record(run(1).run(), null);
        assertTrue(row().waitsOnConflict(), "an answer that is not known erases nothing");
        conflicts.record(run(1).run(), MERGEABLE);
        assertFalse(row().waitsOnConflict());
        assertFalse(detailWaitsOnConflict());
    }

    @Test
    void aNewRoundStartsWithoutTheLastOnesConflict() {
        conflicts.record(run(1).run(), CONFLICT);
        waits.register(run(2));
        assertFalse(row().waitsOnConflict());
        conflicts.record(run(1).run(), CONFLICT);
        assertFalse(row().waitsOnConflict(), "an earlier run's late read changes nothing");
    }

    @Test
    void aStartedReviewWaitsOnNothing() {
        conflicts.record(run(1).run(), CONFLICT);
        execute("UPDATE review_checks_wait SET state = ? WHERE review_id = ?", "started");
        execute("UPDATE review_status SET status = ? WHERE review_id = ?", "reviewing");
        assertFalse(row().waitsOnConflict());
        assertFalse(detailWaitsOnConflict());
    }

    private ReviewSummary row() {
        return projection.listPage(new ReviewListQuery(new PageParams(0, 1), null, head, false, null)).items().getFirst();
    }

    private boolean detailWaitsOnConflict() {
        ReviewSummary row = row();
        return projection.loadDetail(row.workspace(), row.slug(), pr).orElseThrow().waitsOnConflict();
    }

    private ChecksWait run(int round) {
        return new ChecksWait(reviewId, UUID.randomUUID(), head, round, false, Instant.now(), Stage.WAITING, null);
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
