package dev.codespire.contract.port;

import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.CommentRef;
import dev.codespire.contract.scm.InlineAnchor;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.contract.scm.VerdictLabel;

import java.time.Duration;
import java.util.Optional;

/**
 * SCM write adapter (CONTRACT §7). Thread-reply and PR-author are FIRST-CLASS
 * (unimplemented in PR-Agent's Bitbucket providers — a founding gap).
 *
 * <p>Every reference here is opaque: a ThreadRef is a comment id on some APIs and a discussion id on
 * others, and the head commit is all the anchoring detail the caller supplies. What those values mean
 * — and anything further an API needs — stays inside the adapter. See SCM-MAPPING.md.
 */
public interface CommentSink {

<<<<<<< HEAD
    record ReviewLimits(int inlineGroups, int bodyBytes, java.time.Duration spacing) {}

    default Optional<ReviewLimits> reviewLimits() {
        return Optional.empty();
    }
=======
    /**
     * How long an adapter may wait for the answer to {@link #postReview}, longer than for a read: a forge can save every
     * inline comment before it answers, and a review with 56 of them outlasted a read's 10 seconds
     * (artyomsv/code-spire#727). The review worker's ack budget counts it once for each post a command may make.
     */
    Duration REVIEW_POST_TIMEOUT = Duration.ofSeconds(60);

    /**
     * How long an adapter may take for all page reads of one {@link #findReview}, of the threads of a review it just
     * posted, or of one {@link #dismissOwnChangesRequested}. A read past it fails; it never answers "no review".
     */
    Duration REVIEW_READ_TIMEOUT = Duration.ofSeconds(60);
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa

    ScmType type();

    CommentRef postSummary(RepoRef repo, long prId, String bodyMd);

    /**
     * Post an inline finding against {@code headCommit}. An API needing more than the head to place
     * a comment (a base/start SHA pair) resolves that itself — the caller supplies the one commit it
     * actually knows.
     */
    CommentRef postInline(RepoRef repo, long prId, String headCommit, InlineAnchor anchor, String bodyMd);

    CommentRef replyInThread(RepoRef repo, long prId, ThreadRef thread, String bodyMd);

    Author getPullRequestAuthor(RepoRef repo, long prId);

    /**
     * How this forge writes an @-mention of {@code author} in a comment, so the person a reply answers is notified.
     * Each forge has its own syntax (a login on GitHub and GitLab, a braced account id on Bitbucket Cloud), so only the
     * adapter knows it; the model never writes a mention, since a hand-written one fails to link or notifies the wrong
     * account. Empty when the forge has no syntax or the author lacks the identity it needs.
     */
    default Optional<String> mention(Author author) {
        return Optional.empty();
    }

    /** Outcome of a resolve attempt — ALREADY_RESOLVED means a human beat us to it. */
    enum ThreadResolution { RESOLVED_NOW, ALREADY_RESOLVED, UNSUPPORTED }

    /**
     * Resolve a review thread. Every current SCM adapter implements this; the default exists
     * for stubs and for any future provider whose API cannot resolve a thread, degrading the
     * caller to reply-only instead of failing the review. An adapter must also return
     * UNSUPPORTED when it matched no resolvable thread — reporting a resolve that did not
     * happen silently skips both the resolve and the reply.
     */
    default ThreadResolution resolveThread(RepoRef repo, long prId, ThreadRef thread) {
        return ThreadResolution.UNSUPPORTED;
    }

    /**
     * Rewrite a thread's opening comment in place (the summary update on a re-review).
     *
     * <p>Takes the THREAD, not a comment id, so the caller never has to know how the two relate on
     * a given API — the adapter resolves which comment carries the body. That keeps one opaque ref
     * flowing end to end: the same value identifies where replies land and what gets rewritten, and
     * nothing outside the adapter interprets it.
     */
    default CommentRef updateComment(RepoRef repo, long prId, ThreadRef thread, String bodyMd) {
        throw new UnsupportedOperationException(type() + " cannot update comments");
    }

    /**
     * The review this bot already posted for {@code headCommit} whose first line equals
     * {@code review.firstLine()}, if any — the recovery read before a post (ADR-047 §5.1 step 3).
     * Its {@code inlineThreads} are read back for {@code review.comments()}.
     *
     * @throws ReviewThreadsUnread when the review is there but its comments could not be read
     */
    default Optional<PostedReview> findReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
        return Optional.empty();
    }

    /** Recovery of a separately submitted fallback comment by its exact first line and anchor. */
    default Optional<String> findInline(RepoRef repo, long prId, String headCommit, InlineAnchor anchor, String marker) {
        throw new LookupIncomplete();
    }

    /** Absence could not be established. A retry must read again before writing. */
    final class LookupIncomplete extends RuntimeException {
    }

    /**
     * Posts one forge-native review. The default is "this forge has none": the caller then uses
     * {@link #postSummary} and {@link #postInline} as before.
     *
     * @throws ReviewVerdictRefused when the forge refuses the verdict on this pull request (D6)
     * @throws ReviewAnchorRejected when the forge rejects the review because of an inline anchor (D7)
     * @throws ReviewThreadsUnread  when the review was posted but its comments could not be read back
     */
    default Optional<PostedReview> postReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
        return Optional.empty();
    }

    /** Rewrites a posted review's body. Only a forge that returned a {@link PostedReview} supports it. */
    default void updateReviewBody(RepoRef repo, long prId, String reviewRef, String bodyMd) {
        throw new UnsupportedOperationException(type() + " cannot update a review body");
    }

    /**
     * Dismisses this bot's own standing "changes requested" review, if one stands (D11), and answers
     * its ref. Idempotent: a repeat finds no standing hold and answers empty.
     */
    default Optional<String> dismissOwnChangesRequested(RepoRef repo, long prId, String message) {
        return Optional.empty();
    }

    /** What {@link #setVerdictLabel} did. */
    enum LabelOutcome { APPLIED, ALREADY_SET, UNSUPPORTED }

    /**
     * Leaves {@code label} as the pull request's only label of its family (verdict labels, V120): every
     * other such label is removed, unrelated labels stay, and the label is created in the repository when it does not
     * exist yet. Idempotent: a repeat finds the label alone and answers {@link LabelOutcome#ALREADY_SET}. The default
     * is "this forge has no labels here"; the caller then sets nothing.
     */
    default LabelOutcome setVerdictLabel(RepoRef repo, long prId, VerdictLabel label) {
        return LabelOutcome.UNSUPPORTED;
    }

    /** The forge refused the asked verdict on this pull request (GitHub: one's own pull request). */
    class ReviewVerdictRefused extends RuntimeException {
        public ReviewVerdictRefused(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The forge holds {@link #review()}, but the threads of its comments could not all be read. */
    class ReviewThreadsUnread extends RuntimeException {
        private final transient PostedReview review;

        public ReviewThreadsUnread(PostedReview review, Throwable cause) {
            super("review " + review.reviewRef() + " is on the forge, but its comments could not all be read", cause);
            this.review = review;
        }

        /** The review as the forge confirmed it, with the threads that are known. */
        public PostedReview review() {
            return review;
        }
    }

    /** The forge rejected the whole review because of an inline comment's anchor. */
    class ReviewAnchorRejected extends RuntimeException {
        public ReviewAnchorRejected(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
