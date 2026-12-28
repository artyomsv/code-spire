package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.port.CommentSink.ReviewThreadsUnread;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ReviewSubmission.InlineComment;
import dev.codespire.worker.pipeline.NativeReviewPost.Posted;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;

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
        try {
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
            }
        } catch (ReviewThreadsUnread unread) {
            found = Optional.of(settle(unread));
        }
        return found.map(review -> new Posted(review, form.owesComments(review, comments)));
    }

    private PostedReview settle(ReviewThreadsUnread unread) {
        List<InlineComment> expected = sent().isEmpty() ? comments : sent();
        return uncertain.settle(unread, new UncertainPost.Search(command.reviewId(), expected, this::look));
    }

    private List<InlineComment> sent() {
        return form.sent(new ReviewForm.Comments(comments, first));
    }

    private Optional<PostedReview> look() {
        return sink.findReview(command.repo(), command.prId(), command.commit(), submission);
    }
}
