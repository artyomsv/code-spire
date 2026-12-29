package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.event.IntegrationEvent.FindingsMerged;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.worker.adapters.WorkerScmClients;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Merges a review's separate agent answers into one result (review agents, increment 2, spec §5), on cs.commands. It
 * reads each answered entry's stored answer under its claim, merges and de-duplicates them ({@link FindingMerge}), adds
 * what the lead's reconcile cut, then applies the 7a scenario rule, the anchor-collision drop and the scope bound once
 * on the merged list, as the review call does on its own answer. It makes no paid call and takes no claim, so a
 * {@code MergeFindings} sent again recomputes the same result. An answer that cannot be read is a failed agent; when
 * none can, the event says nothing finished and the orchestrator fails the review. A harness review's merge (review
 * agents, increment 3) reads its runs' answers under the harness keys, stored in the same format.
 */
@ApplicationScoped
public class MergeWorker {

    private static final Logger LOG = Logger.getLogger(MergeWorker.class);
    static final String RECONCILE_UNREADABLE = "the lead's stored reconcile could not be read";

    @Inject
    CommentIdempotencyStore idempotency;

    /** Reads an agent's stored answer with the agent lane's own key and AAD. */
    @Inject
    AgentReviewWorker agentReviews;

    @Inject
    WorkerScmClients scm;

    @Inject
    ResultsEmitter results;

    @Inject
    ObjectMapper mapper;

    /** The stored answers that were read, and the agents that did not finish. */
    private record Read(List<FindingMerge.AgentAnswer> answers, List<String> answered, List<FailedAgent> failed) {
    }

    public void merge(MergeFindings command) {
        Map<String, String> stored = idempotency.postedFor(command.reviewId(), command.commit());
        ReconcileCall.ReconcileOutcome reconcile;
        try {
            // A harness review has no reconcile call of its own: its lead run judged the prior findings. Read alone, so
            // an unreadable reconcile never reads as none (review of PR artyomsv/code-spire#542).
            reconcile = command.harness() ? null
                    : reconcileOf(storedReconcile(command));
        } catch (UnreadablePayloadException unreadable) { // logged where it failed; a database fault is retried instead
            nothingFinished(command);
            return;
        }
        Read read = read(command, stored);
        ReviewResult merged = ReviewClipping.withReconcile(FindingMerge.merge(read.answers(), read.failed()), reconcile);
        ReviewResult proven = UnprovenFindings.dropped(merged);
        ReviewResult placed = command.verdicts().isEmpty() ? proven
                : ReconcileSteps.dropAnchorCollisions(proven, command.verdicts());
        InterHeadDiff interHead = interHead(command);
        // Declined matches first, then the scope: a repeat of a declined finding never counts as held back.
        ReviewResult bounded = NewFindingScope.bound(DeclinedMatch.drop(placed,
                command.priorRun() == null ? null : command.priorRun().decided(), interHead),
                NewFindingScope.scopeOf(interHead, command.priorRun(), command.reviewRound()), command.reviewRound());
        LOG.infof("Merged %d agent answers of %s into %d findings", read.answers().size(), command.reviewId(),
                bounded.findings().size());
        results.emit(new FindingsMerged(command.reviewId(), command.prId(), command.commit(), command.run(), bounded,
                command.verdicts(), read.answered()));
    }

    /**
     * The merge's terminal outcome when the lead's reconcile cannot be read: every agent counts as not finished, so the
     * orchestrator fails the review instead of the fan-out sending the same command again after each lease (review of
     * PR artyomsv/code-spire#542).
     */
    private void nothingFinished(MergeFindings command) {
        List<FailedAgent> failed = new ArrayList<>(command.failed());
        for (String entry : command.answered()) {
            failed.add(new FailedAgent(entry == null || entry.isEmpty() ? FailedAgent.COMBINED : entry, RECONCILE_UNREADABLE));
        }
        results.emit(new FindingsMerged(command.reviewId(), command.prId(), command.commit(), command.run(),
                FindingMerge.merge(List.of(), failed), command.verdicts(), List.of()));
    }

    /** Each answered entry's stored answer; one that is missing or cannot be read joins the failed agents. */
    private Read read(MergeFindings command, Map<String, String> stored) {
        List<FindingMerge.AgentAnswer> answers = new ArrayList<>();
        List<String> answered = new ArrayList<>();
        List<FailedAgent> failed = new ArrayList<>(command.failed());
        for (String entry : command.answered()) {
            String key = command.harness() ? HarnessAgentClaims.keyOf(entry, command.run())
                    : AgentReviewWorker.keyOf(entry, command.run());
            ReviewResult answer = agentReviews.read(stored.get(key),
                    AgentReviewWorker.aad(command.reviewId(), command.commit(), key));
            String agent = entry == null || entry.isEmpty() ? null : entry;
            if (answer == null) {
                failed.add(new FailedAgent(agent == null ? FailedAgent.COMBINED : agent, AgentReviewWorker.UNREADABLE));
            } else {
                answers.add(new FindingMerge.AgentAnswer(agent, answer));
                answered.add(entry);
            }
        }
        return new Read(answers, answered, failed);
    }

    /** The scope bound's inter-head diff, from the prior run's head, as the review call computes it. */
    private InterHeadDiff interHead(MergeFindings command) {
        DiffSource source = scm.forCommand(command).diff();
        InterHeadDiff diff = InterHeadDiff.fetch(source,
                new ReconcileSteps.ReviewAt(command.repo(), command.prId(), command.commit()),
                command.priorRun() == null ? null : command.priorRun().headCommit());
        List<FilePatch> files = PullRequestLines.files(source, command.repo(), command.prId(), command.commit(), diff);
        return new ForcePushDelta(idempotency, source, new ReviewBase.Target(command.reviewId(), command.repo(), null))
                .recover(InterHeadDiff.withinPullRequest(diff, files), files);
    }

    /**
     * Under the round's own claims. When the lead did judge the prior findings and nothing is there, a worker from before
     * claim rounds stored it under the shared ones. With no verdict the lead made no reconcile, and one that is there
     * belongs to an older round.
     */
    private String storedReconcile(MergeFindings command) {
        String own = idempotency.payload(command.reviewId(), ClaimSpace.of(command), ReconcileCall.RECONCILE_KEY);
        return own != null || command.verdicts().isEmpty() ? own : idempotency.payload(command.reviewId(), command.commit(), ReconcileCall.RECONCILE_KEY);
    }

    /** The lead's reconcile outcome, stored under its claim; null on a first review or for an unreadable blob. */
    private ReconcileCall.ReconcileOutcome reconcileOf(String payload) {
        if (payload == null) {
            return null;
        }
        try {
            return mapper.readValue(payload, ReconcileCall.ReconcileOutcome.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
