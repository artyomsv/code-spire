package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.orchestrator.work.WorkReviewChecksTest.Body;
import dev.codespire.orchestrator.work.WorkReviewRelatedTest.Required;
import java.util.List;
import org.junit.jupiter.api.Test;
import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.INSUFFICIENT;
import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.READY;
import static dev.codespire.orchestrator.work.WorkReviewChecksTest.annotated;
import static org.junit.jupiter.api.Assertions.*;

class RelatedCheckFactsTest {
    private static final String CAUSE = "Failed dependency: test-1\n";
    private final Required source = new Required();

    RelatedCheckFactsTest() {
        source.related = new RelatedFailures(List.of(new RelatedJob("test-1", "2", "22", true)), true);
    }

    @Test void trackedPytestNodesCountSeparatelyWithinOneFile() {
        source.paths = List.of("tests/a.py");
        StringBuilder log = new StringBuilder("FAILED missing.py::test_secret\n");
        for (int i = 1; i <= 19; i++) log.append("FAILED tests/a.py::test_").append(i).append(" - private\n");
        source.logBody = new Body(log + "FAILED tests/a.py::test_1\nFAILED tests/a.py::test_19");
        String message = source.read().targets().getFirst().message();
        assertTrue(message.startsWith(CAUSE + "tests/a.py::test_1 FAILED\n"));
        assertTrue(message.endsWith("tests/a.py::test_16 FAILED\n" + CheckLogOmissionsTest.OMITTED));
        assertFalse(message.contains("missing.py"));
        assertFalse(message.contains("private"));
    }

    @Test void untrackedLogLinesCannotHideTheOnlyTrackedTest() {
        source.logBody = new Body("WorkGateChannelsIT > example FAILED\n"
                + "OneTest FAILED\nTwoTest FAILED\nThreeTest FAILED\nFourTest FAILED");
        WorkReviewChecks.Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertEquals(1, evidence.targets().size());
        assertEquals(CAUSE + "WorkGateChannelsIT FAILED", evidence.targets().getFirst().message());

        source.held = List.of(source.held.getFirst(), annotated("test-1", "2", "22"));
        source.calls.clear();
        evidence = source.read();
        assertEquals(CAUSE + "WorkGateChannelsIT FAILED", evidence.targets().getFirst().message());
        assertEquals("WorkGateChannelsIT FAILED\nOneTest FAILED\nTwoTest FAILED\nThreeTest FAILED\nFourTest FAILED",
                evidence.targets().getLast().message());
        assertEquals(4, source.calls.size());
    }

    @Test void missingTreeCannotExposeAnAnnotationEvenWhenTheLogHasNoFacts() {
        source.paths = null;
        source.logBody = new Body("exit code 1");
        source.annotations = List.of(new CheckAnnotation("Example.java", 5));
        assertEquals(INSUFFICIENT, source.read().outcome());
    }

    @Test void untrackedAnnotationsCannotUseTheFourSlots() {
        source.logBody = new Body("exit code 1");
        source.annotations = List.of(new CheckAnnotation("Unknown.java", 1), new CheckAnnotation("Unknown.java", 2),
                new CheckAnnotation("Unknown.java", 3), new CheckAnnotation("Unknown.java", 4),
                new CheckAnnotation("Example.java", 5), new CheckAnnotation("Example.java", 6),
                new CheckAnnotation("Example.java", 7), new CheckAnnotation("Example.java", 8));
        assertEquals(CAUSE + "Example.java:5 error\nExample.java:6 error\nExample.java:7 error\nExample.java:8 error",
                source.read().targets().getFirst().message());
        source.logBody = new Body("WorkGateChannelsIT FAILED\na.WorkGateChannelsIT FAILED");
        assertEquals(CAUSE + "WorkGateChannelsIT FAILED\nExample.java:5 error\nExample.java:6 error\nExample.java:7 error\nExample.java:8 error",
                source.read().targets().getFirst().message());
    }
}
