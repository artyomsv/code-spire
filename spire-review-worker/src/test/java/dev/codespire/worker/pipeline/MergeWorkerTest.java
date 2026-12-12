package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.FindingsMerged;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The merge of a review's separate agents (review agents 2b, Task 7): duplicates across agents post once, the 7a rule
 * runs after the merge, a re-review drops anchor collisions once, an unreadable answer is a failed agent, and a merge
 * sent again emits an equal event.
 */
class MergeWorkerTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private MergeWorker worker;
    private ReviewWorkerTest.InMemoryIdempotency idempotency;
    private EncryptionService encryption;
    private ObjectMapper mapper;
    private List<IntegrationEvent> emitted;

    @BeforeEach
    void setUp() {
        idempotency = new ReviewWorkerTest.InMemoryIdempotency();
        encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
        mapper = new ObjectMapper();
        emitted = new ArrayList<>();
        AgentReviewWorker agentReviews = new AgentReviewWorker();
        agentReviews.encryption = encryption;
        agentReviews.mapper = mapper;
        worker = new MergeWorker();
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
    }

    @Test
    void duplicatesAcrossAgentsPostOnce() throws Exception {
        store("security", finding(12, Severity.MAJOR, "TEST a short scenario").withAgent("security"));
        store("correctness", finding(12, Severity.MAJOR, "TEST the longer failure scenario").withAgent("correctness"));

        worker.merge(merge(List.of("correctness", "security"), List.of()));

        ReviewResult merged = lastMerged().result();
        assertEquals(1, merged.findings().size(), merged.findings().toString());
        assertEquals("correctness,security", merged.findings().getFirst().agent());
    }

    @Test
    void sevenAAppliesAfterTheMerge() throws Exception {
        store("security", finding(12, Severity.MAJOR, null).withAgent("security"),
                finding(40, Severity.MAJOR, null).withAgent("security"));
        store("correctness", finding(12, Severity.MAJOR, "TEST an empty list divides by zero").withAgent("correctness"));

        worker.merge(merge(List.of("correctness", "security"), List.of()));

        ReviewResult merged = lastMerged().result();
        assertEquals(List.of(12), merged.findings().stream().map(f -> f.range().startLine()).toList(),
                "the joined finding has the scenario; the lone one without is left out");
        assertEquals(1, merged.unprovenDropped());
    }

    @Test
    void aReReviewDropsAnchorCollisionsOnce() throws Exception {
        store("security", finding(12, Severity.MAJOR, "TEST still open").withAgent("security"));
        store("correctness", finding(12, Severity.MAJOR, "TEST still open, again").withAgent("correctness"),
                finding(30, Severity.MAJOR, "TEST a new one").withAgent("correctness"));
        FindingVerdict stillOpen = new FindingVerdict("TEST-thread", "src/A.java", 12, FindingVerdict.Status.STILL_OPEN,
                "TEST");

        worker.merge(new MergeFindings(REVIEW_ID, REPO, 7L, COMMIT, 1, List.of("correctness", "security"), List.of(),
                null, List.of(stillOpen), "TEST-scm"));

        FindingsMerged merged = lastMerged();
        assertEquals(List.of(30), merged.result().findings().stream().map(f -> f.range().startLine()).toList());
        assertEquals(List.of(stillOpen), merged.verdicts());
    }

    @Test
    void aMissingAnswerIsAFailedAgent() throws Exception {
        store("security", finding(12, Severity.MINOR, "TEST").withAgent("security"));

        worker.merge(merge(List.of("security", "tests"), List.of(new FailedAgent("docs", "no answer before the deadline"))));

        FindingsMerged merged = lastMerged();
        assertEquals(List.of("security"), merged.answered());
        assertEquals(List.of(new FailedAgent("docs", "no answer before the deadline"),
                new FailedAgent("tests", AgentReviewWorker.UNREADABLE)), merged.result().failedAgents());
    }

    @Test
    void nothingReadableSaysNothingFinished() {
        worker.merge(merge(List.of(""), List.of()));

        FindingsMerged merged = lastMerged();
        assertTrue(merged.answered().isEmpty());
        assertEquals(List.of(new FailedAgent(FailedAgent.COMBINED, AgentReviewWorker.UNREADABLE)),
                merged.result().failedAgents());
    }

    @Test
    void aReSentMergeEmitsAnEqualEvent() throws Exception {
        store("security", finding(12, Severity.MAJOR, "TEST").withAgent("security"));
        store("", finding(20, Severity.MINOR, "TEST combined"));

        worker.merge(merge(List.of("", "security"), List.of()));
        worker.merge(merge(List.of("", "security"), List.of()));

        assertEquals(2, emitted.size());
        assertEquals(emitted.getFirst(), emitted.getLast());
    }

    // --- harness reviews (review agents, increment 3) ---

    @Test
    void aHarnessMergeReadsTheHarnessKeys() throws Exception {
        storeUnder(HarnessAgentClaims.keyOf("security", 1), finding(12, Severity.MAJOR, "TEST a").withAgent("security"));
        storeUnder(HarnessAgentClaims.keyOf(null, 1), finding(30, Severity.MINOR, "TEST b"));
        store("tests", finding(50, Severity.MAJOR, "TEST an API answer").withAgent("tests"));

        worker.merge(merge(List.of("", "security", "tests"), List.of()).withHarness());

        FindingsMerged merged = lastMerged();
        assertEquals(List.of("", "security"), merged.answered());
        assertEquals(List.of(12, 30), merged.result().findings().stream().map(f -> f.range().startLine()).toList());
        assertEquals(List.of(new FailedAgent("tests", AgentReviewWorker.UNREADABLE)), merged.result().failedAgents(),
                "an answer stored under an API key is not a harness run's");
    }

    @Test
    void duplicatesAcrossHarnessAgentsPostOnce() throws Exception {
        storeUnder(HarnessAgentClaims.keyOf("security", 1), finding(12, Severity.MAJOR, "TEST a").withAgent("security"));
        storeUnder(HarnessAgentClaims.keyOf("correctness", 1),
                finding(12, Severity.MAJOR, "TEST b, longer").withAgent("correctness"));

        worker.merge(merge(List.of("correctness", "security"), List.of()).withHarness());

        ReviewResult merged = lastMerged().result();
        assertEquals(1, merged.findings().size(), merged.findings().toString());
        assertEquals("correctness,security", merged.findings().getFirst().agent());
    }

    @Test
    void sevenAAppliesOnceAfterTheHarnessMerge() throws Exception {
        storeUnder(HarnessAgentClaims.keyOf("tests", 1), finding(12, Severity.MAJOR, null).withAgent("tests"));

        worker.merge(merge(List.of("tests"), List.of()).withHarness());

        ReviewResult merged = lastMerged().result();
        assertEquals(List.of(), merged.findings());
        assertEquals(1, merged.unprovenDropped());
    }

    @Test
    void theLeadsVerdictsDropAnchorCollisions() throws Exception {
        storeUnder(HarnessAgentClaims.keyOf("tests", 1), finding(12, Severity.MAJOR, "TEST again").withAgent("tests"),
                finding(30, Severity.MAJOR, "TEST new").withAgent("tests"));
        FindingVerdict stillOpen = new FindingVerdict("TEST-thread", "src/A.java", 12, FindingVerdict.Status.STILL_OPEN,
                "TEST");

        worker.merge(new MergeFindings(REVIEW_ID, REPO, 7L, COMMIT, 1, List.of("tests"), List.of(), null,
                List.of(stillOpen), "TEST-scm").withHarness());

        assertEquals(List.of(30), lastMerged().result().findings().stream().map(f -> f.range().startLine()).toList());
    }

    @Test
    void aHarnessMergeHasNoReconcileClipping() throws Exception {
        storeUnder(HarnessAgentClaims.keyOf("tests", 1), finding(12, Severity.MAJOR, "TEST").withAgent("tests"));
        idempotency.markPosted(REVIEW_ID, COMMIT, ReconcileCall.RECONCILE_KEY, mapper.writeValueAsString(
                new ReconcileCall.ReconcileOutcome(List.of(), null, true, List.of("src/Cut.java"), List.of())));

        worker.merge(merge(List.of("tests"), List.of()).withHarness());

        assertFalse(lastMerged().result().truncated(), "a harness review made no reconcile call to be cut");
    }

    // --- fixtures ---

    private FindingsMerged lastMerged() {
        return assertInstanceOf(FindingsMerged.class, emitted.getLast());
    }

    private static MergeFindings merge(List<String> answered, List<FailedAgent> failed) {
        return new MergeFindings(REVIEW_ID, REPO, 7L, COMMIT, 1, answered, failed, null, null, "TEST-scm");
    }

    private static Finding finding(int line, Severity severity, String scenario) {
        return new Finding("src/A.java", new LineRange(line, line), severity, FindingCategory.CORRECTNESS,
                "TEST message " + line, null).withScenario(scenario);
    }

    /** What the agent lane stored for {@code agent} ({@code ""} for the combined group) on run 1. */
    private void store(String agent, Finding... findings) throws Exception {
        storeUnder(AgentReviewWorker.keyOf(agent, 1), findings);
    }

    /** What a lane stored under {@code key}, in the agent lane's encrypted format, which both lanes share. */
    private void storeUnder(String key, Finding... findings) throws Exception {
        ReviewResult result = new ReviewResult(List.of(findings), "TEST summary " + key, null);
        idempotency.markPosted(REVIEW_ID, COMMIT, key, encryption.encryptString(mapper.writeValueAsString(result),
                AgentReviewWorker.aad(REVIEW_ID, COMMIT, key)));
    }

    /** The compare from the prior head and the pull request's diff: nothing changed, unless a test says otherwise. */
    private String compareText = "";

    /** Review of PR #531: a late-round merge keeps a Major on the changed lines and lists one off them. */
    @Test
    void aLateRoundMergeListsAMajorOffTheChangedLines() throws Exception {
        compareText = """
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -11,1 +11,2 @@
                 eleven
                +twelve
                """;
        store("security", finding(12, Severity.MAJOR, "TEST on the delta").withAgent("security"),
                finding(40, Severity.MAJOR, "TEST off the delta").withAgent("security"));

        worker.merge(new MergeFindings(REVIEW_ID, REPO, 7L, COMMIT, 1, List.of("security"), List.of(),
                new dev.codespire.contract.review.PriorRun("1".repeat(40), null, List.of()), List.of(), "TEST-scm")
                .withReviewRound(new dev.codespire.contract.review.ReviewRound(4, 3, dev.codespire.contract.review.ReviewRound.NO_LIMIT)));

        ReviewResult merged = lastMerged().result();
        assertEquals(List.of(12), merged.findings().stream().map(f -> f.range().startLine()).toList());
        assertTrue(merged.summary().contains("`src/A.java:40` (Major)"), merged.summary());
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
            public Diff fetchDiff(RepoRef repo, long prId, String commit) {
                return new Diff(commit, dev.codespire.diff.UnifiedDiffParser.parse(compareText), false);
            }

            @Override
            public String fetchCompareDiff(RepoRef repo, String base, String head) {
                return compareText;
            }
        };
    }
}
