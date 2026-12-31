package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.orchestrator.work.WorkGateResource.Freshness;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.function.Supplier;

/** Advisory only. Read independent inputs separately so a missing source cannot hide a policy edit. */
@ApplicationScoped
class WorkGatePreview {
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkRestart restart;
    @Inject WorkItemTransitions transitions;

    Freshness read(List<EventEnvelope> history, WorkGate gate) {
        WorkItemEvent current = (WorkItemEvent) history.getLast().payload();
        WorkItemEvent opened = WorkGateEvidence.opening(history, gate);
        if (opened == null || !gate.equals(current.gate()) || !"waiting_approval".equals(current.workflowStatus()))
            return new Freshness(gate.id(), gate.version(), List.of(), true);
        var policy = available(() -> policies.get(current.repositoryId()));
        var source = available(() -> sources.get(current.sourceId()).orElse(null));
        WorkPolicy.Selection live = source == null || policy == null ? null : available(() -> {
            var ticket = restart.ticket(source, current.issue());
            return ticket.failure() == null ? transitions.select(source, policy, ticket, current) : null;
        });
        return new Freshness(gate.id(), gate.version(), WorkGateEvidence.changes(opened, current, policy, source, live),
                live == null || current.policy() == null || current.authority() == null);
    }

    private static <T> T available(Supplier<T> read) {
        try {
            return read.get();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }
}
