package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;

import java.util.List;

/**
 * Whether this run's review was sent with its inline comments or as a body only (D7), kept in a claim slot before each
 * post. A review found without comments does not tell which it was: the forge may show the comments later than the
 * review, and posting the findings one by one then doubles them (artyomsv/code-spire#727).
 */
final class ReviewForm {

    static final String KEY = "REVIEW_FORM";

    /** {@code WITH_FIRST_COMMENTS}: the others follow one by one ({@link CommentLimit}). */
    enum Form { WITH_COMMENTS, WITH_FIRST_COMMENTS, BODY_ONLY }

    private final CommentIdempotencyStore idempotency;
    private final PostComments command;

    ReviewForm(CommentIdempotencyStore idempotency, PostComments command) {
        this.idempotency = idempotency;
        this.command = command;
    }

    /** Kept before the post, so that also a post whose answer is lost is known by its form. The last one counts. */
    void posting(Form form) {
        idempotency.claim(command.reviewId(), ClaimSpace.of(command), KEY); // the mark updates a row, so there must be one
        idempotency.markPosted(command.reviewId(), ClaimSpace.of(command), KEY, form.name());
    }

    /**
     * Whether the findings of {@code held}, a review an earlier attempt left, still have to go one by one. A review of a
     * worker from before this slot has no form: then the missing comments are the only sign.
     */
    boolean owesComments(PostedReview held, List<InlineComment> comments) {
        if (comments.isEmpty() || !held.inlineThreads().isEmpty()) {
            return false;
        }
        return !is(Form.WITH_COMMENTS) && !is(Form.WITH_FIRST_COMMENTS);
    }

    /**
     * Whether a finding without a thread may be nowhere on the forge: it is not known that its comment was sent.
     *
     * @param isRestMissing a comment that was to follow the review has no thread
     */
    boolean mayBeNowhere(boolean isRestMissing) {
        return is(Form.WITH_FIRST_COMMENTS) ? isRestMissing : !is(Form.WITH_COMMENTS);
    }

    /** The comments the review was sent with, as far as it is known. */
    List<InlineComment> sent(Comments comments) {
        if (is(Form.WITH_COMMENTS)) {
            return comments.all();
        }
        return is(Form.WITH_FIRST_COMMENTS) ? comments.first() : List.of();
    }

    /** The comments a run still has to post, and those of them that go with its review. */
    record Comments(List<InlineComment> all, List<InlineComment> first) {
    }

    /** Whether the review was sent in this form; false for both forms when none was kept. */
    boolean is(Form form) {
        return form.name().equals(idempotency.payload(command.reviewId(), ClaimSpace.of(command), KEY));
    }
}
