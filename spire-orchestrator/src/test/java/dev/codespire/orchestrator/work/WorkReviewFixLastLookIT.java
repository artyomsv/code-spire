package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.event.RunResult;
import dev.codespire.orchestrator.work.StaleManualFixes.LastLook;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The look at the withdrawn {@code /fix} runs under the item's lock, right before a batch's run goes out. The dispatch asks
 * the broker first, so {@link WorkReviewFixWithdrawalIT} cannot show what this look alone answers.
 */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewFixLastLookIT extends WorkReviewChecksFixture {

    @Inject
    StaleManualFixes staleFixes;

    private String heldByABlocker() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD, blocker("TEST unresolved blocker"));
        return id;
    }

    private LastLook lastLook(String id) throws Exception {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                return staleFixes.lastLook(c, store.history(id));
            } finally {
                c.rollback();
            }
        }
    }

    /** Its start was stored after the broker was asked. */
    @Test
    void aWithdrawnFixThatAWorkerHasNowKeepsTheBatchWaiting() throws Exception {
        String id = heldByABlocker();
        String manual = staleManualFix();
        observer.advance(id);
        assertEquals(LastLook.MAY_GO, lastLook(id));

        saga.on(new RunResult.RunStarted(manual, "TEST-unit"));
        assertEquals(LastLook.WAITS, lastLook(id));

        runEnded(manual, "cancelled");
        assertEquals(LastLook.MAY_GO, lastLook(id));
    }

    /** A person cancelled that one before the batch, and the review has seen what it pushed. */
    @Test
    void aFixThatWasCancelledBeforeTheBatchDoesNotEndIt() throws Exception {
        String id = heldByABlocker();
        observer.advance(id);
        String earlier = queueManualFix();
        runs.apply(new RunResult.RunFinished(earlier, "refs/heads/TEST-branch", List.of("TEST-file"), List.of(), Map.of(), false,
                List.of()));
        executeWith("INSERT INTO run_cancel(run_id,reason,requested_at) VALUES (?,'TEST-cancel',now()-interval '1 hour')", earlier);

        assertEquals(LastLook.MAY_GO, lastLook(id));

        execute("UPDATE run_cancel SET requested_at=now() WHERE run_id=?", earlier);
        assertEquals(LastLook.HANDED_OVER, lastLook(id), "only the time of its cancel kept it out");
    }
}
