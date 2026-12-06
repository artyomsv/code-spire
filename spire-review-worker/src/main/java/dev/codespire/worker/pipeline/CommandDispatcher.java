package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.AnswerFollowUp;
import dev.codespire.contract.command.ActionCommand.ConfirmFinding;
import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.GatherContext;
import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.command.ActionCommand.LabelChecksFailed;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.command.ActionCommand.NotifyArchived;
import dev.codespire.contract.command.ActionCommand.NotifyTurnCap;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.ActionCommand.PostHarnessReply;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReply;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.command.ActionCommand.RefuseFinding;
import dev.codespire.contract.command.ActionCommand.VerifyFindings;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.jboss.logging.Logger;
import org.jboss.logging.MDC;

/**
 * Routes cs.commands to workers. The aggregate-based stale-run guard lives in
 * the ORCHESTRATOR's sagas after the split (it owns the event store); the
 * worker keeps the PR-head re-check inside ReviewWorker for the expensive and
 * externally-visible steps (ADR-013).
 */
@ApplicationScoped
public class CommandDispatcher {

    private static final Logger LOG = Logger.getLogger(CommandDispatcher.class);

    @Inject
    DiffWorker diffWorker;

    @Inject
    ContextWorker contextWorker;

    @Inject
    ReviewWorker reviewWorker;

    @Inject
    VerifyWorker verifyWorker;

    /** Merges a review's separate agent answers (review agents, increment 2); no paid call, so it shares this lane. */
    @Inject
    MergeWorker mergeWorker;

    @Inject
    HarnessReviewWorker harnessReviewWorker;

    @Inject
    HarnessReplyWorker harnessReplyWorker;

    @Inject
    FollowUpWorker followUpWorker;

    @Inject
    ChecksFailedLabel checksFailedLabel;

    @Incoming("commands-in")
    // ordered (default): redelivered/interleaved same-review commands must not
    // race each other (finding H3). Cross-PR concurrency comes from topic
    // partitions (scale `partitions` on cs.commands), not from unordered
    // dispatch — a 60s LLM call head-of-line-blocks only its own partition.
    @Blocking
    public void on(ActionCommand command) {
        if (command == null) {
            return; // poison record already logged by the deserializer
        }
        // MDC (observability rule): the handler is @Blocking-synchronous, so
        // put/remove happen on the same worker thread.
        MDC.put("reviewId", command.reviewId());
        try {
            switch (command) {
                case FetchDiff c -> diffWorker.fetchDiff(c);
                case GatherContext c -> contextWorker.gatherContext(c);
                case GenerateReview c -> reviewWorker.generateReview(c);
                case VerifyFindings c -> verifyWorker.verify(c);
                case MergeFindings c -> mergeWorker.merge(c);
                case PostComments c -> reviewWorker.postComments(c);
                case PrepareHarnessReview c -> harnessReviewWorker.prepare(c);
                case FinishHarnessReview c -> harnessReviewWorker.finish(c);
                case PrepareHarnessReply c -> harnessReplyWorker.prepare(c);
                case PostHarnessReply c -> harnessReplyWorker.post(c);
                case AnswerFollowUp c -> followUpWorker.answer(c);
                case NotifyTurnCap c -> followUpWorker.notifyTurnCap(c);
                case NotifyArchived c -> followUpWorker.notifyArchived(c);
                case ConfirmFinding c -> followUpWorker.confirmFinding(c);
                case RefuseFinding c -> followUpWorker.refuseFinding(c);
                case LabelChecksFailed c -> checksFailedLabel.apply(c);
                default -> LOG.debugf("No worker for %s", command.getClass().getSimpleName());
            }
        } finally {
            MDC.remove("reviewId");
        }
    }
}
