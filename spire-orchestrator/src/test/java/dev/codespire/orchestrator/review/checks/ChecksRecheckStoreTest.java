package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The skipped rows' SQL against the real schema (V121, V135): the first recheck a skip's completion sets, the sweep's
 * window, and the revival claim's compare-and-set. Sequential calls: these prove the SQL predicates, not concurrency.
 */
@QuarkusTest
class ChecksRecheckStoreTest {

    private static final String HEAD = "a".repeat(40);
    private static final String NEXT_HEAD = "b".repeat(40);
    /** Slack for the seconds between the write and the read of a due time. */
    private static final long SLACK_SECONDS = 60;

    @Inject ChecksWaitStore waits;
    @Inject ChecksRecheckStore store;
    @Inject AutomaticRestartSettings settings;
    @Inject DataSource dataSource;

    private final String workspace = "TEST-" + UUID.randomUUID();
    private final String reviewId = "github:" + workspace + "/TEST-repo#7";
    private final UUID repositoryId = UUID.randomUUID();

    @BeforeEach
    void seedReview() throws SQLException {
        execute("INSERT INTO review_status (review_id, workspace, slug, pr_id, status) VALUES (?, ?, 'TEST-repo', 7, ?)",
                reviewId, workspace, ChecksWaitStatus.WAITING);
        execute("INSERT INTO event_log (event_id, stream_id, sequence, event_type, payload, occurred_at)"
                + " VALUES (?, ?, 1, 'ReviewRequested', '\\x7b7d'::bytea, now())", UUID.randomUUID(), reviewId);
    }

    @AfterEach
    void removeReview() throws SQLException {
        execute("DELETE FROM app_setting WHERE key = ?", AutomaticRestartSettings.KEY);
        execute("DELETE FROM review_checks_wait WHERE review_id = ?", reviewId);
        execute("DELETE FROM review_status WHERE workspace = ?", workspace);
        execute("DELETE FROM event_log WHERE stream_id = ?", reviewId);
    }

    @Test
    void aSkipsFirstRecheckIsDueAfterTheRecheckInterval() throws SQLException {
        skip();
        long in = nextReadIn();
        long recheck = AutomaticRestart.DEFAULT.interval().toSeconds();
        assertTrue(in <= recheck && in > recheck - SLACK_SECONDS, "first recheck in " + in + " s");
    }

    @Test
    void aSkippedRunIsDueForARecheckOnlyInsideItsWindow() throws SQLException {
        skip();
        assertEquals(List.of(Stage.SKIPPED), store.skippedOn(repositoryId, HEAD).stream().map(ChecksWait::stage).toList());
        assertTrue(store.skippedOn(repositoryId, NEXT_HEAD).isEmpty());
        assertTrue(waits.waitingOn(repositoryId, HEAD).isEmpty(), "a skipped run is not a waiting one");
        assertTrue(mine(store.claimDue(1000)).isEmpty(), "not due before its first recheck");
        dueNow();
        assertEquals(Stage.SKIPPED, mine(store.claimDue(1000)).getFirst().stage());
        long in = nextReadIn();
        long recheck = AutomaticRestart.DEFAULT.interval().toSeconds();
        assertTrue(in <= recheck && in > recheck - SLACK_SECONDS, "the recheck cadence: " + in + " s");
        dueNow();
        execute("UPDATE review_checks_wait SET waiting_since = now() - make_interval(secs => ?) WHERE review_id = ?",
                (double) AutomaticRestart.DEFAULT.window().plusMinutes(1).toSeconds(), reviewId);
        assertTrue(mine(store.claimDue(1000)).isEmpty(), "past its window the sweep leaves it");
        assertEquals(1, store.skippedOn(repositoryId, HEAD).size(), "a webhook still finds it");
    }

    /** The interval, the window and the switch come from Settings, General, read on every sweep. */
    @Test
    void theSweepFollowsTheSettings() throws SQLException {
        settings.set(new AutomaticRestart(true, true, 60, 1, 3));
        skip();
        long in = nextReadIn();
        assertTrue(in <= 3600 && in > 3600 - SLACK_SECONDS, "first recheck in " + in + " s");
        store.bringForward(java.time.Duration.ofMinutes(5));
        assertTrue(nextReadIn() <= 300, "a shorter interval is not held up by the old one");
        dueNow();
        settings.set(new AutomaticRestart(false, true, 60, 1, 3));
        assertTrue(mine(store.claimDue(1000)).isEmpty(), "switched off");
        settings.set(new AutomaticRestart(true, true, 60, 1, 3));
        assertEquals(1, mine(store.claimDue(1000)).size());
        dueNow();
        execute("UPDATE review_checks_wait SET waiting_since = now() - interval '61 minutes' WHERE review_id = ?", reviewId);
        assertTrue(mine(store.claimDue(1000)).isEmpty(), "past the one-hour window");
    }

