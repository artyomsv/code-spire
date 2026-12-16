package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.FindingsMerged;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The agent merge bounds a force push as the review call does (force-push design §3). */
class MergeWorkerForcePushTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final String PRIOR = "1".repeat(40);
    private static final String THEN = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -11,1 +11,2 @@
             eleven
            +twelve
            """;
    private static final String NOW = THEN.replace("+twelve", "+TWELVE");

    private final InMemoryIdempotency idempotency = new InMemoryIdempotency();
    private final EncryptionService encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<IntegrationEvent> emitted = new ArrayList<>();
    private final List<String> compares = new ArrayList<>();

    @Test
    void aForcePushBoundsTheMergedFindings() throws Exception {
        idempotency.markPosted(REVIEW_ID, PRIOR, ReviewBase.KEY, "c".repeat(40));
        store(finding(12, "TEST on the delta"), finding(40, "TEST off the delta"));

        worker().merge(new MergeFindings(REVIEW_ID, REPO, 7L, COMMIT, 1, List.of("security"), List.of(),
                new PriorRun(PRIOR, null, List.of()), List.of(), "TEST-scm").withReviewRound(new ReviewRound(2, 3)));

        ReviewResult merged = assertInstanceOf(FindingsMerged.class, emitted.getLast()).result();
        assertEquals(List.of(12), merged.findings().stream().map(f -> f.range().startLine()).toList());
        assertTrue(merged.summary().contains("(compared through a force push)"), merged.summary());
        assertEquals(List.of("c".repeat(40) + "..." + PRIOR), compares, "the pull request as reviewed");
    }

    private MergeWorker worker() {
        AgentReviewWorker agentReviews = new AgentReviewWorker();
        agentReviews.encryption = encryption;
        agentReviews.mapper = mapper;
        MergeWorker worker = new MergeWorker();
        worker.idempotency = idempotency;
        worker.agentReviews = agentReviews;
        worker.mapper = mapper;
        worker.results = new ResultsEmitter() {
            @Override
            public void emit(IntegrationEvent event) {
                emitted.add(event);
            }
        };
        worker.scm = new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(source(), new ReviewWorkerTest.RecordingSink());
            }
        };
        return worker;
    }

    private static Finding finding(int line, String scenario) {
        return new Finding("src/A.java", new LineRange(line, line), Severity.MINOR, FindingCategory.CORRECTNESS,
                "TEST message " + line, null).withScenario(scenario).withAgent("security");
    }

    private void store(Finding... findings) throws Exception {
        String key = AgentReviewWorker.keyOf("security", 1);
        ReviewResult result = new ReviewResult(List.of(findings), "TEST summary " + key, null);
        idempotency.markPosted(REVIEW_ID, COMMIT, key, encryption.encryptString(mapper.writeValueAsString(result),
                AgentReviewWorker.aad(REVIEW_ID, COMMIT, key)));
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
                throw new UnsupportedOperationException("the merge reads no pull request");
            }

            @Override
            public Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head) {
                return Optional.of(false);
            }

            @Override
            public Diff fetchDiff(RepoRef repo, long prId, String commit) {
                return new Diff(commit, dev.codespire.diff.UnifiedDiffParser.parse(NOW), false);
            }

            @Override
            public String fetchCompareDiff(RepoRef repo, String base, String head) {
                compares.add(base + "..." + head);
                return THEN;
            }
        };
    }
}
