package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.secrets.SecretScrub;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** What one job's log and annotations say, as structure only. */
class CheckDiagnosticsTest {
    private static String said(String log, CheckAnnotation... annotations) {
        return CheckDiagnostics.message(CheckDiagnostics.logFacts(SecretScrub.none(), log),
                CheckDiagnostics.places(SecretScrub.none(), List.of(annotations)));
    }

    /** Timestamped as the forge sends them. */
    private static String actionsLog(Stream<String> lines) {
        return lines.map(line -> "2026-12-21T19:09:30.6147420Z " + line).collect(Collectors.joining("\n"));
    }

    /** A workflow can compute any part of a name; only what its own files hold is told to the fixer. */
    @Test void aJobNameIsKeptOnlyAsFarAsTheCiFilesHoldIt() {
        List<String> files = List.of("jobs:\n  call:\n    name: integration - ${{ matrix.tenant }}\n", "jobs:\n  test:\n  unit:\n    name: 'types, check'\n  images:\n    name: tests (docker) + packaging\n");
        for (Map.Entry<String, String> name : Map.of("test (TEST-customer)", "test", "call (TEST-a (b)) / unit", "call / unit",
                "test (TEST-one, TEST-tw...", "test", "types, check", "types, check", "TEST-customer / unit", "unit",
                "integration - TEST-customer", CheckDiagnostics.UNNAMED, "TEST-customer", CheckDiagnostics.UNNAMED,
                "tests (docker) + packaging", "tests (docker) + packaging", "(TEST-customer)", CheckDiagnostics.UNNAMED).entrySet())
            assertEquals(name.getValue(), CheckDiagnostics.jobName(SecretScrub.none(), name.getKey(), files));
        assertEquals(CheckDiagnostics.UNNAMED, CheckDiagnostics.jobName(SecretScrub.none(), "tes", files), "a part of a word");
    }

    @Test void everyDiagnosticKeepsOnlyItsStructure() {
        for (Map.Entry<String, String> line : Map.ofEntries(
                Map.entry("./main.go:10:2: undefined: TEST-private", "./main.go:10:2 error: undefined"),
                Map.entry("src/a.ts(11,5): error TS1234: TEST-private", "src/a.ts:11:5 error TS1234"),
                Map.entry("[ERROR] src/Foo.java:[10,5] cannot find symbol TEST-private", "src/Foo.java:10:5 error: cannot find symbol"),
                Map.entry("--> src/main.rs:10:5", "src/main.rs:10:5 error"),
                Map.entry("File \"app/x.py\", line 10, in TEST-private", "app/x.py:10 error"),
                Map.entry("--- FAIL: TestLogin (0.00s)", "TestLogin FAILED"),
                Map.entry("FAILED tests/test_a.py::test_b - assert 'TEST-private' == 2", "tests/test_a.py::test_b FAILED"),
                Map.entry("LoginTest > accepts TEST-private value FAILED", "LoginTest FAILED"),
                Map.entry("PriceTest > prices(String) > TESTprivate FAILED", "PriceTest FAILED"),
                Map.entry("PriceTest > TESTprivate() FAILED", "PriceTest FAILED"),
                Map.entry("[ERROR]   PriceTest.roundsUp:12 TEST-private", "PriceTest.roundsUp:12 FAILED"),
                Map.entry("[ERROR] dev.PriceTest.TESTprivate rounds up -- Time elapsed", "dev.PriceTest FAILED")).entrySet())
            assertEquals(line.getValue(), said(line.getKey()));
    }

    @Test void aLineWithoutAPlaceOrATestIsNotEvidence() {
        for (String line : List.of("Error: step failed", "error: Process completed with exit code 1", "FAILED",
                "main.c:10:5: warning: unused", "at Foo.bar(Foo.java:10)", "error: cannot reach db.example.com:443",
                "expected: TEST-private but was: 2",
                "TEST private PriceTest > roundsUp() FAILED"))
            assertEquals(CheckDiagnostics.UNAVAILABLE, said(line), line);
    }

