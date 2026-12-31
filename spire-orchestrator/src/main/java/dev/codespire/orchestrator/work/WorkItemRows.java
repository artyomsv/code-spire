package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitStop;
import dev.codespire.contract.work.WorkPolicy;
import jakarta.ws.rs.NotFoundException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The rows of the work items list and of its search. A row says how the item stands, from its newest event. What only the
 * whole history or a read of its own tells is left out, so a page of 50 rows stays a small read: the milestones, the land, the
 * pushes, the pull request and the names of people. The item's page has them.
 */
final class WorkItemRows {
    private WorkItemRows() {
    }

    static WorkItemResource.View row(WorkItemSnapshot.Facts facts, Map<String, FactoryQueueView.Place> places,
                                     Function<UUID, WorkSourceRegistry.Source> sources) {
        if (facts.events().isEmpty()) throw new NotFoundException();
        EventEnvelope newest = facts.events().getLast();
        WorkItemEvent item = (WorkItemEvent) newest.payload();
        WorkPolicy.Selection policy = item.policy();
        return new WorkItemResource.View(facts.id(), item.sourceId(), item.repositoryId(), sources.apply(item.sourceId()).repository().full(),
                item.issue().issueKey(), item.issue().link().toString(), item.generation(), item.phase(), item.workflowStatus(), item.reason(),
                profileOf(item), newest.sequence() + 1, newest.occurredAt(), policy.ignored(), List.of(), policy.effective(),
                item.admittedModes(), policy.reason(), profile(policy.ceiling()), policy.applied(), policy.limits(), item.admittedLimits(),
                item.gate(), item.progress(), item.preparation(), facts.builds(), item.control(), List.of(), facts.preparationHealth(), null,
                List.of(), item.draft() != null, false, null, places.get(facts.id()), facts.costs(), facts.preparing(), null, facts.title(),
<<<<<<< HEAD
                limitStop(item, facts.events()), null, item.maxRepairs(), null, null, null, null, null);
=======
                limitStop(item, facts.events()), null, item.maxRepairs(), null, null, null, null, false);
>>>>>>> spire-base-0a89192b459d65772d08c686a41aeb05c8ce1e3c
    }

    /** Only for a review: the other stops at a limit need the events before the newest one. */
    private static WorkItemResource.LimitStop limitStop(WorkItemEvent item, List<EventEnvelope> newest) {
        return WorkLimitStop.isReviewLimit(item.reason()) ? WorkLimitRaises.stopShown(newest) : null;
    }

    /** What the labels select now, else what the item was admitted with: a label removed later does not change what the item used. */
    static WorkItemResource.Profile profileOf(WorkItemEvent item) {
        WorkPolicy.Profile selected = item.policy().selected();
        return profile(selected == null ? item.admittedProfile() : selected);
    }

    static WorkItemResource.Profile profile(WorkPolicy.Profile named) {
        return named == null ? null : new WorkItemResource.Profile(named.id(), named.name(), named.version());
    }
}
