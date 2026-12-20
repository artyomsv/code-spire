package dev.codespire.contract.work;

/**
 * The decision to go on with an unverified verify result (ADR-046, amended 2026-12-20): which items a person may
 * accept, and what the acceptance records. It never makes the result a pass.
 */
public final class WorkVerifyAcceptance {
    /** The reason of the fact that records an accepted unverified result; the next decision follows it at once. */
    public static final String REASON = "verify_accepted_unverified";
    public static final String MILESTONE = "VERIFY_ACCEPTED";

    private WorkVerifyAcceptance() {}

    /**
     * Why a person may not accept this item's verify result as it is; null when they may. Only an open result gate for
     * checks that did not run on a checkpoint that is there: never a failed check.
     */
    public static String refusal(WorkItemEvent item) {
        WorkGate gate = item.gate();
        if (!"verify".equals(item.phase()) || !"waiting_approval".equals(item.workflowStatus()) || !"verify_unverified".equals(item.reason())
                || gate == null || !"OPEN".equals(gate.state()) || !"verify".equals(gate.phase())) return "accept_requires_unverified_result";
        WorkExecution execution = item.progress().execution();
        if (execution == null || execution.verification() == null || !execution.verification().acceptable()) return "unverified_result_not_acceptable";
        return null;
    }

    /**
     * A person accepted an unverified result: verify is over for this build, as after a pass, and the execution says
     * who accepted it. The result stays UNVERIFIED. Where the item goes next is the caller's next decision.
     *
     * @param resolved the item's open gate, resolved by that person
     */
    public static WorkItemEvent accept(WorkItemEvent item, WorkGate resolved, WorkAcceptance acceptance) {
        String refusal = refusal(item);
        if (refusal != null) throw new IllegalStateException("The verify result of " + item.workItemId() + " cannot be accepted: " + refusal);
        if (!item.gate().id().equals(resolved.id()) || !resolved.id().equals(acceptance.gateId()))
            throw new IllegalArgumentException("An acceptance resolves the item's own gate, " + item.gate().id());
        WorkProgress progress = item.progress().reserve(false).withExecution(item.progress().execution().accepted(acceptance));
        return WorkItemLifecycle.state(item, "awaiting_input", REASON, MILESTONE, resolved, progress);
    }
}