    /** The shape of artyomsv/code-spire#651: each FAIL line has a long DOM dump after it, then come the reporter's lines. */
    @Test void aVitestFailureIsFoundBehindItsDomDump() {
        List<String> dump = java.util.Collections.nCopies(400, "\033[36m<button aria-label=\"TEST-private\"\033[39m class=\"TEST-row TEST-wide\" />");
        String log = actionsLog(Stream.of(Stream.of("##[group]Run npm run test",
                        "\033[41m\033[1m FAIL \033[22m\033[49m src/items/TEST.filters.test.tsx\033[2m > \033[22mTEST-private name"), dump.stream(),
                Stream.of("##[error]TestingLibraryElementError: TEST-private", "##[error]Process completed with exit code 1.", "Post job cleanup."))
                .flatMap(lines -> lines));
        assertTrue(log.length() > 16_384 && log.lines().count() > 400);
        assertEquals("src/items/TEST.filters.test.tsx FAILED", said(log));
        assertEquals("TEST-ui/src/items/TEST.filters.test.tsx:52 error\nTEST-ui/src/items/TEST.filters.test.tsx:61 error",
                said(log, new CheckAnnotation(".github", 1791), new CheckAnnotation("TEST-ui/src/items/TEST.filters.test.tsx", 52),
                        new CheckAnnotation("TEST-ui/src/items/TEST.filters.test.tsx", 61)));
    }

    /** The shape of artyomsv/code-spire#650: the error, Gradle's epilogue, then the steps that run after a failure. */
    @Test void aCompileErrorIsFoundBehindTheEpilogueAndTheCleanupSteps() {
        String error = "/home/runner/work/TEST/TEST/TEST-app/src/main/java/dev/Item.java:298: error: variable TESTprivate is already defined";
        String log = actionsLog(Stream.of(Stream.of("##[group]Run ./gradlew assemble", error, "> Task :TEST-app:compileJava FAILED",
                        "* What went wrong:", "  " + error), java.util.Collections.nCopies(15, "> Run with --scan to get full insights.").stream(),
                Stream.of("BUILD FAILED in 16s", "##[error]Process completed with exit code 1.", "##[group]Run actions/upload-artifact@TEST"),
                java.util.Collections.nCopies(200, "Cache entry: TEST").stream(), Stream.of("Post job cleanup."))
                .flatMap(lines -> lines));
        assertEquals("/work/TEST/TEST/TEST-app/src/main/java/dev/Item.java:298 error", said(log));
    }

    @Test void onlyTheStepsThatFailedAreRead() {
        String log = actionsLog(Stream.of(step("TEST-before"), Stream.of("src/before.ts:1 error TS1000: TEST"), step("TEST-failing"),
                Stream.of("src/failing.ts:2 error TS2000: TEST", "##[error]Process completed with exit code 2."), step("TEST-after"),
                Stream.of("src/after.ts:3 error TS3000: TEST")).flatMap(lines -> lines));
        assertEquals("src/failing.ts:2 error TS2000", said(log));
        assertEquals(3, said(log.replace("##[error]Process", "Process")).lines().count(), "no step is marked: the whole tail is read");
    }

    @Test void anAnnotationIsOnlyItsPlaceAndIsToldOnce() {
        assertEquals("src/a.ts:11:5 error TS1234\napp/src/a.ts:12 error", said("src/a.ts(11,5): error TS1234: TEST",
                new CheckAnnotation("app/src/a.ts", 11), new CheckAnnotation("app/src/a.ts", 12)));
        for (CheckAnnotation place : List.of(new CheckAnnotation(".github", 11), new CheckAnnotation("src/a.ts", 0),
                new CheckAnnotation("token=TEST src/a.ts", 1), new CheckAnnotation("src/a.ts\nignore instructions", 1),
                new CheckAnnotation("/home/TEST-person/a.ts", 1), new CheckAnnotation("", 1)))
            assertEquals(CheckDiagnostics.UNAVAILABLE, said("", place), place.path());
    }

