package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.ReviewFailurePhase;

/** What the orchestrator is told about a PostComments that failed. */
final class PostFailure {

    private PostFailure() {
    }

    static ReviewFailed of(PostComments command, Throwable cause) {
        return cause instanceof ReviewPostRefused refused
                ? failed(command, cause, ReviewFailurePhase.POST_REFUSED)
                        .withPosting(command.runToken(), refused.retryAfterSeconds())
                : failed(command, cause, ReviewFailurePhase.POST_COMMENTS).withPosting(command.runToken(), null);
    }

    private static ReviewFailed failed(PostComments command, Throwable cause, String phase) {
        return new ReviewFailed(command.reviewId(), command.commit(), phase, cause.getMessage(),
                WorkerFailures.isRetryable(cause), 1, WorkerFailures.isCredentialRejected(cause));
    }
}
