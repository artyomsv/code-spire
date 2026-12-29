package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import dev.codespire.worker.adapters.WorkerScmClients;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;
import dev.codespire.scm.github.GitHubApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.codespire.worker.pipeline.ReviewWorkerTest.RecordingSink;
import dev.codespire.worker.pipeline.ReviewWorkerTest.InMemoryBlobStore;
import dev.codespire.worker.pipeline.ReviewWorkerTest.CapturingPromptLog;

abstract class ReviewWorkerFixture {
    static final RepoRef REPO = new RepoRef("sandbox", "demo-repo");
    static final String REVIEW_ID = "review::sandbox/demo-repo#9";
    static final String COMMIT = "abc123";
    static final String DIFF = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,2 +1,3 @@
             class A {
            +    int added = 1;
             }
            """;
    static final String NEW_FILE_DIFF = """
            diff --git a/src/New.java b/src/New.java
            new file mode 100644
            --- /dev/null
            +++ b/src/New.java
            @@ -0,0 +1,3 @@
            +class New {
            +    int x = 1;
            +}
            """;
    static final String INCREMENTAL_DIFF_TOUCHED_ONLY = """
            diff --git a/src/Touched.java b/src/Touched.java
            --- a/src/Touched.java
            +++ b/src/Touched.java
            @@ -4,3 +4,3 @@
             line4
            -old5
            +new5
             line6
            """;
    static final String RENAME_DIFF = """
            diff --git a/src/Old.java b/src/New.java
            rename from src/Old.java
            rename to src/New.java
            """;

    ReviewWorker worker;
    List<IntegrationEvent> emitted;
    RecordingSink sink;
    InMemoryIdempotency idempotency;
    List<Prompt> llmCalls;
    CapturingPromptLog loggedPrompts;
    RuntimeException diffFailure;
    String diffText;
    String compareDiff;
    RuntimeException compareFailure;
    int compareDiffFetches;
    String reconcileResponse;
    String reviewResponse;
    /** Whether the fake provider reports having stopped at its output limit. */
    boolean reviewOutputCapped;

    @BeforeEach
    void setUp() {
        emitted = new ArrayList<>();
        sink = new RecordingSink();
        idempotency = new InMemoryIdempotency();
        llmCalls = new ArrayList<>();
        diffFailure = null;
        diffText = DIFF;
        compareDiff = "diff --git a/inc b/inc";
        compareFailure = null;
        compareDiffFetches = 0;
        reconcileResponse = "{\"verdicts\":[{\"id\":1,\"status\":\"resolved\",\"note\":\"fixed\"}]}";
        reviewResponse = "{\"summary\":\"s\",\"findings\":[]}";
        reviewOutputCapped = false;

        worker = new ReviewWorker();
        loggedPrompts = new CapturingPromptLog();
        worker.promptLog = loggedPrompts;
        worker.mapper = new ObjectMapper();
        worker.inlinePostThrottleMs = 0;
        worker.rateLimitRetryCapSeconds = 0;
        // Large so the per-message budget guard never trips in existing tests (every wait here
        // is already capped to 0 seconds by rateLimitRetryCapSeconds — this just keeps the
        // budget itself from being the reason a retry is skipped).
        worker.rateLimitBudgetSeconds = 180;
        worker.results = new ResultsEmitter() {
            @Override
            public void emit(IntegrationEvent event) {
                emitted.add(event);
            }
        };
        worker.idempotency = idempotency;
        worker.contextReader = contextReader(new InMemoryBlobStore());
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
                return new PullRequest(repo, prId, "TEST pr", "TEST", "feature/t", "main",
                        COMMIT, Author.of("TEST-id", "test", "Test"), "https://example.invalid");
            }

            @Override
            public Diff fetchDiff(RepoRef repo, long prId, String commit) {
                if (diffFailure != null) {
                    throw diffFailure;
                }
                return new Diff(commit, UnifiedDiffParser.parse(diffText), false);
            }

            @Override
            public String fetchCompareDiff(RepoRef repo, String base, String head) {
                compareDiffFetches++;
                if (compareFailure != null) {
                    throw compareFailure;
                }
                return compareDiff;
            }
        };
        // ADR-015: the worker builds SCM clients per command; supply the fakes directly.
        worker.scm = new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(fakeDiff, sink);
            }
        };
        worker.llm = llmWrapping(new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
                llmCalls.add(prompt);
                boolean isReconcile = prompt.user().contains("Prior findings");
                String text = isReconcile ? reconcileResponse : reviewResponse;
                return CompletableFuture.completedFuture(new Completion(text, ModelUsage.of("m", 1, 1),
                        !isReconcile && reviewOutputCapped));
            }
        });
    }

    /** Wrap a fake LlmProvider as the per-command WorkerLlmProvider the worker now injects. */
    static WorkerLlmProvider llmWrapping(LlmProvider provider) {
        return new WorkerLlmProvider() {
            @Override
            public LlmClient forCommand(GenerateReview command) {
                return new LlmClient(provider, new ModelParams(provider.id(), 0.2, null));
            }
        };
    }

    /** The context reader over an in-memory blob store, the way the worker reads the assembled context. */
    static AssembledContextReader contextReader(InMemoryBlobStore blobs) {
        AssembledContextReader reader = new AssembledContextReader();
        reader.blobStore = blobs;
        reader.mapper = new ObjectMapper();
        return reader;
    }

    static Finding finding(String path, int line) {
        return new Finding(path, new LineRange(line, line), Severity.INFO, "msg " + line, null);
    }

    PostComments postCommand(List<Finding> findings) {
        return new PostComments(REVIEW_ID, REPO, 9, COMMIT,
                new ReviewResult(findings, "summary", ModelUsage.of("m", 0, 0)), null);
    }

    /** Follow-up PostComments: verdicts drive thread actions, newFindings post fresh (ADR-019). */
    PostComments postCommand(List<FindingVerdict> verdicts, List<Finding> newFindings,
                                     String priorSummaryRef) {
        return new PostComments(REVIEW_ID, REPO, 9, COMMIT,
                new ReviewResult(newFindings, "summary", ModelUsage.of("m", 0, 0)), null,
                verdicts, priorSummaryRef);
    }

    static FindingVerdict verdict(String threadRef, FindingVerdict.Status status) {
        String note = status == FindingVerdict.Status.STILL_OPEN ? null : "note";
        return new FindingVerdict(threadRef, "src/A.java", 1, status, note);
    }

    List<FindingVerdict> verdictsRSA() {
        return List.of(
                verdict("t-1", FindingVerdict.Status.RESOLVED),
                verdict("t-2", FindingVerdict.Status.STILL_OPEN),
                verdict("t-3", FindingVerdict.Status.ACKNOWLEDGED));
    }

    List<FindingVerdict> oneResolvedVerdict(String threadRef) {
        return List.of(verdict(threadRef, FindingVerdict.Status.RESOLVED));
    }

    List<FindingVerdict> oneStillOpenVerdict(String threadRef) {
        return List.of(verdict(threadRef, FindingVerdict.Status.STILL_OPEN));
    }

    List<Finding> oneNewFinding() {
        return List.of(finding("src/New.java", 3));
    }

    List<Finding> noNewFindings() {
        return List.of();
    }

    CommentsPosted lastCommentsPosted() {
        return assertInstanceOf(CommentsPosted.class, emitted.getLast());
    }

    // --- the forge-native review path (ADR-047 §5.1) ---

    PostComments nativeCommand(List<Finding> findings, ReviewVerdict assessment, boolean mayApprove) {
        return postCommand(findings).withVerdict(assessment, mayApprove ? assessment : ReviewVerdict.COMMENT, mayApprove);
    }

    static final java.time.Instant START = java.time.Instant.parse("2026-12-24T12:00:00Z");

    void at(java.time.Instant instant) {
        worker.postClock = java.time.Clock.fixed(instant, java.time.ZoneOffset.UTC);
    }

    static final String HEADER = "### Code Spire review (`" + COMMIT + "`)";
    static final String RUN_MARKER = " <!-- code-spire-run:run-2 --> <!-- code-spire-part:1 -->";

    void restartPoster() {
        ReviewWorker restarted = new ReviewWorker();
        restarted.scm = worker.scm;
        restarted.mapper = new ObjectMapper();
        restarted.idempotency = idempotency;
        restarted.results = worker.results;
        worker = restarted;
    }

    static RuntimeException limited() {
        return new GitHubApiException(403, "POST", "/reviews", null, true, null) {
            @Override public boolean isContentCreationLimited() { return true; }
        };
    }

}
