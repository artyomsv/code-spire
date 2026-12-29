package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink.ReviewThreadsUnread;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ScmApiException;

import java.util.Optional;

<<<<<<< HEAD
/** Reconcile the exact submission before writing. A partial receipt never authorizes another POST. */
record EarlierReview(NativeReviewPost.Ports ports, PostComments command, ReviewSubmission submission) {
    Optional<PostedReview> find(PostedReview accepted) {
=======
/** The review an earlier attempt of this run left, from the forge or from the mark that attempt kept (ADR-047). */
final class EarlierReview {

    private static final Logger LOG = Logger.getLogger(EarlierReview.class);

    private final CommentSink sink;
    private final UncertainPost uncertain;
    private final ReviewForm form;
    private final PostComments command;
    private final ReviewSubmission submission;
    private final List<InlineComment> comments;
    private final List<InlineComment> first;

    /**
     * @param submission everything this run posts: the review is matched on its first line, its threads on its comments
     * @param first      those of the comments that go with the review
     */
    EarlierReview(NativeReviewPost.Ports ports, PostComments command, ReviewSubmission submission, List<InlineComment> first) {
        this.sink = ports.sink();
        this.uncertain = ports.uncertain();
        this.form = new ReviewForm(ports.idempotency(), command);
        this.command = command;
        this.submission = submission;
        this.comments = submission.comments();
        this.first = first;
    }

    /** Before a post. A forge that cannot be read fails the try: read as "no review", it would post a second one. */
    Optional<Posted> find() {
>>>>>>> spire-base-c1a80ae60ffc0b2390cdb4f902d991439547f93e
        try {
<<<<<<< HEAD
            Optional<PostedReview> found = look();
            if (found.isPresent()) {
                UncertainPost.requireThreads(found.orElseThrow(), submission.comments());
            } else if (accepted != null) {
                UncertainPost.requireThreads(accepted, submission.comments());
=======
            return search();
        } catch (RuntimeException unread) {
            throw UncertainPost.quoteless("The forge could not be read to look for an earlier post of the review", unread);
        }
    }

    /**
     * After the mark: the forge's copy when a look finds it, else what the mark kept ({@link ReviewMark}). The mark proves
     * the review, so a forge that does not list it is looked at again for its threads, like one that cannot be read.
     */
    Posted marked(String postedRef) {
        PostedReview held = ReviewMark.parse(postedRef);
        try {
            return search().orElseGet(() -> fromMark(held, null));
        } catch (RuntimeException unread) {
            LOG.infof("review %s: the forge could not be read (%s), so the review %s is kept from its mark",
                    command.reviewId(), UncertainPost.reason(unread), held.reviewRef());
            return fromMark(held, unread);
        }
    }

    /** @param unread why the forge could not be read; null when it was read and does not list the review */
    private Posted fromMark(PostedReview held, RuntimeException unread) {
        if (!sent().isEmpty()) {
            return new Posted(settle(new ReviewThreadsUnread(held, unread)), false);
        }
        if (unread == null) {
            return new Posted(held, form.owesComments(held, comments));
        }
        // With no known form and no read, nothing says that the comments are missing: they are not posted again.
        return new Posted(held, !comments.isEmpty() && form.is(ReviewForm.Form.BODY_ONLY));
    }

    /** A review that is there without all its threads is settled, not posted again. */
    private Optional<Posted> search() {
        Optional<PostedReview> found;
        try {
            found = look();
            if (found.isPresent()) {
                UncertainPost.requireThreads(found.orElseThrow(), sent());
>>>>>>> spire-base-c1a80ae60ffc0b2390cdb4f902d991439547f93e
            }
            return found;
        } catch (RuntimeException unread) {
            // Keep the provider deadline on a refused lookup. The worker reports only its status.
            if (WorkerFailures.unwrap(unread) instanceof ScmApiException api && api.isRateLimited()) throw unread;
            if (!(unread instanceof ReviewThreadsUnread)) {
                if (accepted == null) {
                    throw UncertainPost.quoteless("The forge could not be read to look for an earlier post of the review", unread);
                }
                unread = new ReviewThreadsUnread(accepted, unread);
            }
            return Optional.of(ports.uncertain().settle(unread,
                    new UncertainPost.Search(command.reviewId(), submission.comments(), this::look)));
        }
<<<<<<< HEAD
=======
        return found.map(review -> new Posted(review, form.owesComments(review, comments)));
    }

    private PostedReview settle(ReviewThreadsUnread unread) {
        List<InlineComment> expected = sent().isEmpty() ? comments : sent();
        return uncertain.settle(unread, new UncertainPost.Search(command.reviewId(), expected, this::look));
    }

    private List<InlineComment> sent() {
        return form.sent(new ReviewForm.Comments(comments, first));
>>>>>>> spire-base-c1a80ae60ffc0b2390cdb4f902d991439547f93e
    }

    private Optional<PostedReview> look() {
        return ports.sink().findReview(command.repo(), command.prId(), command.commit(), submission);
    }
}