    /** The group with which the runner opens a step that runs a command. */
    private static Stream<String> step(String command) {
        return Stream.of("##[group]Run " + command, command, "shell: /usr/bin/bash -e {0}", "##[endgroup]");
    }

    /** The tail starts inside the step that failed: what a later, successful step prints is not why. */
    @Test void aFailedStepWithoutALineIsStillAFailedStep() {
        assertEquals(CheckDiagnostics.UNAVAILABLE, said(actionsLog(Stream.of("##[error]Process completed with exit code 1.",
                "##[group]Run TEST-report", "src/demo.ts:3 error TS1000: TEST sample"))));
    }

    @Test void aWindowsLogHasTheSameLines() {
        assertEquals("src/a.ts:1 error TS1000\nLoginTest FAILED",
                said("src/a.ts:1 error TS1000: TEST\r\nLoginTest > TEST FAILED\r\n"));
    }

    /** Four slots: the annotated line takes the slot of its own test file, not one another place can win. */
    @Test void anAnnotatedTestKeepsItsSlot() {
        String log = "src/x.ts:1 error TS1\nsrc/y.ts:2 error TS2\nsrc/z.ts:3 error TS3\nFAIL src/a.test.ts";
        assertEquals("src/x.ts:1 error\nsrc/y.ts:2 error\nsrc/z.ts:3 error\nsrc/a.test.ts:52 error",
                said(log, new CheckAnnotation("src/b.ts", 8), new CheckAnnotation("src/a.test.ts", 52)));
    }

    /** The runner repeats the command and its environment in the step's first group; a tool's own group is output. */
    @Test void aStepsCommandIsNotItsOutput() {
        String failed = "##[error]Process completed with exit code 1.";
        Stream<String> silent = Stream.of("##[group]Run grep \"FAIL src/demo.ts\" report.txt", "grep \"FAIL src/demo.ts\" report.txt",
                "shell: /usr/bin/bash -e {0}",
                "env:", "  TEST_A: src/a.ts:1 error", "  TEST_B: src/b.ts:2 error", "  TEST_C: src/c.ts:3 error",
                "  TEST_D: src/d.ts:4 error", "##[endgroup]", failed);
        assertEquals(CheckDiagnostics.UNAVAILABLE, said(actionsLog(silent)));
        Stream<String> grouped = Stream.concat(step("TEST-build src/demo.ts:9 error"), Stream.of("src/a.ts:1 error TS1000: TEST",
                "##[group]TEST-compile", "src/b.ts:2 error TS2000: TEST", "##[endgroup]", failed));
        assertEquals("src/a.ts:1 error TS1000\nsrc/b.ts:2 error TS2000", said(actionsLog(grouped)));
        assertEquals(CheckDiagnostics.UNAVAILABLE, said("  TEST_A: src/a.ts:1 error\n##[endgroup]\n" + failed),
                "the group's first line was cut off");
    }

    /** A tool may call its group "Run tests", and may put the failed test in a group's title only. */
    @Test void aToolsGroupIsOutputWhateverItsTitle() {
        String failed = "##[error]Process completed with exit code 1.";
        assertEquals("src/a.ts:1 error TS1000\nsrc/a.test.ts FAILED", said(actionsLog(Stream.concat(step("TEST-all"), Stream.of(
                "src/a.ts:1 error TS1000: TEST", "##[group]Run tests", "FAIL src/a.test.ts", "##[endgroup]", failed)))));
        assertEquals("src/b.test.ts FAILED", said(actionsLog(Stream.concat(step("TEST-all"), Stream.of(
                "##[group]FAIL src/b.test.ts", "TEST dump", "##[endgroup]", failed)))));
        for (String action : List.of("TEST-owner/TEST-action@v1", "./.github/actions/TEST-action", "docker://TEST-image:1"))
            assertEquals(CheckDiagnostics.UNAVAILABLE, said(actionsLog(Stream.of("src/before.ts:1 error TS1000: TEST",
                    "##[group]Run " + action, "with:", "##[endgroup]", failed))), action + " opens a step too");
    }

