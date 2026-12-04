package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;
import dev.codespire.contract.scm.ScmApiException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The CI state and scanning alerts a review reads at diff-fetch (review quality increment 6a). */
class RepoCiInputsTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");

    private List<CheckRun> checks = List.of();
    private List<CheckRun> statuses = List.of();
    private RuntimeException statusesFailure;
    private boolean logReachedEnd = true;
    private List<ScanningAlert> alerts = List.of();
    private RuntimeException checksFailure;
    private RuntimeException logFailure;
    private RuntimeException alertsFailure;
    private final List<String> logsRead = new ArrayList<>();

    @Test
    void theChecksAreOneItemWithEachNameAndConclusion() {
        checks = List.of(new CheckRun("TEST-build", "success", "1"), new CheckRun("TEST-lint", "in_progress", null));

        List<ContextItem> items = read(false);

        assertEquals(1, items.size());
        assertEquals(ContextItem.CI_CHECKS, items.getFirst().kind());
        assertEquals("Checks on commit abc123def456", items.getFirst().title());
        assertEquals("- TEST-build: success\n- TEST-lint: in_progress", items.getFirst().body());
    }

    @Test
    void noChecksIsNoItem() {
        assertTrue(read(false).isEmpty());
    }

    @Test
    void pastTheCapTheChecksAreCounted() {
        checks = IntStream.range(0, RepoCiInputs.MAX_CHECKS + 2)
                .mapToObj(i -> new CheckRun("TEST-" + i, "success", null)).toList();

        String body = read(false).getFirst().body();

        assertEquals(RepoCiInputs.MAX_CHECKS + 1, body.split("\n").length);
        assertTrue(body.endsWith("- and 2 more checks"), body);
    }

    @Test
    void atMostThreeFailedChecksWithALogAreRead() {
        checks = List.of(new CheckRun("TEST-ok", "success", "1"), new CheckRun("TEST-status", "failure", null),
                new CheckRun("TEST-a", "failure", "2"), new CheckRun("TEST-b", "timed_out", "3"),
                new CheckRun("TEST-c", "startup_failure", "4"), new CheckRun("TEST-d", "failure", "5"));

        List<ContextItem> items = read(false);

        assertEquals(List.of("2", "3", "4"), logsRead);
        assertEquals(List.of("TEST-a", "TEST-b", "TEST-c"), items.stream()
                .filter(i -> ContextItem.CI_LOG.equals(i.kind())).map(ContextItem::title).toList());
    }

    @Test
    void aForkGetsNoLogAndNoAlerts() {
        checks = List.of(new CheckRun("TEST-a", "failure", "2"));
        alerts = List.of(alert("src/A.java"));

        List<ContextItem> items = read(true);

        assertEquals(List.of(ContextItem.CI_CHECKS), items.stream().map(ContextItem::kind).toList());
        assertTrue(logsRead.isEmpty());
    }

    @Test
    void alertsOnlyOnChangedFilesAndCapped() {
        List<ScanningAlert> many = new ArrayList<>();
        many.add(alert("src/Untouched.java"));
        for (int i = 0; i < RepoCiInputs.MAX_ALERTS + 5; i++) {
            many.add(alert("src/A.java"));
        }
        alerts = many;

        List<ContextItem> items = read(false);

        assertEquals(RepoCiInputs.MAX_ALERTS, items.size());
        assertEquals("CodeQL java/sql-injection (high) at src/A.java:12", items.getFirst().title());
        assertTrue(items.stream().noneMatch(i -> i.title().contains("Untouched")));
    }

    @Test
    void aLongAlertMessageIsCut() {
        alerts = List.of(new ScanningAlert("CodeQL", "TEST", null, "src/A.java", 0, "x".repeat(2_000)));

        ContextItem item = read(false).getFirst();

        assertEquals("CodeQL TEST at src/A.java", item.title());
        assertEquals(RepoCiInputs.ALERT_CHARS + " [cut]".length(), item.body().length());
    }

    @Test
    void aRefusedReadIsANoteNamingThePermissionNeverAFailure() {
        checksFailure = new Refused(403);
        alertsFailure = new Refused(403);

        List<ContextItem> items = read(false);

        assertEquals(List.of("The CI checks were not read: the forge refused the reviewer's credential (it needs "
                        + "`checks: read`).", "The code scanning alerts were not read: the forge refused the reviewer's "
                        + "credential (it needs `security_events: read`)."),
                items.stream().map(ContextItem::body).toList());
        assertTrue(items.stream().allMatch(i -> ContextItem.INPUT_NOT_READ.equals(i.kind())));
    }

    @Test
    void aFailedLogReadNamesTheCheckAndNeverQuotesTheError() {
        checks = List.of(new CheckRun("TEST`build", "failure", "2"));
        logFailure = new IllegalStateException("TEST secret answer body");

        List<ContextItem> items = read(false);

        String note = items.getLast().body();
        assertEquals("The log of check `TEST'build` was not read: the read failed (IllegalStateException).", note);
        assertFalse(note.contains("secret"));
    }

    /** A credential may read check runs and not statuses, or the converse: each answer is kept (review of PR #493). */
    @Test
    void aRefusedStatusReadKeepsTheCheckRunsAndTheirLogs() {
        checks = List.of(new CheckRun("TEST-build", "failure", "2"));
        statusesFailure = new Refused(403);

        List<ContextItem> items = read(false);

        assertEquals("- TEST-build: failure", items.getFirst().body());
        assertEquals(List.of("2"), logsRead, "the failed check's log is still read");
        assertEquals("The commit statuses were not read: the forge refused the reviewer's credential (it needs "
                + "`statuses: read`).", items.getLast().body());
    }

    @Test
    void aRefusedCheckReadKeepsTheStatusesWhichAreNotRepeated() {
        checksFailure = new Refused(403);
        statuses = List.of(new CheckRun("TEST-legacy", "error", null));

        List<ContextItem> items = read(false);

        assertEquals("- TEST-legacy: error", items.getFirst().body());
        assertTrue(items.getLast().body().startsWith("The CI checks were not read"), items.toString());
    }

    @Test
    void aStatusNamedLikeACheckRunIsNotListedTwice() {
        checks = List.of(new CheckRun("TEST-build", "success", null));
        statuses = List.of(new CheckRun("TEST-build", "error", null), new CheckRun("TEST-other", "success", null));

        assertEquals("- TEST-build: success\n- TEST-other: success", read(false).getFirst().body());
    }

    /** A middle of a log is not its end: it is named as not read, never sent as the failure (review of PR #493). */
    @Test
    void aLogLongerThanTheReadIsANoteNotAnItem() {
        checks = List.of(new CheckRun("TEST-build", "failure", "2"));
        logReachedEnd = false;

        List<ContextItem> items = read(false);

        assertTrue(items.stream().noneMatch(i -> ContextItem.CI_LOG.equals(i.kind())), items.toString());
        assertEquals("The end of the log of check `TEST-build` was not read: the log is longer than the reviewer "
                + "reads.", items.getLast().body());
    }

    @Test
    void aLogPastItsDeadlineSaysSo() {
        checks = List.of(new CheckRun("TEST-build", "failure", "2"));
        logFailure = new Refused(408);

        assertEquals("The log of check `TEST-build` was not read: it did not arrive in time.",
                read(false).getLast().body());
    }

    @Test
    void aLogTailIsCleanedAndCut() {
        StringBuilder log = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            log.append("2026-12-04T10:00:00.1234567Z \u001B[31mline ").append(i).append("\u001B[0m\r\n");
        }

        String tail = RepoCiInputs.cleanTail(log.toString());

        String[] lines = tail.split("\n");
        assertEquals(RepoCiInputs.LOG_LINES, lines.length);
        assertEquals("line 120", lines[0]);
        assertEquals("line 199", lines[lines.length - 1]);
        assertFalse(tail.contains("\u001B") || tail.contains("2026-12-04T"), tail);
    }

    @Test
    void aLogOfVeryLongLinesStaysUnderItsCharacterCap() {
        String tail = RepoCiInputs.cleanTail(("y".repeat(1_000) + "\n").repeat(20));

        assertEquals(RepoCiInputs.LOG_CHARS, tail.length());
    }

    private List<ContextItem> read(boolean untrusted) {
        return RepoCiInputs.read(source(), new RepoCiInputs.Request(REPO, 7, "abc123def456789", List.of("src/A.java"),
                untrusted ? RepoCiInputs.Trust.UNTRUSTED : RepoCiInputs.Trust.SAME_REPOSITORY));
    }

    private static ScanningAlert alert(String path) {
        return new ScanningAlert("CodeQL", "java/sql-injection", "high", path, 12, "TEST tainted query");
    }

    private DiffSource source() {
        return new DiffSource() {
            @Override
            public ScmType type() {
                return ScmType.GITHUB;
            }

            @Override
            public String apiHost() {
                return "api.example.invalid";
            }

            @Override
            public PullRequest fetchPullRequest(RepoRef repo, long prId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Diff fetchDiff(RepoRef repo, long prId, String commit) {
                throw new UnsupportedOperationException();
            }

            @Override
            public List<CheckRun> fetchCheckRuns(RepoRef repo, String commit) {
                if (checksFailure != null) {
                    throw checksFailure;
                }
                return checks;
            }

            @Override
            public List<CheckRun> fetchCommitStatuses(RepoRef repo, String commit) {
                if (statusesFailure != null) {
                    throw statusesFailure;
                }
                return statuses;
            }

            @Override
            public LogTail fetchCheckLogTail(RepoRef repo, CheckRun check, int maxBytes) {
                logsRead.add(check.logRef());
                if (logFailure != null) {
                    throw logFailure;
                }
                return new LogTail("TEST log of " + check.name(), logReachedEnd);
            }

            @Override
            public List<ScanningAlert> fetchScanningAlerts(RepoRef repo, long prId) {
                if (alertsFailure != null) {
                    throw alertsFailure;
                }
                return alerts;
            }
        };
    }

    private static final class Refused extends RuntimeException implements ScmApiException {

        private final int status;

        Refused(int status) {
            super("TEST refused");
            this.status = status;
        }

        @Override
        public int status() {
            return status;
        }
    }
}
