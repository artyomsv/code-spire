package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import org.jboss.logging.Logger;

/**
 * A failed tracker read stops an item, and a good one moves it on (artyomsv/code-spire#638). An item with work behind it
 * keeps its place when a scan records what its ticket shows, so recording alone would leave it stopped until a person
 * pressed Recheck. This takes that same step, from the read the scan already paid for.
 */
@ApplicationScoped
class WorkScanRecovery {
    private static final Logger LOG = Logger.getLogger(WorkScanRecovery.class);

    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkArtifacts artifacts;

    static boolean isStopped(WorkItemEvent item) {
        return "awaiting_input".equals(item.workflowStatus()) && item.reason() != null && WorkEvidence.TRANSIENT.contains(item.reason());
    }

    /**
     * What a try cost the scan.
     *
     * @param requests how many requests it sent, answered or not
     * @param retryAt when the tracker answers again; null when no rate limit refused a read
     */
    record Tried(int requests, Instant retryAt) {
        private static final Tried NOTHING = new Tried(0, null);
    }

    /**
     * Moves the ticket's item on when a failed read stopped it and this read answered. When it cannot, the item stays
     * stopped and the next pass reads its ticket again; only a rate limit concerns the rest of the scan.
     */
    Tried afterCheckpoint(WorkTicketClosure.Binding seen, WorkEvidence evidence, String deliveryId) {
        String id = seen.id();
        WorkSourceRegistry.Source source = seen.source();
        int sent = 0;
        try {
            List<EventEnvelope> history = store.history(id);
            // Only this candidate's own policy observation may have advanced the revision since the read began.
            if (history.isEmpty() || history.size() < seen.revision() || history.stream().skip(seen.revision())
                    .anyMatch(event -> !deliveryId.equals(event.correlationId()))) return Tried.NOTHING;
            WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
            WorkEvidence decided = evidence.orUnanswered();
            if (!isStopped(item) || decided.failure() != null && WorkEvidence.TRANSIENT.contains(decided.failure())) return Tried.NOTHING;
            WorkPolicyRegistry.Policy policy = policies.get(source.repositoryId());
            if (policy.revision() != seen.policyRevision() || item.generation() != seen.generation()) return Tried.NOTHING;
            WorkPreparation preparation = item.preparation();
            WorkArtifacts.Evidence texts = WorkArtifacts.Evidence.absent();
            if (decided.failure() == null) {
                sent = requestsOf(source, preparation);
                texts = artifacts.observe(source, id, preparation);
            }
            if ("artifacts_unavailable".equals(texts.failure())) return new Tried(sent, texts.retryAt());
            transitions.advance(id, history.size(), new WorkItemTransitions.Observation(source,
                    policy, decided, texts, preparation), false, null);
        } catch (RuntimeException failure) {
            LOG.warnf("Work item %s stays stopped after a good read of its ticket (%s); the next pass tries again", id,
                    failure.getClass().getSimpleName());
        }
        return new Tried(sent, null);
    }

    /** What {@link WorkArtifacts#observe} sends: a client, and each text that is a ticket and not a stored one. */
    private static int requestsOf(WorkSourceRegistry.Source source, WorkPreparation preparation) {
        if (preparation == null) return 0;
        int tickets = preparation.specification().origin() == WorkPreparation.Origin.STORED ? 0 : 1;
        if (preparation.plan().origin() != WorkPreparation.Origin.STORED) tickets++;
        return source.type().requestsToOpen() + tickets;
    }
}
