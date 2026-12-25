package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkVerifyAcceptance;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The item's history as the dashboard reads it. A resolved gate says what it approved and on which channel, so two
 * approvals of one phase never read the same; a land command (Stop land, Retry land) carries its operator and note,
 * which were recorded on the event and shown nowhere (live land acceptance, issues #62 and #66). An accepted
 * unverified result carries its note too: it is the only record of why a build went on without its checks. A raise of the
 * limits carries its operator, its note and both sets of numbers (artyomsv/code-spire#755).
 */
final class WorkItemMilestones {
    /** The land commands whose operator and note belong to that event; any later event only carries them along. */
    static final Set<String> LAND_COMMANDS = Set.of("LAND_STOPPED", "LAND_RETRY_REQUESTED");

    private static final String LIMITS_RAISED = "LIMITS_RAISED";

    /** Stands in for an event without a gate, so every gate field reads null. */
    private static final WorkGate EMPTY_GATE = new WorkGate(null, 0, null, null, 0, 0, 0, null, null, null, null, null, null, null, null);

    private WorkItemMilestones() {}

    static List<WorkItemResource.Milestone> of(List<EventEnvelope> events) {
        return events.stream().map(WorkItemMilestones::milestone).toList();
    }

    /** The OIDC subjects this history names: gate resolvers, land command operators and who raised the limits, for their display names. */
    static Set<String> operatorSubjects(List<EventEnvelope> events) {
        Set<String> subjects = new LinkedHashSet<>();
        for (EventEnvelope event : events) {
            WorkItemEvent state = (WorkItemEvent) event.payload();
            if (state.gate() != null && state.gate().resolver() != null) subjects.add(state.gate().resolver());
            if (landCommand(state) && state.control().operator() != null)
                subjects.add(state.control().operator());
            if (raised(state) && state.raise().operator() != null) subjects.add(state.raise().operator());
        }
        return subjects;
    }

    /** Every later event carries the raise along, so only its own event tells of it. */
    private static boolean raised(WorkItemEvent state) {
        return LIMITS_RAISED.equals(state.milestone()) && state.raise() != null;
    }

    private static WorkItemResource.Raise raise(WorkItemEvent state) {
        if (!raised(state)) return null;
        WorkLimitRaise raise = state.raise();
        return new WorkItemResource.Raise(raise.from(), raise.to(), raise.adopted(), raise.extraRuns(),
                WorkLimitRaises.Ref.of(state.policy().selected()), WorkLimitRaises.Ref.of(state.policy().ceiling()));
    }

    private static String operator(WorkItemEvent state) {
        if (raised(state)) return state.raise().operator();
        return landCommand(state) ? state.control().operator() : null;
    }

    private static String note(WorkItemEvent state) {
        if (raised(state)) return state.raise().note();
        if (landCommand(state)) return state.control().note();
        return WorkVerifyAcceptance.MILESTONE.equals(state.milestone()) && state.gate() != null ? state.gate().note() : null;
    }

    private static boolean landCommand(WorkItemEvent state) {
        return LAND_COMMANDS.contains(state.milestone()) && state.control() != null;
    }

    private static WorkItemResource.Milestone milestone(EventEnvelope event) {
        WorkItemEvent state = (WorkItemEvent) event.payload();
        boolean clamp = "POLICY_CLAMPED".equals(state.milestone());
        WorkGate gate = state.gate() == null ? EMPTY_GATE : state.gate();
        return new WorkItemResource.Milestone(event.sequence(), "POLICY_OBSERVED".equals(state.milestone()) ? event.eventType() : state.milestone(),
                clamp ? state.policy().reason() : state.reason(), event.occurredAt(), state.phase(), state.workflowStatus(),
                state.progress().attemptId(), gate.id(), gate.state(), gate.resolver(), state.generation(),
                gate.artifact(), gate.channel(), operator(state), note(state), raise(state));
    }
}
