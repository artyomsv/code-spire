package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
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
    private final boolean hasDeliveryPlan;
    private ReviewVerdict posting;
    private List<InlineComment> comments = List.of();
    private boolean refused;
    private boolean bodyOnly;

    record Rung(Submissions submissions, ReviewPart part) {}

    ReviewPostLadder(NativeReviewPost.Ports ports, PostComments command, Rung rung) {
        ReviewPart part = rung.part();
        this.sink = ports.sink();
        this.uncertain = ports.uncertain();
        this.command = command;
        this.submissions = rung.submissions();
        this.part = part;
        // Only the primary receipt owns the plan, including when this ladder posts a continuation.
        this.hasDeliveryPlan = ports.part().receipt.pages != null;
        posting = part.receipt.posting;
        refused = posting != command.verdict();
        bodyOnly = part.receipt.bodyOnly;
    }

    /** @return null when the forge has no native review */
    PostedReview post(List<InlineComment> fullComments) {
        comments = bodyOnly ? List.of() : fullComments;
        try {
            return climb();
        } catch (RuntimeException failure) {
            Throwable cause = WorkerFailures.unwrap(failure);
            if (!UncertainPost.mayBeSaved(cause)) {
                if (hasDeliveryPlan && UncertainPost.failedToConnect(cause)) {
                    part.receipt.writeRevision = null;
                    part.save();
                }
                if (!hasDeliveryPlan && cause instanceof dev.codespire.contract.scm.ScmApiException api
                        && api.isRateLimited()) throw new ReviewPostRefused(failure);
                throw failure;
            }
            // A failed lookup can advance the dispatch revision while acceptance is still unknown.
            if (hasDeliveryPlan) {
                part.receipt.awaitingConfirmation = true;
                part.save();
            }
            return uncertain.settle(failure, new UncertainPost.Search(command.reviewId(), comments, () ->
                    sink.findReview(command.repo(), command.prId(), command.commit(), submissions.submission(posting, comments))));
        }
    }

    private PostedReview climb() {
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
