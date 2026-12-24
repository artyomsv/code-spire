package dev.codespire.orchestrator.factory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a {@code /fix} that was cancelled or withdrawn counts for the caps of {@link FixRuns}. */
@QuarkusTest
class CancelledFixCapsTest {

    private static final String REVIEW = "review::TEST-WS/TEST-REPO#7003";

    private static final String FINDING = "TEST-cancelled-thread";

    @Inject
    FixRuns fixRuns;

    @Inject
    FactoryRunProjection projection;

    @Inject
    DataSource dataSource;

    @BeforeEach
    void clean() {
        exec("DELETE FROM factory_run WHERE review_id = ?", REVIEW);
    }

    /** The worker keeps the cancel of a withdrawn run by its id, so the next run needs another one. The cap still ignores it. */
    @Test
    void aRunThatNeverLandedKeepsItsRunId() {
        withdrawn(queued(1));

        assertEquals(0, fixRuns.forFinding(REVIEW, FINDING), "nothing was spent");
        assertEquals(2, fixRuns.nextAttempt(REVIEW, FINDING));
    }

    /** The worker refuses the command of a withdrawn {@code /fix}, and that answer replaces the failed dispatch on the row. */
    @Test
    void aRunThatWasCancelledBeforeItsStartIsCountedByNeitherCap() {
        withdrawn(queued(1));
        projection.apply(cancelled(run(1)).withFacts(RunFailureFacts.BEFORE_START));

        assertEquals("cancelled", projection.find(run(1)).orElseThrow().status(), "or this proves nothing");
        assertEquals(0, fixRuns.forFinding(REVIEW, FINDING));
        assertEquals(0, fixRuns.forReview(REVIEW));
    }

    /** One that started may have spent, whichever of its two messages came first. */
    @Test
    void aRunThatWasCancelledAfterItsStartCounts() {
        queued(1);
        projection.apply(new RunResult.RunStarted(run(1), "TEST-unit"));
        projection.apply(cancelled(run(1)));
        queued(2);
        projection.apply(cancelled(run(2)));
        projection.apply(new RunResult.RunStarted(run(2), "TEST-unit"));

        assertEquals(2, fixRuns.forFinding(REVIEW, FINDING));
        assertEquals(2, fixRuns.forReview(REVIEW));
    }

    /** Its start may be a message that was lost, or its worker is one that does not say it. */
    @Test
    void aCancelledRunOfWhichNobodySaysThatItNeverStartedCounts() {
        queued(1);
        projection.apply(cancelled(run(1)));

        assertEquals("cancelled", projection.find(run(1)).orElseThrow().status(), "or this proves nothing");
        assertEquals(1, fixRuns.forFinding(REVIEW, FINDING));
        assertEquals(1, fixRuns.forReview(REVIEW));
    }

    /** Another end before the start is no cancel, and is counted as it was. */
    @Test
    void aRunThatFailedBeforeItsStartCounts() {
        queued(1);
        projection.apply(new RunResult.RunFailed(run(1), "WORKER_FAILED", "TEST lease", false, null, List.of())
                .withFacts(RunFailureFacts.BEFORE_START));

        assertEquals(1, fixRuns.forFinding(REVIEW, FINDING));
    }

    private static RunResult.RunFailed cancelled(String runId) {
        return new RunResult.RunFailed(runId, "CANCELLED", "TEST cancelled", false, null, List.of());
    }

    private static String run(int attempt) {
        return "run::github:TEST-WS/TEST-REPO:" + FINDING + ":" + attempt;
    }

    private String queued(int attempt) {
        FactoryRunProjection.QueuedRun row = new FactoryRunProjection.QueuedRun(run(attempt), "codex", "TEST-MODEL", "main",
                "TESTSHA0", "TEST-branch", "TEST-bot", null).asFixFor(REVIEW, FINDING, "TEST-comment-" + run(attempt));
        assertTrue(projection.queued(row, null, null), "the row must be written");
        return run(attempt);
    }

    /** As a review fix leaves it that took its place. */
    private void withdrawn(String runId) {
        exec("UPDATE factory_run SET status = 'failed', failure_cause = 'DISPATCH_FAILED', failure_detail = 'TEST withdrawn',"
                + " ended_at = now() WHERE run_id = ?", runId);
    }

    private void exec(String sql, String value) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, value);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }
}
