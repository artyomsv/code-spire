package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkAutomaticRetry.Kind;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.sql.DataSource;

/**
 * What the item page says of the automatic try (artyomsv/code-spire#754): the facts and the table of
 * {@link WorkAutomaticRetries}, read without a remote call. So it names what the watch would start, and cannot say whether
 * the change is there already.
 */
@ApplicationScoped
public class WorkAutomaticRetryView {
    @Inject DataSource dataSource;
    @Inject WorkReviewStatusReader statuses;
    @Inject WorkReview reviews;
    @Inject WorkAutomaticRetryFacts retryFacts;

    /**
     * @param state waiting, used, limit or person
     * @param waitsFor of status, conflict, base_files, review, land; empty unless waiting or used
     * @param change the reason of the repair mark, for used
     * @param at when, for used
     * @param busy a run, a delivery, a fix or a review is at work, and nothing starts before it ends; false unless something is waited for
     */
    public record AutomaticRetry(String state, List<String> waitsFor, String change, Instant at, boolean busy) {
        private static final AutomaticRetry LIMIT = new AutomaticRetry("limit", List.of(), null, null, false);
        private static final AutomaticRetry PERSON = new AutomaticRetry("person", List.of(), null, null, false);
    }

    /** Null in every state that the rule does not cover. */
    AutomaticRetry of(List<EventEnvelope> events) {
        if (events.isEmpty()) return null;
        List<WorkItemEvent> history = WorkItemTransitions.facts(events);
        WorkItemEvent item = history.getLast();
        if (!WorkAutomaticRetry.waitsForPerson(item)) return null;
        WorkExecution execution = item.progress().execution();
        if (execution == null || execution.pullRequest() == null) return AutomaticRetry.PERSON;
        WorkAutomaticRetryFacts.Facts facts = facts(history);
        Set<Kind> startable = facts.kinds().stream()
                .filter(kind -> WorkAutomaticRetryFacts.limitReached(item, kind) == null).collect(Collectors.toSet());
        List<String> waitsFor = waitsFor(item, startable, !facts.mergedBases().isEmpty() ? "base_files" : "conflict");
        if (waitsFor.isEmpty() && (startable.size() < facts.kinds().size() || stoppedAtLimit(events))) return AutomaticRetry.LIMIT;
        boolean busy = facts.busy() && !waitsFor.isEmpty();
        WorkItemEvent mark = facts.repairMark();
        if (mark != null) return new AutomaticRetry("used", waitsFor, mark.reason(), timeOf(events, mark), busy);
        return waitsFor.isEmpty() ? AutomaticRetry.PERSON : new AutomaticRetry("waiting", waitsFor, null, null, busy);
    }

    private WorkAutomaticRetryFacts.Facts facts(List<WorkItemEvent> history) {
        WorkItemEvent item = history.getLast();
        WorkReviewStatusReader.Observation review = statuses.now(item);
        if (WorkAutomaticRetry.landGate(item) && (review.reason() != null || statuses.superseded(review)
                || reviews.result(item, review).filter(WorkReview.Posted::clear).isEmpty())) return WorkAutomaticRetryFacts.Facts.NONE;
        try (Connection c = dataSource.getConnection()) {
            return retryFacts.of(c, history, review);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** @param repair what a repair waits for: any conflict, or one that a move of the base makes worth another merge */
    private static List<String> waitsFor(WorkItemEvent item, Set<Kind> startable, String repair) {
        List<String> waitsFor = new ArrayList<>();
        if (startable.contains(Kind.REPAIR)) waitsFor.add(WorkAutomaticRetry.landGate(item) ? "status" : repair);
        if (startable.contains(Kind.CONTINUE)) waitsFor.add(WorkItemLifecycle.landHandedOver(item) ? "land" : "review");
        return List.copyOf(waitsFor);
    }

    /** A hand-off for a limit allows no kind, so only its stop tells it from one that a person must decide. */
    private static boolean stoppedAtLimit(List<EventEnvelope> events) {
        WorkItemResource.LimitStop stop = WorkLimitRaises.stopShown(events);
        return stop != null && stop.limit() != null;
    }

    private static Instant timeOf(List<EventEnvelope> events, WorkItemEvent mark) {
        return events.stream().filter(event -> event.payload() == mark).findFirst().orElseThrow().occurredAt();
    }
}
