package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.RepositoryPermission;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.scm.ThreadResolvedBy;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round-aware re-review, slice 3: on the API path a thread a person with push access resolved is declined in code,
 * left out of the reconcile prompt, and gets no reply.
 */
class ReviewWorkerDeclinesTest extends ReviewWorkerInputLimitFixture {

    private static final String BOT = "TEST-bot";
    private static final PriorFinding LEAK = new PriorFinding("src/Demo.java", 5, Severity.MAJOR, "TEST leak", "t-1");
    private static final PriorFinding NAMING =
            new PriorFinding("src/Demo.java", 9, Severity.MINOR, "TEST naming", "t-2");

    private final Map<String, ThreadResolvedBy> resolved = new HashMap<>();

    /** The recording sink, also saying who resolved which thread. */
    private final class ResolvingSink extends ReviewWorkerTest.RecordingSink {
        @Override
        public Map<String, ThreadResolvedBy> resolvedThreads(RepoRef repo, long prId) {
            return Map.copyOf(resolved);
        }

        /** As GitHub answers: a thread a person already resolved is not resolved again. */
        @Override
        public CommentSink.ThreadResolution resolveThread(RepoRef repo, long prId, ThreadRef thread) {
            return resolved.containsKey(thread.value()) ? CommentSink.ThreadResolution.ALREADY_RESOLVED
                    : super.resolveThread(repo, prId, thread);
        }
    }

    @BeforeEach
    void aForgeThatSaysWhoResolved() {
        sink = new ResolvingSink();
        HeadDiffs diffs = new HeadDiffs();
        worker.scm = new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(diffs, sink, (repository, id) ->
                        new RepositoryPermission(RepositoryPermission.State.CAN_PUSH, "TEST"), BOT);
            }
        };
    }

    private static PriorRun prior(PriorFinding... findings) {
        return new PriorRun("aaa111", "sum-1", List.of(findings));
    }

    @Test
    void aResolvedThreadIsDeclinedAndNotSentToTheModel() {
        resolved.put("t-1", new ThreadResolvedBy("TEST-dev", "dev"));

        worker.generateReview(followUp(prior(LEAK, NAMING)));

        Prompt reconcile = llmCalls.stream().filter(p -> p.user().contains("Prior findings")).findFirst().orElseThrow();
        assertFalse(reconcile.user().contains("TEST leak"), reconcile.user());
        assertTrue(reconcile.user().contains("TEST naming"), reconcile.user());
        ReviewGenerated generated = lastReviewGenerated();
        FindingVerdict declined = generated.verdicts().stream().filter(v -> "t-1".equals(v.threadRef()))
                .findFirst().orElseThrow();
        assertEquals(FindingVerdict.Status.ACKNOWLEDGED, declined.status());
        assertEquals(new Decline(Decline.Source.THREAD_RESOLVED, "TEST-dev", "dev"), declined.decline());
    }

    @Test
    void allResolvedMakesNoReconcileCall() {
        resolved.put("t-1", new ThreadResolvedBy("TEST-dev", "dev"));

        worker.generateReview(followUp(prior(LEAK)));

        assertTrue(llmCalls.stream().noneMatch(p -> p.user().contains("Prior findings")), "no reconcile call");
        assertEquals(1, lastReviewGenerated().verdicts().size());
    }

    @Test
    void aResolvedThreadGetsNoReply() {
        resolved.put("t-1", new ThreadResolvedBy("TEST-dev", "dev"));
        worker.generateReview(followUp(prior(LEAK)));
        ReviewGenerated generated = lastReviewGenerated();

        worker.postComments(new ActionCommand.PostComments(REVIEW_ID, REPO, 9, COMMIT, generated.result(), null,
                generated.verdicts(), "sum-1"));

        assertFalse(((ReviewWorkerTest.RecordingSink) sink).repliedThreads.contains("t-1"),
                "a person closed the thread; the bot says nothing in it");
    }
}
