package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink.ReviewThreadsUnread;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.contract.scm.ScmApiException;

import java.util.Optional;

/** Reconcile the exact submission before writing. A partial receipt never authorizes another POST. */
record EarlierReview(NativeReviewPost.Ports ports, PostComments command, ReviewSubmission submission) {
    Optional<PostedReview> find(PostedReview accepted) {
        try {
            Optional<PostedReview> found = look();
            if (found.isPresent()) {
                UncertainPost.requireThreads(found.orElseThrow(), submission.comments());
            } else if (accepted != null) {
                UncertainPost.requireThreads(accepted, submission.comments());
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
    }

    private Optional<PostedReview> look() {
        return ports.sink().findReview(command.repo(), command.prId(), command.commit(), submission);
    }
}
