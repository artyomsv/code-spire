package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.llm.DiffBudget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** From round 2 the API review call reads the change since the last reviewed head (round-aware re-review, slice 2). */
class ReviewWorkerDeltaTest extends ReviewWorkerInputLimitFixture {

    private static final String PRIOR = "aaa1111111111111111111111111111111111111";
    private static final PriorRun COMPLETE = new PriorRun(PRIOR, null, List.of()).withComplete(true);

    private final List<Prompt> prompts = new ArrayList<>();

    @BeforeEach
    void captureThePrompt() {
        ancestry = java.util.Optional.of(true);
        baseSeenAt(PRIOR);
        worker.llm = llm(new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
                prompts.add(prompt);
                return CompletableFuture.completedFuture(
                        new Completion("{\"summary\":\"TEST\",\"findings\":[]}", ModelUsage.of("m", 1, 1)));
            }
        }, DiffBudget.Limits.UNKNOWN);
        diffText = """
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,2 @@
                 TEST a0
                +TEST a1 changed since the prior head
                diff --git a/src/B.java b/src/B.java
                --- a/src/B.java
                +++ b/src/B.java
                @@ -1,1 +1,2 @@
                 TEST b0
                +TEST b1 reviewed in round 1
                """;
        compareDiff = """
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,2 @@
                 TEST a0
                +TEST a1 changed since the prior head
                """;
    }

    private Prompt onlyPrompt() {
        assertTrue(prompts.size() == 1, "one review call, got " + prompts.size());
        return prompts.getFirst();
    }

    @Test
    void roundTwoReadsOnlyTheChangeSinceThePriorHead() {
        worker.generateReview(followUp(COMPLETE).withReviewRound(new ReviewRound(2, 3, ReviewRound.NO_LIMIT)));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST a1 changed since the prior head"), prompt.user());
        assertFalse(prompt.user().contains("TEST b1 reviewed in round 1"), prompt.user());
        assertTrue(prompt.system().contains("reviewed before, at commit " + PRIOR + "."), prompt.system());
        assertFalse(prompt.system().contains(RoundPrompts.SEVERITY), prompt.system());
    }

    /** Review of PR #536: the emitted result names the head the round read from, so the round line can say it. */
    @Test
    void theEmittedReviewNamesTheHeadItReadTheDeltaFrom() {
        worker.generateReview(followUp(COMPLETE).withReviewRound(new ReviewRound(2, 3, ReviewRound.NO_LIMIT)));

        assertEquals(PRIOR, lastReviewGenerated().result().deltaFrom());
    }

    @Test
    void aFullReadNamesNoHead() {
        worker.generateReview(followUp(COMPLETE));

        assertNull(lastReviewGenerated().result().deltaFrom());
    }

    @Test
    void roundThreeAddsTheSeveritySentence() {
        worker.generateReview(followUp(COMPLETE).withReviewRound(new ReviewRound(3, 3, ReviewRound.NO_LIMIT)));

        assertTrue(onlyPrompt().system().endsWith(RoundPrompts.SEVERITY), onlyPrompt().system());
    }

    @Test
    void noRoundReadsTheWholeChangeAsToday() {
        worker.generateReview(followUp(COMPLETE));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST b1 reviewed in round 1"), prompt.user());
        assertFalse(prompt.system().contains("reviewed before"), prompt.system());
    }

    /**
     * A force push: the forge says the prior head is not an ancestor, and the round reads only what changed between the
     * pull request as it was reviewed and the pull request now (force-push design §3).
     */
    @Test
    void aForcePushReadsOnlyWhatChangedInThePullRequest() {
        ancestry = java.util.Optional.of(false);
        compareDiff = diffText.replace("+TEST a1 changed since the prior head", "+TEST a1 as reviewed in round 1");

        worker.generateReview(followUp(COMPLETE).withReviewRound(new ReviewRound(2, 3, ReviewRound.NO_LIMIT)));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST a1 changed since the prior head"), prompt.user());
        assertFalse(prompt.user().contains("TEST b1 reviewed in round 1"), prompt.user());
        assertTrue(prompt.system().contains("reviewed before, at commit " + PRIOR + "."), prompt.system());
    }

    /** Final review of slice 2: a forge that cannot confirm the ancestry (Bitbucket) never gets the delta paragraph. */
    @Test
    void anUnconfirmedAncestryReadsTheWholeChange() {
        ancestry = java.util.Optional.empty();

        worker.generateReview(followUp(COMPLETE).withReviewRound(new ReviewRound(2, 3, ReviewRound.NO_LIMIT)));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST b1 reviewed in round 1"), prompt.user());
        assertFalse(prompt.system().contains("reviewed before"), prompt.system());
    }

    /** Review of PR #535: with no target head kept for the prior head, a moved-back base cannot be ruled out. */
    @Test
    void noKeptTargetHeadReadsTheWholeChange() {
        idempotency.slots.clear();

        worker.generateReview(followUp(COMPLETE).withReviewRound(new ReviewRound(2, 3, ReviewRound.NO_LIMIT)));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST b1 reviewed in round 1"), prompt.user());
        assertFalse(prompt.system().contains("reviewed before"), prompt.system());
    }

    @Test
    void aPriorReviewNotKnownCompleteReadsTheWholeChange() {
        worker.generateReview(followUp(new PriorRun(PRIOR, null, List.of())).withReviewRound(new ReviewRound(2, 3, ReviewRound.NO_LIMIT)));

        Prompt prompt = onlyPrompt();
        assertTrue(prompt.user().contains("TEST b1 reviewed in round 1"), prompt.user());
        assertFalse(prompt.system().contains("reviewed before"), prompt.system());
    }
}
