package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource.RelatedFailures;
import dev.codespire.contract.port.DiffSource.RelatedJob;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.work.WorkReviewChecks.Evidence;
import dev.codespire.orchestrator.work.WorkReviewRelatedTest.Required;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static dev.codespire.orchestrator.work.WorkReviewChecks.Outcome.*;
import static dev.codespire.orchestrator.work.WorkReviewChecksTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CheckLogOmissionsTest {
    static String failures(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> "Case" + i + "Test FAILED").collect(Collectors.joining("\n"));
    }

    static final String NINETEEN = failures(18) + FAILED_STEP
            + "Case1Test FAILED\nCase17Test FAILED\nCase19Test FAILED\nCase19Test FAILED" + FAILED_STEP;
    static final String OMITTED = "3 additional distinct failed test names omitted.";

    @Test void eachJobListsDistinctTestsBeforeFourErrorsDespiteCompetingAnnotations() {
        Fake source = new Fake();
        source.held = List.of(annotated("build", "1", "11"), annotated("other", "2", "22"));
        source.annotations = List.of(new CheckAnnotation("src/a.test.ts", 42), new CheckAnnotation("extra.ts", 1));
        source.logBody = new Body("LoginTest > TEST-private FAILED\nFAIL src/a.test.ts" + FAILED_STEP
                + "LoginTest > different FAILED\n[ERROR] PriceTest.roundsUp:12 TEST-private\n"
                + "--- FAIL: TestOrder (0.01s)\nFAILED tests/a.py::test_b - assert TEST-private\n"
                + IntStream.rangeClosed(1, 6).mapToObj(i -> "a.ts:" + i + " error TS1234: TEST-private")
                        .collect(Collectors.joining("\n")) + FAILED_STEP);
        var evidence = source.read();
        assertEquals(READY, evidence.outcome());
        String expected = "LoginTest FAILED\nsrc/a.test.ts FAILED\nPriceTest.roundsUp:12 FAILED\n"
                + "TestOrder FAILED\ntests/a.py::test_b FAILED\na.ts:3 error TS1234\na.ts:4 error TS1234\n"
                + "a.ts:5 error TS1234\na.ts:6 error TS1234";
        String prompt = WorkReviewFixPrompt.checks(evidence.targets());
        assertEquals(List.of(expected, expected), evidence.targets().stream().map(target -> target.message()).toList());
        for (String job : List.of("build", "other")) assertTrue(prompt.contains(job + "\n" + expected));
        assertFalse(prompt.contains("TEST-private"));
    }

    @Test void countsAreLocalToEachJobAndOnlyAppearAboveSixteen() {
        Fake source = new Fake() {
            @Override public Body body(RepoRef repo, CheckRun job, int bytes) {
                return new Body(switch (job.logRef()) {
                    case "1" -> NINETEEN;
                    case "2" -> failures(16);
                    default -> failures(17);
                });
            }
        };
        source.held = List.of(FAIL, annotated("other", "2", null), annotated("legacy", "3", null));
        Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        String shown = failures(16);
        assertEquals(List.of(shown + "\n" + OMITTED, shown + "\n1 additional distinct failed test name omitted.", shown),
                evidence.targets().stream().map(WorkReviewFixPrompt.Target::message).toList());
        String prompt = WorkReviewFixPrompt.checks(evidence.targets());
        assertTrue(prompt.contains("build\n" + shown + "\n" + OMITTED));
        assertFalse(prompt.contains("Case17Test"));
    }

    @Test void sizeCutoffCountsOnlyConfirmedNamesAndKeepsBothNotices() {
        Fake source = new Fake();
        source.logBody = Body.cut(NINETEEN + "PendingTest FAILED\n");
        Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertTrue(WorkReviewFixPrompt.checks(evidence.targets()).contains(failures(16) + "\n" + OMITTED + "\n" + WARNING));
    }

    @Test void omissionNoticesAloneCanOverflowTheRenderedSection() {
        Fake source = new Fake();
        source.held = IntStream.rangeClosed(1, WorkReviewCheckRead.MAX_JOBS)
                .mapToObj(i -> annotated("test-" + i, "" + i, null)).toList();
        source.logBody = new Body(failures(16));
        int room = WorkReviewCheckRead.MAX_SECTION - WorkReviewFixPrompt.checks(source.read().targets()).length();
        String padded = failures(16).replace("Case", "a".repeat(room / (16 * source.held.size()) - 1) + ".Case");
        source.logBody = new Body(padded);
        assertEquals(READY, source.read().outcome());
        source.logBody = new Body(padded + "\nExtraTest FAILED");
        Evidence overflow = source.read();
        assertEquals(INSUFFICIENT, overflow.outcome());
        assertTrue(overflow.targets().isEmpty());
    }

    @Test void relatedOmissionsCountOnlyDistinctRepositoryIdentities() {
        Required source = new Required();
        source.paths = IntStream.rangeClosed(1, 19).mapToObj(i -> "src/Case" + i + "Test.java").toList();
        source.related = new RelatedFailures(List.of(new RelatedJob("other", "2", "22", true)), true);
        source.logBody = Body.cut("UnknownTest FAILED\n" + NINETEEN
                + "pkg.Case19Test FAILED\nMissingTest FAILED" + FAILED_STEP);
        Evidence evidence = source.read();
        assertEquals(READY, evidence.outcome());
        assertTrue(WorkReviewFixPrompt.checks(evidence.targets()).contains(
                "other\n" + failures(16) + "\n" + OMITTED + "\n" + WARNING));
    }
}
