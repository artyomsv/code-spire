package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.scm.github.GitHubApiException;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * A forge that may save a review without confirming its post (artyomsv/code-spire#727). Its looks answer as the GitHub
 * adapter: matched by the first line, with the threads of the comments that were asked for.
 */
final class UncertainForge extends ReviewWorkerTest.RecordingSink {

    /** The forge saves the review of a failing post although the caller gets the failure. */
    boolean savesOnFailure = true;
    /** Thrown by successive finds after a failed post, first in first out. */
    final Deque<RuntimeException> lookFailures = new ArrayDeque<>();
    /** How many finds after a failed post still see the saved review without its comments. */
    int looksWithoutComments;
    /** The comment list cannot be read: a find that asks for comments confirms the review and no more. */
    boolean commentsUnreadable;
    /** The post is answered, but the forge does not list the review's comments yet. */
    boolean confirmsWithoutComments;
    /** Thrown by every update of a review's body; null = never. */
    RuntimeException bodyFailure;
    /** The saved review holds each comment a find asks for: a worker sent more with it than this one would. */
    boolean holdsEveryAskedComment;
    /** Finds made after a failed post, or after one that was confirmed without its comments. */
    int looks;
    private ReviewSubmission saved;
    private boolean postFailed;

    UncertainForge() {
        nativeReviews = true;
    }

    @Override
    public Optional<PostedReview> findReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
        if (!postFailed) {
            return super.findReview(repo, prId, headCommit, review);
        }
        looks++;
        if (!lookFailures.isEmpty()) {
            throw lookFailures.pop();
        }
        if (saved == null || !saved.firstLine().equals(review.firstLine())) {
            return Optional.empty();
        }
        if (commentsUnreadable && !review.comments().isEmpty()) {
            throw threadsUnread(saved);
        }
        return Optional.of(savedReview(holdsEveryAskedComment ? review : saved, looks > looksWithoutComments));
    }

    @Override
    public Optional<PostedReview> postReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
        try {
            Optional<PostedReview> posted = super.postReview(repo, prId, headCommit, review);
            if (!confirmsWithoutComments) {
                return posted;
            }
            postFailed = true;
            saved = review;
            return Optional.of(savedReview(review, false));
        } catch (CommentSink.ReviewVerdictRefused | CommentSink.ReviewAnchorRejected refused) {
            throw refused;
        } catch (RuntimeException unconfirmed) {
            postFailed = true;
            saved = savesOnFailure ? review : null;
            throw unconfirmed;
        }
    }

    @Override
    public void updateReviewBody(RepoRef repo, long prId, String reviewRef, String bodyMd) {
        if (bodyFailure != null) {
            throw bodyFailure;
        }
        super.updateReviewBody(repo, prId, reviewRef, bodyMd);
    }

    /** What the adapter throws for a review it knows and whose comment list answers 503. */
    static CommentSink.ReviewThreadsUnread threadsUnread(ReviewSubmission review) {
        return new CommentSink.ReviewThreadsUnread(savedReview(review, false), new GitHubApiException(503, "GET", "/comments"));
    }

    private static PostedReview savedReview(ReviewSubmission review, boolean withThreads) {
        Map<String, String> threads = new HashMap<>();
        if (withThreads) {
            review.comments().forEach(c -> threads.put(c.anchor().anchorKey(), "saved-" + c.anchor().anchorKey()));
        }
        return new PostedReview("rv-saved", review.verdict(), threads, "https://forge.example.test/TEST/rv-saved");
    }
}
