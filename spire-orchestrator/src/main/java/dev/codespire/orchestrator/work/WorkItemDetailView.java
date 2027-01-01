package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.worksource.*;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import java.util.*;
import java.util.concurrent.*;

import dev.codespire.orchestrator.work.WorkItemResource.View;

@jakarta.enterprise.context.ApplicationScoped
class WorkItemDetailView {
    @Inject WorkSourceRegistry sources;
    @Inject WorkItemStore store;
    @Inject WorkRefusalAnswers refusals;
    @Inject dev.codespire.orchestrator.operator.OperatorDirectory operators;

    @Inject WorkReviewStatusReader reviewStatuses;
    @Inject WorkLandView land;
    @Inject dev.codespire.orchestrator.factory.CheckTools checkTools;

    /** The names, the land row and the settings are read here, a moment after the snapshot. */
    View view(WorkItemSnapshot.Facts facts, Map<String, FactoryQueueView.Place> places, WorkAutomaticRetryView.AutomaticRetry retry) {
        String id = facts.id();
        List<EventEnvelope> events = facts.events();
        if (events.isEmpty()) throw new NotFoundException();
        WorkItemEvent item = (WorkItemEvent) events.getLast().payload();
        WorkSourceRegistry.Source source = sources.get(item.sourceId()).orElseThrow(NotFoundException::new);
        WorkReviewStatusReader.Display display = reviewStatuses.display(item);
        return new View(id, item.sourceId(), item.repositoryId(), source.repository().full(), item.issue().issueKey(), item.issue().link().toString(),
                item.generation(), item.phase(), item.workflowStatus(), display.reason(),
                WorkItemRows.profileOf(item), events.size(), events.getLast().occurredAt(),
                item.policy().ignored(), WorkItemMilestones.of(events),
                item.policy().effective(), item.admittedModes(), item.policy().reason(), WorkItemRows.profile(item.policy().ceiling()), item.policy().applied(),
                item.policy().limits(),item.admittedLimits(),item.gate(),item.progress(),item.preparation(),facts.builds(),item.control(),WorkItemResource.labelAppliers(source.allowedPeople(),item.policy().applied()),
                facts.preparationHealth(),land.of(id,item,events),operators.named(WorkItemMilestones.operatorSubjects(events)),
                item.draft()!=null,store.pushObservedAfterStop(item),refusals.decisionOf(item),places.get(id),facts.costs(),facts.preparing(),DeliveredPullRequest.of(events),facts.title(),WorkLimitRaises.stopShown(events),retry,item.maxRepairs(),display.postNextAttemptAt(),facts.pullRequest(),WorkPushes.of(events),facts.draftRetries(),
                item.closureDeliveries(),
                source.enabled() && !WorkLandRecoveryHistory.waiting(events).isEmpty(), toolNames(item.preparation()));
    }

    /** The preparation binds ids and digests. Its names come from the catalog of this release and are in no event. */
    private Map<String, String> toolNames(WorkPreparation preparation) {
        return preparation == null ? Map.of() : checkTools.names(preparation.checkImages().stream()
                .flatMap(image -> image.blocks().stream()).map(ToolBlock::id));
    }

}
