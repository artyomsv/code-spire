package dev.codespire.contract.work;

/** The gates that open outside the phase order's own table: a permission gate a plan review asks for, and a refusal. */
public final class WorkGateOpenings {
    private WorkGateOpenings() {}

    /** A continued land always needs a fresh decision, including under automatic policy. */
    static boolean requiresApproval(String phase, String mode, WorkItemLifecycle.EntryMode entry) {
        if (entry == WorkItemLifecycle.EntryMode.CONTINUED_LAND && "land".equals(phase)) return true;
        if (entry.fixesPullRequest() && java.util.Set.of("build", "deliver").contains(phase)) return false;
        if (entry == WorkItemLifecycle.EntryMode.STEP && java.util.Set.of("build", "verify").contains(phase)) return false;
        return "approve".equals(mode);
    }

    /** An ordinary permission gate, also used for protected references in a supplied plan. */
    public static WorkItemEvent approvalGate(WorkItemEvent item, WorkItemEvent previous, WorkItemLifecycle.GateOpening opening) {
        long eventRevision = opening.historySize() + 1 + (WorkItemLifecycle.clampChanged(previous, item) ? 1 : 0);
        WorkGate gate = new WorkGate(opening.decisionId(), 1, "OPEN", item.phase(), item.generation(), eventRevision,
                item.policyRevision(), item.authority(), WorkGate.artifactOf(item), opening.now(),
                opening.now().plusSeconds(item.policy().limits().gateTtlSeconds()), null, null, null, null);
        return WorkItemLifecycle.state(item, "waiting_approval", "approval_required", "GATE_OPENED", gate, item.progress().reserve(true));
    }

    /**
     * The same protected-path refusal, opened again on the binding {@code closed} carries (artyomsv/code-spire#629). A
     * refusal does not expire, so a save after it opened would otherwise leave Retry and Deliver refused for good. The
     * held build stays reserved: nothing between the two decisions may release it.
     *
     * @param closed the item whose previous refusal was just superseded, already on the current policy and authority
     */
    public static WorkItemEvent reopenRefusal(WorkItemEvent closed, WorkGate.Refusal refusal, WorkItemLifecycle.GateOpening opening) {
        WorkGate gate = new WorkGate(opening.decisionId(), 1, "OPEN", "build", closed.generation(), opening.historySize() + 1,
                closed.policyRevision(), closed.authority(), WorkGate.artifactOf(closed), opening.now(), null, null, null, null, null, refusal);
        return WorkItemLifecycle.state(closed, "waiting_approval", "push_gate_refused", "GATE_OPENED", gate, closed.progress().reserve(true));
    }
}
