package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;
import io.quarkus.narayana.jta.QuarkusTransaction;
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
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The stored mark of a round whose pull request ended (V193), against the real schema: which claims it refuses. */
@QuarkusTest
class ChecksWaitEndsTest {

    private static final Instant BEGAN = Instant.EPOCH.plusSeconds(60);

    @Inject ChecksWaitEnds ends;
    @Inject ChecksWaitStore waits;
    @Inject DataSource dataSource;

    private final String workspace = "TEST-" + UUID.randomUUID();
    private final String reviewId = "github:" + workspace + "/TEST-repo#7";

    @BeforeEach
    void aWaitingReview() {
        execute("INSERT INTO review_status (review_id, workspace, slug, pr_id, status) VALUES (?, ?, 'TEST-repo', 7, ?)",
                reviewId, workspace, ChecksWaitStatus.WAITING);
        startRound(1);
    }

    @AfterEach
    void removeReview() {
        execute("DELETE FROM review_status WHERE workspace = ?", workspace);
        execute("DELETE FROM event_log WHERE stream_id = ?", reviewId);
    }

    @Test
    void theMarkRefusesEveryClaim() {
        ends.ended(wait(1).run(), BEGAN);
        assertFalse(waits.claim(wait(1).at(Stage.STARTING)), "green, or no checks");
        assertFalse(waits.claim(wait(1).unfinished(List.of())), "the timeout");
        assertFalse(waits.claim(wait(1).skipping("TEST-build")), "red");
        assertTrue(waits.isWaiting(reviewId));
    }

    @Test
    void onlyAnOpenReadThatBeganLaterRemovesTheMark() {
        ends.ended(wait(1).run(), BEGAN);
        ends.open(wait(1).run(), BEGAN.minusSeconds(1));
        assertFalse(starts(1), "an older read");
        ends.open(wait(1).run(), BEGAN);
        assertFalse(starts(1), "a read of the same moment");
        ends.open(wait(1).run(), BEGAN.plusSeconds(1));
        assertTrue(starts(1));
    }

    @Test
    void anOlderReadDoesNotMoveTheMarkBack() {
        ends.ended(wait(1).run(), BEGAN.plusSeconds(2));
        ends.ended(wait(1).run(), BEGAN);
        ends.open(wait(1).run(), BEGAN.plusSeconds(1));
        assertFalse(starts(1));
    }

    @Test
    void aNewRoundStartsWithoutTheMark() {
        ends.ended(wait(1).run(), BEGAN);
        startRound(2);
        ends.ended(wait(1).run(), BEGAN.plusSeconds(1));
        assertTrue(starts(2), "neither the old mark nor a late one of the earlier round");
    }

    @Test
    void anEarlierRoundDoesNotRemoveTheMark() {
        startRound(2);
        ends.ended(wait(2).run(), BEGAN);
        ends.open(wait(1).run(), BEGAN.plusSeconds(1));
        waits.drop(wait(1));
        assertFalse(starts(2));
        assertTrue(waits.isWaiting(reviewId));
    }

    /** The time of the transaction would make two reads in one transaction look equally old. */
    @Test
    void theClockGoesOnInsideATransaction() {
        boolean later = QuarkusTransaction.requiringNew().call(() -> {
            Instant first = ends.now();
            return ends.now().isAfter(first);
        });
        assertTrue(later);
    }

    private boolean starts(int round) {
        return waits.claim(wait(round).at(Stage.STARTING));
    }

    /** The aggregate accepted the run, and its wait is recorded, already waiting. */
    private void startRound(int round) {
        execute("INSERT INTO event_log (event_id, stream_id, sequence, event_type, payload, occurred_at)"
                + " VALUES (?, ?, ?, 'ReviewRequested', '\\x7b7d'::bytea, now())", UUID.randomUUID(), reviewId,
                (long) round);
        waits.register(wait(round));
    }

    private ChecksWait wait(int round) {
        return new ChecksWait(reviewId, UUID.randomUUID(), "a".repeat(40), round, true, Instant.now(), Stage.WAITING,
                null);
    }

    private void execute(String sql, Object... parameters) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
