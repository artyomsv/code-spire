package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.AuthorReplied;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.readmodel.EventLine;

/**
 * The durable line of a reply refused before any answer was started (a cap, no key that can pay, a harness that
 * would not prepare). It is
 * filed under the conversation root with the refused reply's comment id. The reply itself is not stored, since no
 * command was sent, so on the dashboard this line ends no waiting reply; it only says why no answer came.
 */
final class ReplyRefusals {

    private ReplyRefusals() {
    }

    static EventLine line(AuthorReplied reply, ThreadRef thread, String detail) {
        return new EventLine(reply.reviewId(), "integration", "FollowUpRefused", detail, thread.value(),
                reply.commentId());
    }
}