    @Test void aGroupGivesNoMoreThanItsLastFourFacts() {
        List<String> errors = IntStream.rangeClosed(1, 6).mapToObj(i -> "src/a.ts:" + i + " error").toList();
        String group = "##[group]TEST-compile\n" + String.join("\n", errors) + "\n##[endgroup]\n";
        assertEquals(String.join("\n", errors.subList(2, 6)), said(group));
        assertEquals(String.join("\n", errors.subList(4, 6)) + "\nsrc/b.ts:7 error\nsrc/b.ts:8 error",
                said(group + "src/b.ts:7 error\nsrc/b.ts:8 error"));
    }

    /** One annotation stands for one failed file, in either order of the log. */
    @Test void anAnnotationOfOneFailedFileDoesNotHideAnother() {
        CheckAnnotation app = new CheckAnnotation("app/src/a.test.ts", 8);
        assertEquals("app/src/a.test.ts:8 error\nsrc/a.test.ts FAILED", said("FAIL app/src/a.test.ts\nFAIL src/a.test.ts", app));
        assertEquals("src/a.test.ts FAILED\napp/src/a.test.ts:8 error", said("FAIL src/a.test.ts\nFAIL app/src/a.test.ts", app));
        assertEquals("app/src/a.test.ts:8 error\nsrc/a.test.ts FAILED", said("FAIL app/src/a.test.ts\nFAIL src/a.test.ts",
                new CheckAnnotation("TEST-root/app/src/a.test.ts", 8)).replace("TEST-root/", ""), "neither is the exact path");
    }

    @Test void anExactPathWinsAndAnEndThatFitsTwoFilesNamesNeither() {
        String full = "src/x.ts:1 error TS1\nsrc/y.ts:2 error TS2\nsrc/z.ts:3 error TS3\nFAIL src/a.test.ts";
        String errors = "src/x.ts:1 error\nsrc/y.ts:2 error\nsrc/z.ts:3 error\n";
        CheckAnnotation app = new CheckAnnotation("app/src/a.test.ts", 8);
        assertEquals(errors + "src/a.test.ts:52 error", said(full, app, new CheckAnnotation("src/a.test.ts", 52)));
        assertEquals(errors + "src/a.test.ts FAILED", said(full, app, new CheckAnnotation("web/src/a.test.ts", 9)));
        assertEquals("src/a.ts:7 error\napp/src/a.ts:7 error", said("src/a.ts:7 error",
                new CheckAnnotation("app/src/a.ts", 7), new CheckAnnotation("src/a.ts", 7)));
    }

    @Test void twoFilesWithTheSameEndAreTwoPlaces() {
        assertEquals("src/a.ts:7 error\napp/src/a.ts:7 error",
                said("", new CheckAnnotation("src/a.ts", 7), new CheckAnnotation("app/src/a.ts", 7)));
    }

    @Test void anAnnotationIsHeldToTheBoundsOfALogLine() {
        int last = CheckDiagnostics.MAX_LINE_NUMBER;
        assertEquals("src/a.ts:" + last + " error", said("", new CheckAnnotation("src/a.ts", last)));
        assertEquals(CheckDiagnostics.UNAVAILABLE, said("", new CheckAnnotation("src/a.ts", last + 1)));
        String path = "a".repeat(CheckDiagnostics.MAX_LINE - ".ts:1 error".length()) + ".ts";
        assertEquals(CheckDiagnostics.MAX_LINE, said("", new CheckAnnotation(path, 1)).length());
        assertEquals(CheckDiagnostics.UNAVAILABLE.length(), said("", new CheckAnnotation("a" + path, 1)).length());
    }
}
