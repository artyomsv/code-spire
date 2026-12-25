package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkLimitStop;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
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
    /** The phases that need the finished build itself; an earlier phase can start from its checkpoint or make another. */
    private static final Set<String> NEEDS_BUILD = Set.of("verify", "deliver");

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkReviewRecheck recheck;
    @Inject WorkLandTransitions landTransitions;
    @Inject WorkLandReads landReads;
    @Inject WorkClock clock;

    /** @param newLimits what the admin saw and confirmed; compared with the numbers computed under the lock */
    record Command(String id, long expectedRevision, boolean adoptLimits, long extraRuns, String note,
                   WorkLimitRaise.Numbers newLimits, String subject) {}

    public record Ref(String name, long version) {
        static Ref of(WorkPolicy.Profile profile) {
            return profile == null ? null : new Ref(profile.name(), profile.version());
        }
    }

    public record Used(long runs, long steps, long wallSeconds, long costMillicents, long calls) {}

    /**
     * @param limit the limit reached, null when the current limits allow the item to go on
     * @param stepsLeft the steps of an unfinished plan that are not built yet
     * @param profiles every profile the ticket's labels select now
     * @param now the numbers without the raise
     * @param adopted the numbers of the profiles and the ceiling, with the builds granted before
     */
    public record Preview(long revision, String phase, String limit, long extraRuns, int stepsLeft, List<Ref> profiles, Ref ceiling,
                          Ref admitted, Used used, WorkLimitRaise.Numbers now, WorkLimitRaise.Numbers adopted) {}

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
        Instant keptUntil = needsBuild(stop, last(history)) ? WorkLimitStopExpiry.keptUntil(history) : null;
        return new WorkItemResource.LimitStop(stop.limit(), keptUntil);
    }

    /** Reads the ticket's labels and decides nothing. */
    Read preview(String id) {
        List<EventEnvelope> history = known(id);
        WorkItemEvent item = last(history);
        WorkLimitStop stop = stopOf(history);
        if (stop == null) return new Read(new Outcome(409, "limit_raise_unavailable", item), null);
        if (needsBuild(stop, item) && buildEnded(item)) return new Read(new Outcome(409, "limit_build_ended", item), null);
        WorkItemTransitions.Observation observed = transitions.observe(item.sourceId(), item.issue());
        if (observed.evidence().failure() != null)
            return new Read(new Outcome(503, observed.evidence().failure(), null, item, observed.evidence().retryAt()), null);
        WorkPolicy.Selection now = transitions.select(observed, item);
        if (now.selected() == null) return new Read(new Outcome(409, now.reason(), item), null);
        WorkPolicyLimits adopted = transitions.select(observed, item.raised(item.raise(), pinned(observed, item))).limits();
        List<Ref> profiles = now.applied().stream().map(label -> Ref.of(observed.policy().mappings().get(label.label()))).distinct().toList();
        return new Read(null, new Preview(history.size(), item.phase(), stop.reachedWith(item, now.limits(), pullRequestHeld(history)),
                item.extraRuns(), stepsLeft(stop, item), profiles, Ref.of(now.ceiling()), Ref.of(item.admittedProfile()), used(item.progress()),
                WorkLimitRaise.Numbers.of(now.limits()), WorkLimitRaise.Numbers.of(adopted)));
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
        String head = null;
        if (stop.kind() == WorkLimitStop.Kind.LAND) {
            WorkExecution execution = item.progress().execution();
            if (execution == null || execution.pullRequest() == null) return new Outcome(409, "retry_land_unavailable", item);
            PullRequestLander.LandState pullRequest = landReads.readPullRequest(item, execution.pullRequest().number());
            if (pullRequest == null || pullRequest.headSha() == null) return new Outcome(503, "retry_land_head_unavailable", item);
            head = pullRequest.headSha();
        }
        Observed read = new Observed(observed, head);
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
        long total = item.extraRuns();
        // N more builds are N free builds, also when a lowered ceiling put the maximum below the used ones.
        if (command.extraRuns() > 0)
            total = Math.addExact(total, Math.addExact(command.extraRuns(), Math.max(0, item.progress().runs() - allowed)));
        WorkLimitRaise.Numbers from = WorkLimitRaise.Numbers.of(transitions.select(observed, item).limits());
        WorkLimitRaise granted = new WorkLimitRaise(total, command.adoptLimits(), from, null, command.subject(), command.note());
        WorkPolicy.Selection selection = transitions.select(observed, item.raised(granted, pin));
        WorkLimitRaise raise = new WorkLimitRaise(total, command.adoptLimits(), from, WorkLimitRaise.Numbers.of(selection.limits()),
                command.subject(), command.note());
        return item.raised(raise, pin).decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()), selection,
                item.phase(), item.workflowStatus(), item.reason(), "LIMITS_RAISED", item.gate(), item.progress());
    }

    /** The larger of each number of the admission and of the current policy, so a ceiling that is low for a while lowers no pin. */
    private WorkPolicyLimits pinned(WorkItemTransitions.Observation observed, WorkItemEvent item) {
        return item.admittedLimits().atLeast(transitions.select(observed, null).limits());
    }

    private static Outcome refusal(Command command, Locked locked, WorkItemEvent raised) throws SQLException {
        WorkItemEvent item = locked.item();
        if (raised.policy().selected() == null) return new Outcome(409, raised.policy().reason(), item);
        if (needsBuild(locked.stop(), item) && buildEnded(locked.c(), item)) return new Outcome(409, "limit_build_ended", item);
        String limit = locked.stop().reachedWith(item, raised.policy().limits(), pullRequestHeld(locked.history()));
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
            case LAND -> landTransitions.retried(locked.c(), locked.history(), locked.item(),
                    new WorkItemControl.LandRequest(command.id(), locked.history().size(), command.subject(), command.note()), read.head());
        };
    }

    private Outcome entered(Observed read, Locked locked) throws SQLException, IOException {
        WorkItemEvent next = transitions.enterPrepared(locked.c(), locked.history(), locked.item(), false, clock.now(),
                WorkItemTransitions.entryMode(locked.history()), read.authority().artifacts());
        next = transitions.decide(locked.c(), new WorkItemTransitions.Decision(store.history(next.workItemId()), next, "transition:" + UUID.randomUUID()));
        return new Outcome(200, next.reason(), next);
    }

    private static boolean needsBuild(WorkLimitStop stop, WorkItemEvent item) {
        return stop.kind() == WorkLimitStop.Kind.PHASE && NEEDS_BUILD.contains(item.phase());
    }

    private boolean buildEnded(WorkItemEvent item) {
        try (Connection c = dataSource.getConnection()) {
            return buildEnded(c, item);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static boolean buildEnded(Connection c, WorkItemEvent item) throws SQLException {
        WorkExecution execution = item.progress().execution();
        if (execution == null) return false;
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_run_hold_outbox WHERE run_id=?")) {
            ps.setString(1, execution.runId());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static int stepsLeft(WorkLimitStop stop, WorkItemEvent item) {
        WorkSteps steps = item.steps();
        if (stop.kind() != WorkLimitStop.Kind.PHASE || steps == null || steps.done()) return 0;
        // At verify the current step is built already.
        return steps.total() - steps.index() - ("verify".equals(item.phase()) ? 1 : 0);
    }

    private static Used used(WorkProgress progress) {
        return new Used(progress.runs(), progress.steps(), progress.wallSeconds(), progress.costMillicents(), progress.calls());
    }

    private static WorkLimitStop stopOf(List<EventEnvelope> history) {
        return WorkLimitStop.of(WorkItemTransitions.facts(history), WorkReviewRecheck.retry(history));
    }

    private static boolean pullRequestHeld(List<EventEnvelope> history) {
        return WorkReviewFixLifecycle.holdsPullRequest(WorkItemTransitions.facts(history));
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
