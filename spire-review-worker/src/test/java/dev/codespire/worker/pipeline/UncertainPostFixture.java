package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.Finding;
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
import dev.codespire.worker.adapters.WorkerScmClients;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** One review with one finding, delivered to a real worker over fakes; its claims live from one delivery to the next. */
final class UncertainPostFixture {

    static final String KEY_A2 = "src/A.java:2:NEW";
    private static final RepoRef REPO = new RepoRef("TEST-ws", "TEST-repo");
    private static final String REVIEW_ID = "review::TEST-ws/TEST-repo#9";
    private static final String COMMIT = "TEST-commit";
    private static final String DIFF = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,2 +1,2 @@
             line1
            -old2
            +new2
            """;

    final List<IntegrationEvent> emitted = new ArrayList<>();
    final UncertainForge sink = new UncertainForge();
    private final InMemoryIdempotency idempotency = new InMemoryIdempotency();
    private String diff = DIFF;
    /** The claim round and the run token of the next post; 0 is the claims that every round of the commit shares. */
    int claimRound;
    String runToken = "run-2";

    /** Delivers the command once, to a worker that posts through {@code forge}. */
    void postOneFinding(CommentSink forge) {
        post(forge, List.of(new Finding("src/A.java", new LineRange(2, 2), Severity.INFO, "TEST message", null)));
    }

    /** Delivers a review with one finding on each of the first {@code lines} lines of a new file; the last is a blocker. */
    void postFindings(CommentSink forge, int lines) {
        diff = "diff --git a/src/B.java b/src/B.java\nnew file mode 100644\n--- /dev/null\n+++ b/src/B.java\n@@ -0,0 +1,"
                + lines + " @@\n" + "+TEST line\n".repeat(lines);
        post(forge, IntStream.rangeClosed(1, lines).mapToObj(line -> new Finding("src/B.java", new LineRange(line, line),
                line == lines ? Severity.BLOCKER : Severity.MINOR, "TEST finding " + line + ".", null)).toList());
    }

    private void post(CommentSink forge, List<Finding> findings) {
        worker(forge).postComments(new PostComments(REVIEW_ID, REPO, 9, COMMIT,
                new ReviewResult(findings, "summary", ModelUsage.of("TEST-MODEL", 0, 0)), null)
                .withVerdict(ReviewVerdict.REQUEST_CHANGES, ReviewVerdict.REQUEST_CHANGES, true).withRunToken(runToken)
                .withClaimRound(claimRound));
    }

    CommentsPosted lastCommentsPosted() {
        return assertInstanceOf(CommentsPosted.class, emitted.getLast());
    }

    ReviewPart part() {
        return new ReviewPart(new ObjectMapper(), idempotency.parts(),
                new ReviewPartStore.Key(REVIEW_ID, COMMIT, "run-2", 1));
    }

    /** Restore the point after acceptance but before the thread or result was saved. */
    void forgetTheThread() {
        ReviewPart part = part();
        ReviewPart.Receipt receipt = part.receipt;
        dev.codespire.contract.scm.PostedReview accepted = receipt.accepted;
        receipt.accepted = new dev.codespire.contract.scm.PostedReview(accepted.reviewRef(), accepted.verdict(), Map.of());
        receipt.threads.clear();
        receipt.inline.clear();
        receipt.result = null;
        receipt.finished = false;
        part.save();
    }

    /** The review was posted by a worker that sent every comment with it, however many. */
    void sentWithEveryComment() {
        idempotency.markPosted(REVIEW_ID, COMMIT, ReviewForm.KEY, ReviewForm.Form.WITH_COMMENTS.name());
    }

    private ReviewWorker worker(CommentSink forge) {
        ReviewWorker worker = new ReviewWorker();
        worker.mapper = new ObjectMapper();
        worker.rateLimitBudgetSeconds = 180;
        worker.uncertain = new UncertainPost(0, System::nanoTime); // looks without the waits
        worker.idempotency = idempotency;
        worker.results = new ResultsEmitter() {
            @Override
            public void emit(IntegrationEvent event) {
                emitted.add(event);
            }
        };
        worker.scm = new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(new OneFileDiff(), forge);
            }
        };
        return worker;
    }

    private final class OneFileDiff implements DiffSource {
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
            return new PullRequest(repo, prId, "TEST pr", "TEST", "feature/t", "main",
                    COMMIT, Author.of("TEST-id", "test", "Test"), "https://example.invalid");
        }

        @Override
        public Diff fetchDiff(RepoRef repo, long prId, String commit) {
            return new Diff(commit, UnifiedDiffParser.parse(diff), false);
        }
    }
}
