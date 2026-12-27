package dev.codespire.orchestrator.pipeline;

import dev.codespire.orchestrator.TestRepositoryProjection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A report of a pull request is written to the history before its state is OPEN. The end of a pull request that a forge
 * read found relies on it ({@link dev.codespire.orchestrator.readmodel.PullRequestEnd}): with the order turned round, a
 * reopened pull request could stay stored as closed (artyomsv/code-spire#777).
 */
class IntegrationSagaReportOrderTest extends IntegrationSagaFixture {

    @Test
    void theHistoryLineIsWrittenBeforeTheStateOpen() {
        sagaWith(policyMode(false), provider(List.of())).onRepository(pr("TEST-1", "TEST-author"),
                TestRepositoryProjection.REPOSITORY_ID);

        int line = writesInOrder.indexOf("PullRequestEventReceived");
        assertTrue(line >= 0 && line < writesInOrder.indexOf("OPEN"), writesInOrder.toString());
    }
}
