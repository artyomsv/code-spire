package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import java.util.List;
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

    /** An answer of another build that no broker takes. @return how often it was sent */
    private long timesSentDuring(Runnable work) {
        RunResult other = new RunResult.RunFailed("TEST-other", "CANCELLED", "TEST", false, null, List.of());
        base.pending.add(other);
        base.reportAccepted = false;

        work.run();

        return base.reported.stream().filter(other::equals).count();
    }

    /** Each try may last the whole acknowledgement limit, so a build of a pass must not add one more. */
    @Test
    void aRecoveredPublicationSendsOnlyItsOwnAnswer() {
        base.state = "publishing";

        assertEquals(2, timesSentDuring(base.worker::recover), "at the start and at the end of the pass");
        assertEquals(1, base.publications);
    }

    @Test
    void aPublicationSendsOnlyItsOwnAnswer() {
        assertEquals(0, timesSentDuring(() -> base.worker.publish(base.permit)), "the next pass sends it");
        assertEquals(1, base.publications);
    }
}
