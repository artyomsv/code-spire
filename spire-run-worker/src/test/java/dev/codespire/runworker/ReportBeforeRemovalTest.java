package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A push is reported before its unit is removed, with the fakes of {@link WorkRunWorkerTest}: the orchestrator stops an item
 * whose permit ended without an answer, also when the work was pushed.
 */
class ReportBeforeRemovalTest {
    private final WorkRunWorkerTest base = new WorkRunWorkerTest();

    @BeforeEach
    void wire() {
        base.noHeldSecrets();
        base.wire();
    }

    @AfterEach
    void close() {
        base.close();
    }

    private void assertReportedAndThenRemoved() {
        assertEquals(1, base.publications);
        assertEquals(1, base.deletions);
        assertTrue(base.events.contains("ack-result"), base.events.toString());
        assertTrue(base.events.indexOf("ack-result") < base.events.indexOf("destroy"), base.events.toString());
    }

    @Test
    void aPushIsReportedBeforeItsUnitIsRemoved() {
        base.worker.publish(base.permit);

        assertReportedAndThenRemoved();
    }

    @Test
    void soIsAPushThatARecoveryFinds() {
        base.state = "publishing";

        base.worker.recover();

        assertReportedAndThenRemoved();
    }
}
