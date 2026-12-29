package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.worker.adapters.LlmTimeoutBudget;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;

/**
 * The posting ladder of one review (spec §5.1 step 2): the full review; on a refusal once more as COMMENT
 * with the verdict in words (D6); on a rejected anchor once more with the body only (D7). At most three
 * posts. One instance posts one review: it keeps the rung it is on.
 */
final class ReviewPostLadder {

    /** Builds the submission for a rung: the verdict to post and the comments it carries. */
    interface Submissions {
        ReviewSubmission submission(ReviewVerdict posting, List<InlineComment> comments);
    }

    private static final Logger LOG = Logger.getLogger(ReviewPostLadder.class);
    private static final int MAX_POST_ATTEMPTS = LlmTimeoutBudget.REVIEW_POSTS_PER_COMMAND;

    private final CommentSink sink;
    private final UncertainPost uncertain;
    private final PostComments command;
    private final Submissions submissions;
    private final ReviewPart part;
    private ReviewVerdict posting;
    private List<InlineComment> comments = List.of();
    private boolean refused;
    private boolean bodyOnly;

    ReviewPostLadder(NativeReviewPost.Ports ports, PostComments command, Submissions submissions, ReviewPart part) {
        this.sink = ports.sink();
        this.uncertain = ports.uncertain();
        this.command = command;
        this.submissions = submissions;
        this.part = part;
        posting = part.receipt.posting;
        refused = posting != command.verdict();
        bodyOnly = part.receipt.bodyOnly;
    }

<<<<<<< HEAD
    /** @return null when the forge has no native review */
    PostedReview post(List<InlineComment> fullComments) {
        comments = bodyOnly ? List.of() : fullComments;
=======
    /**
     * Posts, and looks for the review at once when the forge may have saved it without confirming it: a later try would
     * find it, but there may be no try left (artyomsv/code-spire#727). It looks for what it sent last, so a body-only
     * review is found without reading comments it never had. A confirmed review whose comments are not all listed yet is
     * looked at again in the same way.
     *
     * @param full the form of a review with these comments
     * @return null when the forge has no native review
     */
    NativeReviewPost.Posted post(List<InlineComment> fullComments, ReviewForm.Form full) {
        if (!fullComments.isEmpty()) {
            form.posting(full);
        }
>>>>>>> spire-base-c1a80ae60ffc0b2390cdb4f902d991439547f93e
        try {
            return climb();
        } catch (RuntimeException failure) {
<<<<<<< HEAD
            if (!UncertainPost.mayBeSaved(WorkerFailures.unwrap(failure))) throw failure;
            return uncertain.settle(failure, new UncertainPost.Search(command.reviewId(), comments, () ->
=======
            if (!UncertainPost.mayBeSaved(WorkerFailures.unwrap(failure))) {
                throw isRateLimited(failure) ? new ReviewPostRefused(failure) : failure;
            }
            PostedReview found = uncertain.settle(failure, new UncertainPost.Search(command.reviewId(), comments, () ->
>>>>>>> spire-base-c1a80ae60ffc0b2390cdb4f902d991439547f93e
                    sink.findReview(command.repo(), command.prId(), command.commit(), submissions.submission(posting, comments))));
        }
    }

<<<<<<< HEAD
    private PostedReview climb() {
=======
    private static boolean isRateLimited(RuntimeException failure) {
        return WorkerFailures.unwrap(failure) instanceof ScmApiException refusal && refusal.isRateLimited();
    }

    private NativeReviewPost.Posted climb(List<InlineComment> fullComments) {
        comments = fullComments;
>>>>>>> spire-base-c1a80ae60ffc0b2390cdb4f902d991439547f93e
        for (int attempt = 1; attempt <= MAX_POST_ATTEMPTS; attempt++) {
            try {
                Optional<PostedReview> posted = sink.postReview(command.repo(), command.prId(), command.commit(),
                        submissions.submission(posting, comments));
                posted.ifPresent(review -> UncertainPost.requireThreads(review, comments));
                return posted.orElse(null);
            } catch (CommentSink.ReviewVerdictRefused e) {
                stepDownToComment(e);
            } catch (CommentSink.ReviewAnchorRejected e) {
                stepDownToBodyOnly(e);
            }
            part.receipt.posting = posting;
            part.receipt.bodyOnly = bodyOnly;
            part.save();
        }
        throw new IllegalStateException("review post attempts exhausted for " + command.reviewId());
    }

    private void stepDownToComment(CommentSink.ReviewVerdictRefused refusal) {
        if (refused) {
            throw refusal;
        }
        LOG.infof("review %s: the forge refused %s — posting as COMMENT with the verdict in words",
                command.reviewId(), posting);
        refused = true;
        posting = ReviewVerdict.COMMENT;
    }

    private void stepDownToBodyOnly(CommentSink.ReviewAnchorRejected rejection) {
        if (bodyOnly) {
            throw rejection;
        }
        LOG.infof("review %s: the forge rejected an anchor — posting the body, then the findings one by one",
                command.reviewId());
        bodyOnly = true;
        comments = List.of();
    }
}
