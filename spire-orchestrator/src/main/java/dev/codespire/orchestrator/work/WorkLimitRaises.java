package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkLimitRaise.ProfileRef;
import dev.codespire.contract.work.WorkLimitStop;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Raises the limits of one item that stopped at a limit, and continues it (artyomsv/code-spire#755). The decision and what
 * continues the item are one transaction, so a refused continuation records nothing. The forge and the tracker are read
 * before any lock, in the lock order {@link WorkItemTransitions} keeps.
 */
@ApplicationScoped
public class WorkLimitRaises {
    private static final Set<String> ENDED = Set.of("stopped", "failed", "not_eligible");

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkReviewRecheck recheck;
    @Inject WorkLandRetry landRetry;
    @Inject WorkLandReads landReads;
    @Inject WorkLimitStopBuilds builds;
    @Inject WorkClock clock;

    /** @param newLimits what the admin saw and confirmed; compared with the numbers computed under the lock */
    record Command(String id, long expectedRevision, boolean adoptLimits, long extraRuns, long extraRepairs, String note,
                   WorkLimitRaise.Numbers newLimits, String subject) {}

    public record Used(long runs, long steps, long wallSeconds, long costMillicents, long calls, long repairs) {}

    /**
     * @param limit the limit reached, null when the current limits allow the item to go on
     * @param extraRuns the builds of the plan granted before
     * @param stepsLeft the steps of an unfinished plan that are not built yet
     * @param profiles every profile the ticket's labels select now
     * @param now the numbers without the raise
     * @param repairs whether a repair of the pull request comes next, so more builds are more repairs
     * @param extraRepairs the repairs granted before
     * @param adopted the numbers of the profiles and the ceiling, with the builds granted before
     */
    public record Preview(long revision, String phase, String limit, long extraRuns, int stepsLeft, List<ProfileRef> profiles, ProfileRef ceiling,
                          ProfileRef admitted, Used used, WorkLimitRaise.Numbers now, WorkLimitRaise.Numbers adopted,
                          boolean repairs, long extraRepairs) {}

    /** One of the two is null. */
    record Read(Outcome refused, Preview preview) {}

    /** What was read before the locks. @param head the pull request's head, for a stop at land only */
    private record Observed(WorkItemTransitions.Observation authority, String head) {}

    /** The item as it stands under its lock. */
    private record Locked(Connection c, List<EventEnvelope> history, WorkLimitStop stop) {
        WorkItemEvent item() { return last(history); }
    }

    /** Undoes the decision when what follows it is refused. */
    private static final class Refused extends RuntimeException {
        private final transient Outcome outcome;

        Refused(Outcome outcome) {
            super(outcome.reason());
            this.outcome = outcome;
        }
    }

    /** What the item view shows of a stop at a limit; null when there is nothing to raise. */
    static WorkItemResource.LimitStop stopShown(List<EventEnvelope> history) {
        WorkLimitStop stop = stopOf(history);
        if (stop == null) return null;
        return new WorkItemResource.LimitStop(stop.limit(), WorkLimitStopBuilds.keptUntil(stop, history));
    }

    /** Reads the ticket's labels and decides nothing. */
    Read preview(String id) {
        List<EventEnvelope> history = known(id);
        WorkItemEvent item = last(history);
        WorkLimitStop stop = stopOf(history);
        if (stop == null) return new Read(new Outcome(409, "limit_raise_unavailable", item), null);
        if (buildEnded(stop, history)) return new Read(new Outcome(409, "limit_build_ended", item), null);
        WorkItemTransitions.Observation observed = transitions.observe(item.sourceId(), item.issue());
        if (observed.evidence().failure() != null)
            return new Read(new Outcome(503, observed.evidence().failure(), null, item, observed.evidence().retryAt()), null);
        WorkPolicy.Selection now = transitions.select(observed, item);
        if (now.selected() == null) return new Read(new Outcome(409, now.reason(), item), null);
        WorkPolicyLimits adopted = transitions.select(observed, item.raised(item.raise(), pinned(observed, item))).limits();
        boolean repairs = beforeRepair(stop, history);
        return new Read(null, new Preview(history.size(), item.phase(), WorkLimitStop.reached(under(item, now), repairs),
                item.extraRuns(), stepsLeft(stop, item), profiles(observed, now), ProfileRef.of(now.ceiling()),
                ProfileRef.of(item.admittedProfile()), used(item.progress()),
                WorkLimitRaise.Numbers.of(now.limits(), item.maxRepairs()), WorkLimitRaise.Numbers.of(adopted, item.maxRepairs()), repairs,
                item.maxRepairs() - WorkProgress.REPAIRS_PER_ITEM));
    }

    Outcome raise(Command command) {
        List<EventEnvelope> history = known(command.id());
        WorkItemEvent item = last(history);
        if (history.size() != command.expectedRevision()) return new Outcome(409, "work_item_changed", item);
        WorkLimitStop stop = stopOf(history);
        if (stop == null) return new Outcome(409, "limit_raise_unavailable", item);
        WorkItemTransitions.Observation observed = transitions.observe(item);
        if (observed.evidence().failure() != null)
            return new Outcome(503, observed.evidence().failure(), null, item, observed.evidence().retryAt());
        if (observed.artifacts().failure() != null)
            return new Outcome(503, observed.artifacts().failure(), observed.artifacts().detail(), item, observed.artifacts().retryAt());
        WorkLandReads.Head head = stop.kind() == WorkLimitStop.Kind.LAND ? landReads.pullRequestHead(item) : new WorkLandReads.Head(null, null);
        if (head.refused() != null) return head.refused();
        Observed read = new Observed(observed, head.sha());
        try {
            return QuarkusTransaction.requiringNew().call(() -> underLock(command, read));
        } catch (Refused refused) {
            return refused.outcome;
        }
    }

    private Outcome underLock(Command command, Observed read) {
        try (Connection c = dataSource.getConnection()) {
            if (!transitions.current(c, read.authority()))
                return new Outcome(503, "authority_changed_during_read", transitions.require(command.id()));
            WorkItemTransitions.lockItem(c, command.id());
            List<EventEnvelope> history = store.history(command.id());
            WorkItemEvent item = last(history);
            if (history.size() != command.expectedRevision()) return new Outcome(409, "work_item_changed", item);
            if (!Objects.equals(item.preparation(), read.authority().preparation()))
                return new Outcome(503, "artifacts_changed_during_read", item);
            WorkLimitStop stop = stopOf(history);
            if (stop == null) return new Outcome(409, "limit_raise_unavailable", item);
            return decided(command, read, new Locked(c, history, stop));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (IOException failure) { throw new IllegalStateException("Cannot record the raised limits", failure); }
    }

    private Outcome decided(Command command, Observed read, Locked locked) throws SQLException, IOException {
        WorkItemEvent item = locked.item();
        WorkItemEvent raised = raised(command, read.authority(), item);
        Outcome refused = refusal(command, locked, raised);
        if (refused == null && locked.stop().kind() == WorkLimitStop.Kind.LAND) refused = landRefusal(item, raised, read.head());
        if (refused != null) return refused;
        store.appendDecision(locked.c(), locked.history(), raised, "raise-limits:" + UUID.randomUUID());
        Outcome continued = continued(command, read, new Locked(locked.c(), store.history(command.id()), locked.stop()));
        if (continued.status() != 200) throw new Refused(new Outcome(continued.status(), continued.reason(), continued.detail(), item));
        if (ENDED.contains(continued.item().workflowStatus()))
            throw new Refused(new Outcome(409, continued.reason(), continued.detail(), item));
        return continued;
    }

    /** The item with the decision on it, under the policy observed now. */
    private WorkItemEvent raised(Command command, WorkItemTransitions.Observation observed, WorkItemEvent item) {
        WorkPolicyLimits pin = command.adoptLimits() ? pinned(observed, item) : item.admittedLimits();
        long allowed = transitions.select(observed, item.raised(item.raise(), pin)).limits().maxRunsPerItem();
        long runs = granted(item.extraRuns(), command.extraRuns(), item.progress().runs() - allowed);
        long repairs = granted(item.maxRepairs() - WorkProgress.REPAIRS_PER_ITEM, command.extraRepairs(), item.progress().repairs() - item.maxRepairs());
        WorkLimitRaise.Numbers from = WorkLimitRaise.Numbers.of(transitions.select(observed, item).limits(), item.maxRepairs());
        WorkLimitRaise granted = new WorkLimitRaise(runs, command.adoptLimits(), from, null, command.subject(), command.note(), List.of(), repairs);
        WorkPolicy.Selection selection = transitions.select(observed, item.raised(granted, pin));
        WorkLimitRaise raise = new WorkLimitRaise(runs, command.adoptLimits(), from,
                WorkLimitRaise.Numbers.of(selection.limits(), WorkLimitRaise.maxRepairs(repairs)), command.subject(), command.note(),
                profiles(observed, selection), repairs);
        return item.raised(raise, pin).decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()), selection,
                item.phase(), item.workflowStatus(), item.reason(), "LIMITS_RAISED", item.gate(), item.progress());
    }

    /** The total after {@code more}: N more are N free ones, also when a lowered ceiling put the maximum below the used ones. */
    private static long granted(long before, long more, long usedBeyond) {
        return more == 0 ? before : saturated(before, saturated(more, Math.max(0, usedBeyond)));
    }

    /** The sum of two numbers that are not negative, or the largest number when it does not fit. */
    private static long saturated(long one, long other) {
        return one > Long.MAX_VALUE - other ? Long.MAX_VALUE : one + other;
    }

    /** Every profile the ticket's labels select: each one lowers the limits, whichever is shown as selected. */
    private static List<ProfileRef> profiles(WorkItemTransitions.Observation observed, WorkPolicy.Selection selection) {
        return selection.applied().stream().map(label -> ProfileRef.of(observed.policy().mappings().get(label.label()))).distinct().toList();
    }

    /** The larger of each number of the admission and of the current policy, so a ceiling that is low for a while lowers no pin. */
    private WorkPolicyLimits pinned(WorkItemTransitions.Observation observed, WorkItemEvent item) {
        return item.admittedLimits().atLeast(transitions.select(observed, null).limits());
    }

    private Outcome refusal(Command command, Locked locked, WorkItemEvent raised) throws SQLException {
        WorkItemEvent item = locked.item();
        if (raised.policy().selected() == null) return new Outcome(409, raised.policy().reason(), item);
        if (builds.ended(locked.c(), locked.stop(), locked.history())) return new Outcome(409, "limit_build_ended", item);
        String limit = WorkLimitStop.reached(raised, beforeRepair(locked.stop(), locked.history()));
        if (limit != null) return new Outcome(409, "limit_still_reached", limit, item);
        return raised.raise().to().equals(command.newLimits()) ? null : new Outcome(409, "limits_changed", item);
    }

    /** As Retry land: only the verified head, and only while a person still approves land. */
    private static Outcome landRefusal(WorkItemEvent item, WorkItemEvent raised, String head) {
        WorkExecution execution = item.progress().execution();
        if (execution == null) return new Outcome(409, "retry_land_unavailable", item);
        if (!Objects.equals(head, execution.head())) return new Outcome(409, "land_head_moved", item);
        return "approve".equals(raised.policy().effective().get(WorkPolicy.Phase.LAND)) ? null : new Outcome(409, "retry_land_unavailable", item);
    }

    private Outcome continued(Command command, Observed read, Locked locked) throws SQLException, IOException {
        return switch (locked.stop().kind()) {
            case PHASE, REVIEW -> entered(read, locked);
            case CHECKS -> recheck.restart(locked.c(), locked.history(), read.authority());
            case LAND -> landRetry.opened(locked.c(), locked.history(), new WorkLandRetry.Retry(locked.item(),
                    new WorkItemControl.LandRequest(command.id(), locked.history().size(), command.subject(), command.note()), read.head()));
        };
    }

    private Outcome entered(Observed read, Locked locked) throws SQLException, IOException {
        WorkItemEvent next = transitions.enterPrepared(locked.c(), locked.history(), locked.item(), false, clock.now(),
                WorkItemTransitions.entryMode(locked.history()), read.authority().artifacts());
        next = transitions.decide(locked.c(), new WorkItemTransitions.Decision(store.history(next.workItemId()), next, "transition:" + UUID.randomUUID()));
        return new Outcome(200, next.reason(), next);
    }

    private boolean buildEnded(WorkLimitStop stop, List<EventEnvelope> history) {
        try (Connection c = dataSource.getConnection()) {
            return builds.ended(c, stop, history);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static int stepsLeft(WorkLimitStop stop, WorkItemEvent item) {
        WorkSteps steps = item.steps();
        if (stop.kind() != WorkLimitStop.Kind.PHASE || steps == null || steps.done()) return 0;
        // At verify the current step is built already.
        return steps.total() - steps.index() - ("verify".equals(item.phase()) ? 1 : 0);
    }

    private static Used used(WorkProgress progress) {
        return new Used(progress.runs(), progress.steps(), progress.wallSeconds(), progress.costMillicents(), progress.calls(), progress.repairs());
    }

    private static WorkLimitStop stopOf(List<EventEnvelope> history) {
        return WorkLimitStop.of(WorkItemTransitions.facts(history), WorkReviewRecheckHistory.retry(history));
    }

    private static boolean beforeRepair(WorkLimitStop stop, List<EventEnvelope> history) {
        return stop.beforeRepair(WorkItemTransitions.facts(history));
    }

    /** The item as {@code selection} would limit it. */
    private static WorkItemEvent under(WorkItemEvent item, WorkPolicy.Selection selection) {
        return item.decision(item.policyRevision(), item.authority(), selection, item.phase(), item.workflowStatus(), item.reason(),
                item.milestone(), item.gate(), item.progress());
    }

    private static WorkItemEvent last(List<EventEnvelope> history) {
        return (WorkItemEvent) history.getLast().payload();
    }

    private List<EventEnvelope> known(String id) {
        List<EventEnvelope> history;
        try { history = store.history(id); }
        catch (IllegalArgumentException invalid) { throw new NotFoundException(); }
        if (history.isEmpty()) throw new NotFoundException();
        return history;
    }
}
