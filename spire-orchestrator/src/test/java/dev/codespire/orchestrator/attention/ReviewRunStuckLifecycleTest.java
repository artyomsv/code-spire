package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * REVIEW_STUCK across a review's real lifecycle (review quality increment 6c, review of PR #495): the review rounds
 * are registered through {@link ReviewProjection#registerRunHeader} (a new head) and
 * {@link ReviewProjection#markRerunStarted} (a same-head re-run), each run is admitted through
 * {@link FactoryRunProjection#queued} with its own wall clock, and started and ended through
 * {@link FactoryRunProjection#apply}. A stalled stage is the review row's {@code updated_at} aged past the ordinary
 * limit; the run's age is its {@code started_at}, set a few seconds either side of each boundary.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ReviewRunStuckLifecycleTest {

    private static final String STUCK = "REVIEW_STUCK";
    private static final String HEAD_1 = "1".repeat(40);
    private static final String HEAD_2 = "2".repeat(40);
    private static final long PR = 21;

    @Inject AttentionQueries queries;
    @Inject ReviewProjection reviews;
    @Inject FactoryRunProjection runs;
    @Inject DataSource dataSource;

    private final String workspace = "TEST-" + UUID.randomUUID();
    private final RepoRef repo = new RepoRef(workspace, "TEST-REPO");
    private final String reviewId = ReviewIds.reviewId(repo, PR);
    private final String subject = workspace + "/TEST-REPO#" + PR;

    @AfterEach
    void remove() {
        sql("DELETE FROM factory_run WHERE workspace = ?", workspace);
        sql("DELETE FROM review_status WHERE workspace = ?", workspace);
    }

    /** Round 1 runs and finishes early; a new head starts round 2 and stalls before its run; then its run is waited for. */
    @Test
    void aNewHeadAfterAnEarlyFinishIsWaitedForItsOwnRunOnly() {
        round(1, HEAD_1);
        String first = admit(1, HEAD_1, 1800);
        start(first);
        end(first);
        age(first, 300); // finished early, well inside its 2400-second window

        round(2, HEAD_2);
        stall();
        assertEquals(List.of(subject), stuck(), "the finished run of round 1 holds nothing");

        String second = admit(2, HEAD_2, 900);
        start(second);
        assertEquals(900L, allowance(second), "the admitted row keeps its own wall clock");
        stall();
        assertEquals(List.of(), stuck(), "round 2's run is in flight");

        age(second, 900 + 600 - 5);
        assertEquals(List.of(), stuck(), "just inside 900 s plus 10 minutes");
        age(second, 900 + 600 + 5);
        assertEquals(List.of(subject), stuck(), "just past 900 s plus 10 minutes");

        age(second, 60);
        end(second);
        stall();
        assertEquals(List.of(subject), stuck(), "ending the run, and only that, ends the wait");
    }

    /** The same head re-run: round 2 on HEAD_1 after round 1 finished, its run admitted with another wall clock. */
    @Test
    void aSameHeadReRunAfterAnEarlyFinishIsWaitedForItsOwnRunOnly() {
        round(1, HEAD_1);
        String first = admit(1, HEAD_1, 900);
        start(first);
        end(first);
        age(first, 300);

        reviews.markRerunStarted(reviewId, 2);
        stall();
        assertEquals(List.of(subject), stuck(), "the finished run of round 1 holds nothing");

        String second = admit(2, HEAD_1, 1800);
        start(second);
        assertEquals(1800L, allowance(second));
        stall();
        age(second, 1800 + 600 - 5);
        assertEquals(List.of(), stuck(), "just inside 1800 s plus 10 minutes");
        age(second, 1800 + 600 + 5);
        assertEquals(List.of(subject), stuck(), "just past 1800 s plus 10 minutes");
    }

    /** A row admitted before the column existed is waited for 1800 s plus 10 minutes. */
    @Test
    void aLegacyRowIsWaitedForTheDefaultCap() {
        round(1, HEAD_1);
        String legacy = admit(1, HEAD_1, 0);
        sql("UPDATE factory_run SET wall_clock_seconds = NULL WHERE run_id = ?", legacy);
        start(legacy);
        stall();
        age(legacy, 1800 + 600 - 5);
        assertEquals(List.of(), stuck());
        age(legacy, 1800 + 600 + 5);
        assertEquals(List.of(subject), stuck());
    }

    private void round(int round, String head) {
        reviews.registerRunHeader(new ReviewProjection.RunHeader(reviewId, round, repo, PR, "TEST title",
                "TEST-author", "1", "feature/test", "main", head, "https://example.invalid/pr", "github"));
        sql("UPDATE review_status SET pr_state = 'OPEN' WHERE review_id = ?", reviewId);
    }

    /** Admits a review run through the real write, with {@code seconds} as its wall clock (0: none). */
    private String admit(int round, String head, long seconds) {
        String runId = "run::github:" + workspace + "/TEST-REPO:review-" + UUID.randomUUID() + ":1";
        FactoryRunProjection.QueuedRun row = new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-MODEL", "main",
                head, "feature/test", "TEST-bot", null).asReviewFor(new ReviewRunBinding(reviewId,
                round == 1 ? ReviewRunBinding.Kind.REVIEW : ReviewRunBinding.Kind.RECONCILE, PR, head,
                "TEST-slot-" + UUID.randomUUID(), round));
        assertTrue(runs.queued(seconds > 0 ? row.withWallClock(seconds) : row, null, null));
        return runId;
    }

    private void start(String runId) {
        runs.apply(new RunResult.RunStarted(runId, "TEST-unit"));
    }

    private void end(String runId) {
        runs.apply(new RunResult.RunFailed(runId, "AGENT_FAILED", "TEST ended", false, null, List.of()));
    }

    /** The run started {@code seconds} ago. */
    private void age(String runId, long seconds) {
        sql("UPDATE factory_run SET started_at = now() - make_interval(secs => ?) WHERE run_id = ?", seconds, runId);
    }

    /** The review's stage has not moved for 40 minutes, past the ordinary 15-minute limit. */
    private void stall() {
        sql("UPDATE review_status SET updated_at = now() - interval '40 minutes' WHERE review_id = ?", reviewId);
    }

    private List<String> stuck() {
        return queries.collect().stream().filter(v -> STUCK.equals(v.code()) && subject.equals(v.subject()))
                .map(AttentionView::subject).toList();
    }

    private long allowance(String runId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT wall_clock_seconds FROM factory_run WHERE run_id = ?")) {
            s.setString(1, runId);
            try (ResultSet rs = s.executeQuery()) {
                assertTrue(rs.next());
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private void sql(String statement, Object... parameters) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(statement)) {
            for (int i = 0; i < parameters.length; i++) {
                s.setObject(i + 1, parameters[i]);
            }
            s.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }
}
