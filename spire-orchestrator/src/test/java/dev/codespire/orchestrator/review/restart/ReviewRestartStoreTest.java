package dev.codespire.orchestrator.review.restart;

import dev.codespire.orchestrator.attention.AttentionQueries;
import dev.codespire.orchestrator.readmodel.ReviewDetail;
import dev.codespire.orchestrator.readmodel.ReviewFixtures;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.review.restart.ReviewRestart.Failure;
import dev.codespire.orchestrator.review.restart.ReviewRestart.State;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The restart row's SQL against the real schema (V139), and the two reads that show it: the review page and the bell.
 * V216 adds the per-head safety allowance, claimed in the same transaction as the restart.
 */
@QuarkusTest
class ReviewRestartStoreTest {

    private static final ReviewRestarts.Policy SAFETY =
            new ReviewRestarts.Policy(Duration.ZERO, FailureOutlook.PROMPT_SAFETY_REFUSED);
    private static final String HEAD = "TESTSHA";
    private static final Instant SINCE = Instant.EPOCH;

    @Inject ReviewRestartStore store;
    @Inject ReviewProjection projection;
    @Inject AttentionQueries attention;
    @Inject DataSource dataSource;

    private long pr;
    private String reviewId;

    /** A review that failed in round 2. */
    @BeforeEach
    void aFailedReview() throws SQLException {
        pr = ReviewFixtures.newPr();
        reviewId = ReviewFixtures.reviewIdFor(pr);
        ReviewFixtures.seedFailedReview(projection, pr);
        execute("UPDATE review_status SET run_round = 2 WHERE review_id = ?", reviewId);
    }

    @AfterEach
    void removeRestart() throws SQLException {
        execute("DELETE FROM review_safety_restart WHERE review_id = ?", reviewId);
        execute("DELETE FROM review_restart WHERE review_id = ?", reviewId);
    }