    @Test
    void aRevivalIsClaimedOnceAndAnUnfinishedOneIsDueAtAnyAge() throws SQLException {
        ChecksWait skipped = skip();
        assertTrue(store.claimRevival(skipped));
        assertFalse(store.claimRevival(skipped), "one claimant");
        assertEquals("reviving", state());
        assertTrue(store.skippedOn(repositoryId, HEAD).isEmpty());
        execute("UPDATE review_checks_wait SET waiting_since = now() - make_interval(secs => ?) WHERE review_id = ?",
                (double) AutomaticRestart.DEFAULT.window().plusMinutes(1).toSeconds(), reviewId);
        dueNow();
        assertEquals(Stage.REVIVING, mine(store.claimDue(1000)).getFirst().stage());
    }

    @Test
    void aRevivalMovesOnlyFromTheStageAndRoundItObserved() throws SQLException {
        ChecksWait skipped = skip();
        ChecksWait reviving = skipped.at(Stage.REVIVING);
        store.finishRevival(reviving);
        assertEquals("skipped", state(), "nothing claimed, nothing finished");
        assertTrue(store.claimRevival(skipped));
        store.restoreSkipped(new ChecksWait(reviewId, repositoryId, HEAD, 2, true, Instant.now(), Stage.REVIVING, null));
        assertEquals("reviving", state(), "another round's restore moves nothing");
        store.finishRevival(reviving);
        assertEquals("revived", state());
        dueNow();
        assertTrue(mine(store.claimDue(1000)).isEmpty(), "a finished revival is never claimed");
    }

    /** The start mode is kept only on the claimed revival of that round, and a move clears it. */
    @Test
    void aRevivalsStartModeIsKeptOnlyWhileItIsClaimed() throws SQLException {
        ChecksWait skipped = skip();
        ChecksWait reviving = skipped.at(Stage.REVIVING);
        store.recordStartMode(reviving, true);
        assertEquals(Optional.empty(), store.startModeOf(reviving), "no claim, no mode");
        assertTrue(store.claimRevival(skipped));
        assertEquals(Optional.empty(), store.startModeOf(reviving), "not fixed yet");
        store.recordStartMode(reviving, false);
        assertEquals(Optional.of(false), store.startModeOf(reviving));
        store.recordStartMode(reviving, true);
        assertEquals(Optional.of(true), store.startModeOf(reviving));
        store.restoreSkipped(reviving);
        assertTrue(store.claimRevival(skipped));
        assertEquals(Optional.empty(), store.startModeOf(reviving), "a new claim starts with no mode");
    }

    /** Run 1 on HEAD waited and was skipped, as the outcomes leave it. */
    private ChecksWait skip() {
        ChecksWait wait = new ChecksWait(reviewId, repositoryId, HEAD, 1, true, Instant.now(), Stage.WAITING, null);
        waits.register(wait);
        assertTrue(waits.claim(wait.skipping("TEST-build")));
        waits.finish(wait.skipping("TEST-build"));
        return wait.at(Stage.SKIPPED);
    }

    private void dueNow() throws SQLException {
        execute("UPDATE review_checks_wait SET next_read_at = now() - interval '1 second' WHERE review_id = ?", reviewId);
    }

    private long nextReadIn() throws SQLException {
        return Long.parseLong(text("SELECT EXTRACT(EPOCH FROM next_read_at - now())::bigint FROM review_checks_wait"
                + " WHERE review_id = ?"));
    }

    private String state() throws SQLException {
        return text("SELECT state FROM review_checks_wait WHERE review_id = ?");
    }

    /** The first column of this review's row under {@code sql}, as text. */
    private String text(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, reviewId);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next(), "the review's row");
                return result.getString(1);
            }
        }
    }

    private List<ChecksWait> mine(List<ChecksWait> claimed) {
        return claimed.stream().filter(w -> w.reviewId().equals(reviewId)).toList();
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            statement.executeUpdate();
        }
    }
}
