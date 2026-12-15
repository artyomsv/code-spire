package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * A due retry (C8): a run whose post is held sends that post again with the credential packed now; any other run starts
 * from the diff. A harness review's round never starts a second run, so a post failure retried from the diff waited for
 * ever (stukans/monorepo PR 2036, 2026-12-15).
 */
class ReviewRetrySchedulerTest {

    private static final RepoRef REPO = new RepoRef("TEST-ws", "TEST-repo");
    private static final String REVIEW_ID = ReviewIds.reviewId(REPO, 7L);
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final String RUN_TOKEN = "TEST-run";

    private final List<ActionCommand> emitted = new ArrayList<>();
    private final List<String> asked = new ArrayList<>();

    @Test
    void aHeldPostOfThisRunIsSentAgainWithTheCredentialOfNow() {
        ActionCommand.PostComments held = post().withScmCredential(null);

        scheduler(Optional.of(held)).dispatchDueRetries();

        ActionCommand.PostComments sent = assertInstanceOf(ActionCommand.PostComments.class, emitted.getFirst());
        assertEquals(1, emitted.size(), "the post alone: no FetchDiff starts the review again");
        assertEquals(held.withScmCredential("TEST-packed"), sent);
        assertEquals(List.of(REVIEW_ID + "|" + COMMIT + "|" + RUN_TOKEN), asked,
                "the held post is looked up for the review's current commit and run");
    }

    @Test
    void withNoHeldPostTheRetryStartsFromTheDiff() {
        scheduler(Optional.empty()).dispatchDueRetries();

        ActionCommand.FetchDiff fetch = assertInstanceOf(ActionCommand.FetchDiff.class, emitted.getFirst());
        assertEquals(1, emitted.size());
        assertEquals(COMMIT, fetch.commit());
    }

    private static ActionCommand.PostComments post() {
        return new ActionCommand.PostComments(REVIEW_ID, REPO, 7L, COMMIT,
                new ReviewResult(List.of(), "TEST-summary", ModelUsage.of("TEST-model", 1, 1)), "TEST-old")
                .withRunToken(RUN_TOKEN);
    }

    private ReviewRetryScheduler scheduler(Optional<ActionCommand.PostComments> held) {
        ReviewRetryScheduler scheduler = new ReviewRetryScheduler();
        scheduler.projection = new ReviewProjection() {
            @Override
            public List<String> claimDueRetries(Instant now) {
                return List.of(REVIEW_ID);
            }

            @Override
            public Optional<String> commitOf(String reviewId) {
                return Optional.of(COMMIT);
            }

            @Override
            public Optional<String> runTokenOf(String reviewId) {
                return Optional.of(RUN_TOKEN);
            }

            @Override
            public void rescheduleRetry(String reviewId, Instant dueAt) {
                throw new AssertionError("the dispatch failed: " + reviewId);
            }
        };
        scheduler.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("TEST-packed");
            }
        };
        scheduler.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                emitted.add(command);
            }
        };
        scheduler.targets = new FixTargets() {
            @Override
            public boolean isUntrustedReview(String reviewId) {
                return false;
            }
        };
        scheduler.posts = new PostPendingStore() {
            @Override
            public Optional<ActionCommand.PostComments> heldFor(String reviewId, String commit, String runToken) {
                asked.add(reviewId + "|" + commit + "|" + runToken);
                return held;
            }
        };
        return scheduler;
    }
}
