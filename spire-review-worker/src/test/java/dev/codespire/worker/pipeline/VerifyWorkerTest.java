package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.VerifyFindings;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.FindingsVerified;
import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The API path's verify call (review quality increment 7c): it drops only what the answer refutes, counts it, keeps
 * INFO and NIT unchecked, fails open with a note, and never pays twice for one commit.
 */
class VerifyWorkerTest {

    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String DIFF = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,2 +1,3 @@
             class A {
            +    int added = 1;
             }
            """;

    private VerifyWorker worker;
    private List<IntegrationEvent> emitted;
    private List<Prompt> calls;
    private String answer;
    private RuntimeException callFailure;
    private RuntimeException diffFailure;

    @BeforeEach
    void setUp() {
        emitted = new ArrayList<>();
        calls = new ArrayList<>();
        answer = "{\"checks\": []}";
        callFailure = null;
        diffFailure = null;
        worker = new VerifyWorker();
        worker.mapper = new ObjectMapper();
        worker.encryption = new dev.codespire.encryption.EncryptionService(
                dev.codespire.encryption.EncryptionService.generateKeysetBase64());
        worker.promptLog = new PromptLog();
        worker.idempotency = new ReviewWorkerTest.InMemoryIdempotency();
        worker.results = new ResultsEmitter() {
            @Override
            public void emit(IntegrationEvent event) {
                emitted.add(event);
            }
        };
        DiffSource diff = new DiffSource() {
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
                if (diffFailure != null) {
                    throw diffFailure;
                }
                return new Diff(commit, UnifiedDiffParser.parse(DIFF), false);
            }

            @Override
            public String fetchCompareDiff(RepoRef repo, String base, String head) {
                return "";
            }
        };
        worker.scm = new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(diff, new ReviewWorkerTest.RecordingSink());
            }
        };
        LlmProvider provider = new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
                calls.add(prompt);
                if (callFailure != null) {
                    throw callFailure;
                }
                return CompletableFuture.completedFuture(new Completion(answer, ModelUsage.of("m", 3, 2), false));
            }
        };
        worker.llm = new WorkerLlmProvider() {
            @Override
            public LlmClient forCommand(VerifyFindings command) {
                return new LlmClient(provider, new ModelParams(provider.id(), 0.2, null));
            }
        };
    }

    private static Finding finding(Severity severity, String message) {
        return new Finding("src/A.java", new LineRange(2, 2), severity, FindingCategory.CORRECTNESS, message, null,
                null, "TEST-scenario");
    }

    private static VerifyFindings command(Finding... findings) {
        return new VerifyFindings(REVIEW_ID, REPO, 7, COMMIT, 1, new ReviewResult(List.of(findings), "TEST-summary",
                ModelUsage.of("m", 10, 5)), List.of(), null, null);
    }

    private FindingsVerified last() {
        return (FindingsVerified) emitted.getLast();
    }

    private static List<String> messages(ReviewResult result) {
        return result.findings().stream().map(Finding::message).toList();
    }

    @Test
    void aRefutedFindingIsDroppedAndCounted() {
        answer = "{\"checks\": [{\"id\": 1, \"confirmed\": true}, {\"id\": 2, \"confirmed\": false}]}";

        worker.verify(command(finding(Severity.MAJOR, "TEST-kept"), finding(Severity.NIT, "TEST-nit"),
                finding(Severity.MINOR, "TEST-refuted")));

        FindingsVerified verified = last();
        assertEquals(List.of("TEST-kept", "TEST-nit"), messages(verified.result()),
                "number 2 is the second checked finding, the MINOR one; the NIT is never sent");
        assertEquals(1, verified.result().verifyDropped());
        assertEquals(ModelUsage.of("m", 3, 2), verified.verifyUsage());
        assertEquals("TEST-summary", verified.result().summary());
    }

    @Test
    void onlyInfoAndNitsMakeNoCall() {
        worker.verify(command(finding(Severity.INFO, "TEST-info"), finding(Severity.NIT, "TEST-nit")));

        assertTrue(calls.isEmpty());
        assertEquals(List.of("TEST-info", "TEST-nit"), messages(last().result()));
        assertNull(last().verifyUsage(), "nothing was paid for");
    }

    @Test
    void aFailedCallPostsTheFindingsUnverifiedWithANote() {
        callFailure = new RuntimeException("TEST-down");

        worker.verify(command(finding(Severity.MAJOR, "TEST-kept")));

        assertEquals(List.of("TEST-kept"), messages(last().result()));
        assertEquals(List.of("The findings were not verified: the verify call failed."), last().result().inputNotes());
        assertNull(last().verifyUsage());
    }

    @Test
    void anUnreadableAnswerKeepsEveryFindingAndIsStillCharged() {
        answer = "TEST not json";

        worker.verify(command(finding(Severity.MAJOR, "TEST-kept")));

        assertEquals(List.of("TEST-kept"), messages(last().result()));
        assertEquals(0, last().result().verifyDropped());
        assertEquals(List.of("The findings were not verified: the verify call's answer could not be read."),
                last().result().inputNotes());
        assertEquals(ModelUsage.of("m", 3, 2), last().verifyUsage(), "the call was paid for");
    }

    @Test
    void anUnreadableDiffPostsTheFindingsUnverified() {
        diffFailure = new RuntimeException("TEST-diff");

        worker.verify(command(finding(Severity.MAJOR, "TEST-kept")));

        assertTrue(calls.isEmpty());
        assertEquals(List.of("The findings were not verified: the diff could not be read."),
                last().result().inputNotes());
    }

    @Test
    void aRedeliveryReEmitsWithoutPayingAgain() {
        answer = "{\"checks\": [{\"id\": 1, \"confirmed\": false}]}";
        VerifyFindings command = command(finding(Severity.MAJOR, "TEST-refuted"));

        worker.verify(command);
        worker.verify(command);

        assertEquals(1, calls.size(), "one paid call per commit");
        assertEquals(2, emitted.size());
        assertEquals(emitted.get(0), emitted.get(1));
        assertEquals(1, last().result().verifyDropped());
    }

    @Test
    void theVerdictsRideThrough() {
        dev.codespire.contract.review.FindingVerdict verdict = new dev.codespire.contract.review.FindingVerdict(
                "TEST-thread", "src/A.java", 2, dev.codespire.contract.review.FindingVerdict.Status.RESOLVED, "TEST-note");
        VerifyFindings command = new VerifyFindings(REVIEW_ID, REPO, 7, COMMIT, 1,
                new ReviewResult(List.of(finding(Severity.MAJOR, "TEST")), "TEST", null), List.of(verdict), null, null);

        worker.verify(command);

        assertEquals(List.of(verdict), last().verdicts());
    }

    /** A client that cannot be built (a credential that will not unpack) posts the findings unverified (H-1). */
    @Test
    void aClientThatCannotBeBuiltPostsTheFindingsUnverified() {
        worker.llm = new WorkerLlmProvider() {
            @Override
            public LlmClient forCommand(VerifyFindings command) {
                throw new IllegalStateException("TEST-unpack");
            }
        };

        worker.verify(command(finding(Severity.MAJOR, "TEST-kept")));

        assertEquals(List.of("TEST-kept"), messages(last().result()));
        assertEquals(List.of("The findings were not verified: the verify call failed."), last().result().inputNotes());
    }

    /** The run that sent the command rides back on the answer. */
    @Test
    void theAnswerCarriesTheRunThatAsked() {
        VerifyFindings command = new VerifyFindings(REVIEW_ID, REPO, 7, COMMIT, 3,
                new ReviewResult(List.of(finding(Severity.MAJOR, "TEST")), "TEST", null), List.of(), null, null);

        worker.verify(command);

        assertEquals(3, last().run());
    }

    /**
     * A Re-run clears the claims while run 1's command is still queued: run 1's late command fills only run 1's slot,
     * so run 2's command makes its own call and answers for run 2 (mole's finding on the claim key).
     */
    @Test
    void anEarlierRunsLateCommandDoesNotFillTheNextRunsSlot() {
        answer = "{\"checks\": [{\"id\": 1, \"confirmed\": false}]}";
        ReviewResult result = new ReviewResult(List.of(finding(Severity.MAJOR, "TEST")), "TEST", null);

        worker.verify(new VerifyFindings(REVIEW_ID, REPO, 7, COMMIT, 1, result, List.of(), null, null));
        worker.verify(new VerifyFindings(REVIEW_ID, REPO, 7, COMMIT, 2, result, List.of(), null, null));

        assertEquals(2, calls.size(), "run 2 pays for its own call");
        assertEquals(2, last().run(), "and its answer is run 2's");
    }

    /** The stored answer is encrypted at rest: findings may quote source (mole's finding on the replay payload). */
    @Test
    void theStoredAnswerIsEncrypted() {
        ReviewWorkerTest.InMemoryIdempotency store = new ReviewWorkerTest.InMemoryIdempotency();
        worker.idempotency = store;

        worker.verify(command(finding(Severity.MAJOR, "TEST-secret-quote")));

        String stored = store.postedFor(REVIEW_ID, COMMIT).get(VerifyWorker.verifyKey(1));
        assertTrue(stored != null && !stored.contains("TEST-secret-quote"), "never plain: " + stored);
    }

    /** The claim slot is never a posted inline comment, so a later PostComments does not recover it as one. */
    @Test
    void theClaimSlotIsNotAnInlineComment() {
        assertTrue(!InlineRecovery.isInline(VerifyWorker.verifyKey(1)));
        assertTrue(!InlineRecovery.isInline(VerifyWorker.verifyKey(12)));
    }
}
