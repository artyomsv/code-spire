package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewListQuery;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewSummary;
import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;
import dev.codespire.orchestrator.web.PageParams;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The conflict of a waiting review (V158), from the write to the list row and the detail page that name it. */
@QuarkusTest
class ChecksConflictsTest {

    private static final MergeState CONFLICT = new MergeState(true, "TEST-main", "c".repeat(40));
    private static final MergeState MERGEABLE = new MergeState(false, "TEST-main", "c".repeat(40));

    private static final Instant ASKED = Instant.EPOCH.plusSeconds(60);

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
        conflicts.record(run(1).run(), CONFLICT, ASKED);
        assertTrue(row().waitsOnConflict());
        assertTrue(detailWaitsOnConflict());
        conflicts.record(run(1).run(), null, ASKED.plusSeconds(1));
        assertTrue(row().waitsOnConflict(), "an answer that is not known erases nothing");
        conflicts.record(run(1).run(), MERGEABLE, ASKED.plusSeconds(2));
        assertFalse(row().waitsOnConflict());
        assertFalse(detailWaitsOnConflict());
    }

    @Test
    void aNewRoundStartsWithoutTheLastOnesConflict() {
        conflicts.record(run(1).run(), CONFLICT, ASKED);
        waits.register(run(2));
        assertFalse(row().waitsOnConflict());
        conflicts.record(run(1).run(), CONFLICT, ASKED.plusSeconds(1));
        assertFalse(row().waitsOnConflict(), "an earlier run's late read changes nothing");
        assertFalse(conflicts.holdsStart(run(2).run()));
        conflicts.record(run(2).run(), CONFLICT, ASKED.minusSeconds(1));
        assertTrue(row().waitsOnConflict(), "the last round's reads do not count for this one");
    }

    /** The webhook's read asked first and answers last, after the sweep's repeated what was already stored. */
    @Test
    void anOlderReadNeverReplacesANewerOne() {
        conflicts.record(run(1).run(), CONFLICT, ASKED);
        conflicts.record(run(1).run(), CONFLICT, ASKED.plusSeconds(2));
        conflicts.record(run(1).run(), MERGEABLE, ASKED.plusSeconds(1));
        assertTrue(row().waitsOnConflict());
    }

    @Test
    void aConflictHoldsTheStartOncePerRound() {
        assertFalse(conflicts.holdsStart(run(1).run()));
        conflicts.record(run(1).run(), CONFLICT, ASKED);
        assertTrue(conflicts.holdsStart(run(1).run()));
        execute("UPDATE review_checks_wait SET conflicting_since = now() - ?::interval WHERE review_id = ?",
                ChecksWaitDecision.CONFLICT_GRACE.plusSeconds(1).toSeconds() + " seconds");
        assertFalse(conflicts.holdsStart(run(1).run()));
        conflicts.record(run(1).run(), MERGEABLE, ASKED.plusSeconds(1));
        conflicts.record(run(1).run(), CONFLICT, ASKED.plusSeconds(2));
        assertFalse(conflicts.holdsStart(run(1).run()), "a conflict that comes back does not hold the start again");
    }

    /** The start asks and claims in one transaction, so no other read finds a conflict in between. */
    @Test
    void aConflictFoundWhileTheStartIsClaimedWaitsForTheClaim() throws Exception {
        CompletableFuture<Void> found = QuarkusTransaction.requiringNew().call(() -> {
            assertFalse(conflicts.holdsStart(run(1).run()));
            CompletableFuture<Void> recording = CompletableFuture.runAsync(() -> conflicts.record(run(1).run(), CONFLICT, ASKED));
            assertThrows(TimeoutException.class, () -> recording.get(500, TimeUnit.MILLISECONDS));
            execute("UPDATE review_checks_wait SET state = ? WHERE review_id = ?", "starting");
            return recording;
        });
        found.get(10, TimeUnit.SECONDS);
        execute("UPDATE review_checks_wait SET state = ? WHERE review_id = ?", "waiting");
        assertFalse(row().waitsOnConflict(), "a claimed start stores no conflict");
    }

    @Test
    void anUnknownAnswerIsAskedForAgainForAShortTime() {
        assertTrue(conflicts.askAgainSoon(run(1).run()));
        assertEquals(1, dueWithin(ChecksWaitDecision.MERGE_RETRY.toSeconds()));
        assertTrue(conflicts.askAgainSoon(run(1).run()));
        execute("UPDATE review_checks_wait SET merge_unknown_since = now() - ?::interval WHERE review_id = ?",
                ChecksWaitDecision.MERGE_GRACE.plusSeconds(1).toSeconds() + " seconds");
        assertFalse(conflicts.askAgainSoon(run(1).run()));
        waits.register(run(2));
        assertTrue(conflicts.askAgainSoon(run(2).run()), "a new round asks for itself");
        assertFalse(conflicts.askAgainSoon(run(1).run()), "an earlier run's late read changes nothing");
    }

    private int dueWithin(long seconds) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT count(*) FROM review_checks_wait WHERE review_id = ? AND next_read_at <= now() + make_interval(secs => ?)")) {
            statement.setString(1, reviewId);
            statement.setDouble(2, seconds);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    void aStartedReviewWaitsOnNothing() {
        conflicts.record(run(1).run(), CONFLICT, ASKED);
        execute("UPDATE review_checks_wait SET state = ? WHERE review_id = ?", "started");
        execute("UPDATE review_status SET status = ? WHERE review_id = ?", "reviewing");
        assertFalse(row().waitsOnConflict());
        assertFalse(detailWaitsOnConflict());
    }

    private ReviewSummary row() {
        return projection.listPage(new ReviewListQuery(new PageParams(0, 1), null, head, false,
                ReviewListQuery.PullRequests.ANY_STATE, null)).items().getFirst();
    }

    private boolean detailWaitsOnConflict() {
        ReviewSummary row = row();
        return projection.loadDetail(row.workspace(), row.slug(), pr)
                .orElseThrow(() -> new AssertionError("No review detail for " + reviewId)).waitsOnConflict();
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