    @Test
    void competingRefusalsWriteOneScheduleAndRememberItsRound() throws Exception {
        CyclicBarrier ready = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = pool.submit(() -> awaitAndSchedule(ready, 2));
            Future<Boolean> second = pool.submit(() -> awaitAndSchedule(ready, 3));
            boolean won = first.get(15, TimeUnit.SECONDS);
            assertEquals(!won, second.get(15, TimeUnit.SECONDS));
            assertEquals(won ? 2 : 3, row().round());
        }
        int origin = row().round();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT round FROM review_safety_restart WHERE review_id = ? AND head_commit = ?")) {
            statement.setString(1, reviewId);
            statement.setString(2, HEAD);
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(origin, rows.getInt(1));
                assertFalse(rows.next());
            }
        }
    }

    private boolean awaitAndSchedule(CyclicBarrier ready, int round) throws Exception {
        ready.await(10, TimeUnit.SECONDS);
        return store.scheduleSafety(restart(round, 1));
    }

    @Test
    void aLostOrFailedScheduleRollsBackTheClaim() {
        store.scheduleEnded(restart(2, 1), EndReason.CANCELLED);
        assertFalse(store.scheduleSafety(restart(1, 1)));
        assertFalse(store.scheduleSafety(restart(2, 1)));
        assertEquals(State.ENDED, row().state());
        // V139 rejects number zero after the allowance insert.
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> store.scheduleSafety(restart(3, 0)));
        assertTrue(failure.getMessage().contains(reviewId + " round 3"));
        assertTrue(failure.getMessage().contains("Check the stored restart before retrying"));
        assertEquals(2, row().round());
        assertTrue(store.scheduleSafety(restart(3, 1)));
    }

    @Test
    void aFreshServiceAfterManualResetStillHonoursTheAllowanceForThisReviewOnly() throws SQLException {
        assertTrue(store.scheduleSafety(restart(2, 1)));
        ReviewRestarts fresh = new ReviewRestarts();
        fresh.store = new ReviewRestartStore();
        fresh.store.dataSource = dataSource;
        fresh.forget(reviewId);
        RestartFakes ports = new RestartFakes() {};
        ports.state = RestartFakes.reviewing(HEAD, 3, "rerun");
        fresh.lifecycle = ports.lifecycle();
        fresh.settings = ports.settings();
        fresh.projection = ports.projection();
        assertTrue(fresh.schedule(reviewId, HEAD, SAFETY).isEmpty());
        assertTrue(store.find(reviewId).isEmpty());
        assertTrue(ports.history.isEmpty());
        ports.state = RestartFakes.reviewing(RestartFakes.NEXT_HEAD, 4, "push");
        assertTrue(fresh.schedule(reviewId, RestartFakes.NEXT_HEAD, SAFETY).isPresent());
        ports.state = RestartFakes.reviewing(HEAD, 5, "push");
        assertTrue(fresh.schedule(reviewId, HEAD, SAFETY).isEmpty());
        assertEquals(4, row().round());

        String other = ReviewFixtures.reviewIdFor(ReviewFixtures.newPr());
        try {
            assertTrue(fresh.schedule(other, HEAD, SAFETY).isPresent());
        } finally {
            execute("DELETE FROM review_safety_restart WHERE review_id = ?", other);
            execute("DELETE FROM review_restart WHERE review_id = ?", other);
        }
    }

    @Test
    void aRowIsReplacedOnlyByALaterRound() {
        store.schedule(restart(2, 1));
        store.schedule(restart(2, 9));
        assertEquals(1, row().number(), "a redelivered failure changes nothing");
        store.scheduleEnded(restart(1, 9), EndReason.MAXIMUM);
        assertEquals(State.SCHEDULED, row().state(), "an earlier round changes nothing");
        store.scheduleEnded(restart(3, 2), EndReason.MAXIMUM);
        assertEquals(State.ENDED, row().state());
        store.schedule(restart(4, 3));
        assertEquals(State.SCHEDULED, row().state(), "an ended row is replaced, its reason with it");
        assertEquals(new Failure(reviewId, HEAD, 4), row().failure());
        assertEquals(SINCE, row().since());
    }

    @Test
    void aDueRestartIsClaimedOncePerLease() throws SQLException {
        store.schedule(restart(2, 1));
        assertTrue(mine(store.claimDue(1000)).isEmpty(), "not due yet");
        dueNow();
        assertTrue(mine(store.claimUnfinished(1000)).isEmpty(), "nothing was claimed before");
        ReviewRestart claimed = mine(store.claimDue(1000)).getFirst();
        assertEquals(State.STARTING, claimed.state());
        assertTrue(mine(store.claimDue(1000)).isEmpty(), "its claimant has the lease");
        dueNow();
        assertEquals(1, mine(store.claimUnfinished(1000)).size(), "left by its claimant, it is finished");
    }

    @Test
    void aStartedOrEndedRestartIsNeverClaimed() throws SQLException {
        ReviewRestart claimed = claimed();
        store.finish(claimed);
        dueNow();
        assertTrue(mine(store.claimDue(1000)).isEmpty());
        assertEquals(State.STARTED, row().state());
        assertFalse(store.end(claimed, EndReason.MOVED_ON), "it moved since it was observed");
    }

    @Test
    void aPutOffRestartKeepsItsNumberAndLosesItsStartMode() throws SQLException {
        ReviewRestart claimed = claimed();
        assertEquals(Optional.empty(), store.startModeOf(claimed));
        store.recordStartMode(claimed, true);
        assertEquals(Optional.of(true), store.startModeOf(claimed));
        store.putOff(claimed, Duration.ofMinutes(15));
        assertEquals(State.SCHEDULED, row().state());
        assertEquals(1, row().number());
        assertTrue(row().dueAt().isAfter(Instant.now().plus(Duration.ofMinutes(13))), row().dueAt().toString());
        dueNow();
        assertEquals(Optional.empty(), store.startModeOf(mine(store.claimDue(1000)).getFirst()));
    }

    @Test
    void aShorterIntervalBringsAScheduledRestartForwardOnly() {
        store.schedule(restart(2, 1));
        Instant due = row().dueAt();
        store.bringForward(Duration.ofHours(2));
        assertEquals(due, row().dueAt(), "never later");
        store.bringForward(Duration.ofMinutes(5));
        assertTrue(row().dueAt().isBefore(due));
    }

    @Test
    void switchingOffEndsScheduledRestartsAndLeavesClaimedOnes() throws SQLException {
        store.schedule(restart(2, 1));
        assertEquals(1, mine(store.endScheduled(EndReason.SWITCHED_OFF)).size());
        assertEquals(State.ENDED, row().state());
        store.schedule(restart(3, 1));
        dueNow();
        store.claimDue(1000);
        assertTrue(mine(store.endScheduled(EndReason.SWITCHED_OFF)).isEmpty());
    }

    @Test
    void aReRunForgetsTheSeries() {
        store.schedule(restart(2, 1));
        store.forget(reviewId);
        assertTrue(store.find(reviewId).isEmpty());
    }

    /** The page shows the restart of the failed round it shows, and no other. */
    @Test
    void theReviewPageShowsTheRestartOfItsFailedRound() throws SQLException {
        assertNull(detail().restart());
        store.schedule(restart(2, 1));
        assertEquals("scheduled", detail().restart().state());
        assertEquals(1, detail().restart().number());
        assertEquals(3, detail().restart().maximum());
        execute("UPDATE review_status SET run_round = 3 WHERE review_id = ?", reviewId);
        assertNull(detail().restart(), "a later round's failure has its own");
        store.scheduleEnded(restart(3, 4), EndReason.MAXIMUM);
        assertEquals("ended", detail().restart().state());
        assertEquals("maximum", detail().restart().endReason());
        execute("UPDATE review_status SET status = 'reviewing' WHERE review_id = ?", reviewId);
        assertNull(detail().restart(), "a review in progress has none");
    }

    /** Nobody has to act while a restart is pending; when it ends without a round, somebody does. */
    @Test
    void theBellIsQuietOnlyWhileTheFailedRoundsRestartIsPending() throws SQLException {
        assertTrue(raised(), "a failed review raises attention");
        store.schedule(restart(2, 1));
        assertFalse(raised(), "scheduled");
        execute("UPDATE review_status SET run_round = 3 WHERE review_id = ?", reviewId);
        assertTrue(raised(), "another round's restart hides nothing");
        execute("UPDATE review_status SET run_round = 2 WHERE review_id = ?", reviewId);
        dueNow();
        ReviewRestart claimed = mine(store.claimDue(1000)).getFirst();
        assertFalse(raised(), "starting");
        store.end(claimed, EndReason.WINDOW);
        assertTrue(raised(), "ended");
    }

    private ReviewRestart claimed() throws SQLException {
        store.schedule(restart(2, 1));
        dueNow();
        return mine(store.claimDue(1000)).getFirst();
    }

    private ReviewRestart restart(int round, int number) {
        return new ReviewRestart(new Failure(reviewId, HEAD, round), number, SINCE,
                Instant.now().plus(Duration.ofHours(1)), State.SCHEDULED);
    }

    private ReviewRestart row() {
        return store.find(reviewId).orElseThrow();
    }

    private ReviewDetail detail() {
        return projection.loadDetail(ReviewFixtures.WS, ReviewFixtures.REPO, pr).orElseThrow();
    }

    /** Only this review's rows: the module shares one database, and a sweep claims other suites' rows. */
    private List<ReviewRestart> mine(List<ReviewRestart> restarts) {
        return restarts.stream().filter(restart -> restart.reviewId().equals(reviewId)).toList();
    }

    private boolean raised() {
        String subject = ReviewFixtures.WS + "/" + ReviewFixtures.REPO + "#" + pr;
        return attention.collect().stream()
                .anyMatch(row -> "REVIEW_FAILED".equals(row.code()) && subject.equals(row.subject()));
    }

    private void dueNow() throws SQLException {
        execute("UPDATE review_restart SET due_at = now() - interval '1 second' WHERE review_id = ?", reviewId);
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            statement.executeUpdate();
        }
    }
}
