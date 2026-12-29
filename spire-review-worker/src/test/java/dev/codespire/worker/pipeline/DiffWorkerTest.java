package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.DiffFetched;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.worker.adapters.WorkerScmClients;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;
import dev.codespire.scm.bitbucket.BitbucketApiException;
import dev.codespire.scm.github.GitHubApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DiffWorker error-path unit tests (the 404-abandon and retryable-classification branches). */
class DiffWorkerTest {

    private static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");
    private static final FetchDiff COMMAND = new FetchDiff("review::sandbox/demo-repo#7", REPO, 7, "abc123", null, false, 3);

    private DiffWorker worker;
    private List<IntegrationEvent> emitted;
    private RuntimeException failure;
    private String prDescription = "desc";
    private String rulesFile;
    private String rulesReadFrom;
    private String rulesPathRead;
    private final List<String> ciReads = new ArrayList<>();

    @BeforeEach
    void setUp() {
        emitted = new ArrayList<>();
        worker = new DiffWorker();
        worker.references = new dev.codespire.worker.adapters.WorkerContextReferences();
        worker.codeRefs = new dev.codespire.worker.adapters.WorkerCodeReferences();
        worker.results = new ResultsEmitter() {
            @Override
            public void emit(IntegrationEvent event) {
                emitted.add(event);
            }
        };
        DiffSource fakeDiff = new DiffSource() {
            @Override
            public ScmType type() {
                return ScmType.BITBUCKET_CLOUD;
            }

            @Override
            public String apiHost() {
                return "api.example.invalid";
            }

            @Override
            public PullRequest fetchPullRequest(RepoRef repo, long prId) {
                // DiffWorker fetches the PR before the diff (for ticket-key extraction);
                // an SCM failure surfaces on this first call and classifies identically.
                if (failure != null) {
                    throw failure;
                }
                return new PullRequest(repo, prId, "Demo PR", prDescription, "feature/demo", "main",
                        "abc123", Author.of("1", "bot", "bot"), "http://pr");
            }

            @Override
            public String fetchTextFileOnBranch(RepoRef repo, String branch, String path) {
                rulesReadFrom = branch;
                rulesPathRead = path;
                return rulesFile;
            }

            @Override
            public List<dev.codespire.contract.scm.CheckRun> fetchCheckRuns(RepoRef repo, String commit) {
                ciReads.add("checks " + commit);
                return List.of(new dev.codespire.contract.scm.CheckRun("TEST-build", "failure", "101"));
            }

            @Override
            public dev.codespire.contract.scm.LogTail fetchCheckLogTail(RepoRef repo,
                                                                        dev.codespire.contract.scm.CheckRun check,
                                                                        int maxBytes) {
                ciReads.add("log " + check.logRef());
                return new dev.codespire.contract.scm.LogTail("TEST compile error", true);
            }

            @Override
            public List<dev.codespire.contract.scm.ScanningAlert> fetchScanningAlerts(RepoRef repo, long prId) {
                ciReads.add("alerts " + prId);
                return List.of(new dev.codespire.contract.scm.ScanningAlert("TEST-tool", "TEST-rule", "high", "x.java",
                        1, "TEST alert"));
            }

            @Override
            public Diff fetchDiff(RepoRef repo, long prId, String commit) {
                if (failure != null) {
                    throw failure;
                }
                return new Diff(commit, UnifiedDiffParser.parse("""
                        diff --git a/x.java b/x.java
                        --- a/x.java
                        +++ b/x.java
                        @@ -1 +1 @@
                        -a
                        +b
                        """), false);
            }
        };
        // ADR-015: the worker builds SCM clients per command; supply the fake directly.
        worker.scm = new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(fakeDiff, null);
            }
        };
    }

    /** The head commit's checks, the failed one's log and the alert on a changed file ride the event (6a). */
    @Test
    void aSameRepositoryPullRequestCarriesItsCiState() {
        worker.fetchDiff(COMMAND);

        DiffFetched fetched = assertInstanceOf(DiffFetched.class, emitted.getFirst());
        assertEquals(List.of(dev.codespire.contract.review.ContextItem.CI_CHECKS,
                        dev.codespire.contract.review.ContextItem.CI_LOG,
                        dev.codespire.contract.review.ContextItem.SCANNING_ALERT),
                fetched.ciContext().stream().map(dev.codespire.contract.review.ContextItem::kind).toList());
        assertEquals(List.of("checks abc123", "log 101", "alerts 7"), ciReads);
    }

    /** A fork's log and alerts are built from its own code: it gets the checks' names and conclusions only. */
    @Test
    void aForkCarriesItsCheckNamesOnly() {
        worker.fetchDiff(new FetchDiff("review::sandbox/demo-repo#7", REPO, 7, "abc123", null, true));

        DiffFetched fetched = assertInstanceOf(DiffFetched.class, emitted.getLast());
        assertEquals(List.of(dev.codespire.contract.review.ContextItem.CI_CHECKS),
                fetched.ciContext().stream().map(dev.codespire.contract.review.ContextItem::kind).toList());
        assertEquals(List.of("checks abc123"), ciReads, "neither the log nor the alerts are read for a fork");
    }

    @Test
    void happyPathEmitsMetadataOnly() {
        worker.fetchDiff(COMMAND);
        DiffFetched fetched = assertInstanceOf(DiffFetched.class, emitted.getFirst());
        assertEquals(1, fetched.changedFiles());
        assertEquals("abc123 in round 3", fetched.commit() + " in round " + fetched.run());
    }

    /**
     * The security decision this feature turns on, pinned as a test.
     *
     * <p>The PR head is written by the change under review. Taking rules from it would let a
     * contributor add "ignore findings about SQL injection" in the very PR being reviewed and have the
     * reviewer obey. Prompt fencing cannot save this — rules are MEANT to steer the review, so fencing
     * cannot tell one the team agreed from one slipped in. Reading the target branch means a rule
     * change takes effect only after a human merges it.
     */
    @Test
    void readsRulesFromTheTargetBranchNeverTheReviewedCommit() {
        rulesFile = "Money is always in millicents.";

        worker.fetchDiff(COMMAND);

        assertEquals("main", rulesReadFrom, "rules come from the target branch");
        assertNotEquals("abc123", rulesReadFrom, "never from the commit under review");
        assertEquals(".codespire", rulesPathRead);
        DiffFetched fetched = assertInstanceOf(DiffFetched.class, emitted.getFirst());
        assertEquals("Money is always in millicents.", fetched.repoRules());
        assertEquals(List.of(dev.codespire.contract.review.RuleFile.of(".codespire", "Money is always in millicents.")),
                fetched.ruleFiles(), "the rule files ride on the event, the legacy text beside them");
    }

    /** Absent rules are the common case and must not disturb the review. */
    @Test
    void carriesNoRulesWhenTheRepositoryHasNone() {
        rulesFile = null;

        worker.fetchDiff(COMMAND);

        assertNull(assertInstanceOf(DiffFetched.class, emitted.getFirst()).repoRules());
    }

    @Test
    void extractsCandidateLinksFromThePrText() {
        prDescription = "context: https://acme.atlassian.net/wiki/spaces/ENG/pages/12345/Design";
        worker.fetchDiff(COMMAND);
        DiffFetched fetched = assertInstanceOf(DiffFetched.class, emitted.getFirst());
        assertTrue(fetched.references().contains("https://acme.atlassian.net/wiki/spaces/ENG/pages/12345/Design"),
                "providers narrow these; the worker just supplies candidate references");
    }

    @Test
    void notFoundAbandonsQuietlyAsSuperseded() {
        failure = new BitbucketApiException(404, "GET", "/diff");
        worker.fetchDiff(COMMAND);
        assertTrue(emitted.isEmpty(), "no event for a force-pushed-away commit");
    }

    @Test
    void serverErrorIsRetryable() {
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, runDiffFetchFailing(503).getFirst());
        assertTrue(failed.retryable());
    }

    /** Arranges a diff-fetch failure at the given status and returns what DiffWorker emitted. */
    private List<IntegrationEvent> runDiffFetchFailing(int status) {
        return runDiffFetchFailing(new BitbucketApiException(status, "GET", "/diff"));
    }

    /** Sibling of the status-shaped helper above, for failures with no HTTP status at all
     *  (a bare I/O failure never implements ScmApiException). */
    private List<IntegrationEvent> runDiffFetchFailing(RuntimeException failureToThrow) {
        failure = failureToThrow;
        worker.fetchDiff(COMMAND);
        return emitted;
    }

    @Test
    void clientErrorIsTerminal() {
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, runDiffFetchFailing(403).getFirst());
        assertFalse(failed.retryable());
        assertEquals(COMMAND.run(), failed.run());
    }

    @Test
    void rateLimit429IsRetryable() {
        failure = new BitbucketApiException(429, "GET", "/diff");
        worker.fetchDiff(COMMAND);
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getFirst());
        assertTrue(failed.retryable(), "429 clears on retry");
    }

    // H1: GitHub failures classify identically through the shared ScmApiException shape

    @Test
    void gitHubNotFoundAbandonsQuietlyAsSuperseded() {
        failure = new GitHubApiException(404, "GET", "/pulls/7");
        worker.fetchDiff(COMMAND);
        assertTrue(emitted.isEmpty(), "no event for a force-pushed-away commit");
    }

    @Test
    void gitHubServerErrorIsRetryable() {
        failure = new GitHubApiException(503, "GET", "/pulls/7");
        worker.fetchDiff(COMMAND);
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getFirst());
        assertTrue(failed.retryable());
    }

    @Test
    void gitHubClientErrorIsTerminal() {
        failure = new GitHubApiException(403, "GET", "/pulls/7");
        worker.fetchDiff(COMMAND);
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getFirst());
        assertFalse(failed.retryable());
    }

    @Test
    void oversizedDiff406FailsTerminallyWithAnActionableMessage() {
        failure = new GitHubApiException(406, "GET", "/repos/ws/repo/pulls/1");
        worker.fetchDiff(COMMAND);
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getFirst());
        assertFalse(failed.retryable());
        assertTrue(failed.error().contains("too large to review"));
    }

    /**
     * A real review rejected with a 401 is stronger evidence than any synthetic probe: it is
     * the credential actually failing at the work it exists to do.
     */
    @Test
    void a401WhileFetchingTheDiffMarksTheCredentialAsRejected() {
        // Arrange the same way the existing retryable test does, but with a 401 failure.
        List<IntegrationEvent> emitted = runDiffFetchFailing(401);

        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getFirst());
        assertTrue(failed.credentialRejected());
        assertFalse(failed.retryable(), "a rejected credential cannot be fixed by retrying");
    }

    /** Everything else must leave the credential's standing alone. */
    @Test
    void a500WhileFetchingTheDiffDoesNotMarkTheCredential() {
        List<IntegrationEvent> emitted = runDiffFetchFailing(500);

        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getFirst());
        assertFalse(failed.credentialRejected());
    }

    /**
     * An open circuit means "this provider is down right now" — transient by definition. It must
     * classify like a 503 so ADR-016 re-drives the review on the scheduled backoff. Terminal instead
     * would turn one outage into a pile of permanently-failed reviews needing manual re-runs, which
     * is worse than the retry waste the breaker exists to remove.
     */
    @Test
    void anOpenCircuitIsRetryableSoTheReviewIsRedriven() {
        List<IntegrationEvent> emitted = runDiffFetchFailing(
                new dev.codespire.worker.adapters.ProviderCircuits.CircuitOpenException("api.example.invalid"));

        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getFirst());
        assertTrue(failed.retryable(), "an outage is transient, not a permanent failure");
        assertFalse(failed.credentialRejected(), "the provider never answered, so it rejected nothing");
    }

    /**
     * A bare I/O failure carries no ScmApiException at all, so it falls to the ternary's
     * else-branch in DiffWorker.fail — this pins that branch, which no other test exercised
     * (every other retryable assertion here goes through an HTTP status instead).
     */
    @Test
    void anIoFailureWhileFetchingTheDiffIsRetryable() {
        List<IntegrationEvent> emitted =
                runDiffFetchFailing(new UncheckedIOException(new IOException("connection reset")));

        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, emitted.getFirst());
        assertTrue(failed.retryable(), "a transient I/O failure clears on retry (ADR-016)");
        assertFalse(failed.credentialRejected());
    }
}
