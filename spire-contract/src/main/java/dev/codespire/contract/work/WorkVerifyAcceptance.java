package dev.codespire.contract.work;

/**
 * The decision to go on with an unverified verify result (ADR-046, amended 2026-12-20): which items a person may
 * accept, and what the acceptance records. It never makes the result a pass.
 */
public final class WorkVerifyAcceptance {
    /** The reason of the fact that records an accepted unverified result; the next decision follows it at once. */
    public static final String REASON = "verify_accepted_unverified";
    public static final String MILESTONE = "VERIFY_ACCEPTED";

    /** The reason and the fact of a build that went on by itself, because the item has no check commands. */
    public static final String SKIPPED_REASON = "verify_skipped_no_checks";
    public static final String SKIPPED_MILESTONE = "VERIFY_SKIPPED";

    private WorkVerifyAcceptance() {}

    /**
     * Whether this unverified result goes on with nobody asked: the profile runs verify by itself ({@code auto}) and
     * the item itself binds no check command. The item's own commands decide, never the reported reason alone, so a
     * worker that says "no checks" about an item that has some still opens the gate.
     */
    public static boolean skips(WorkItemEvent item) {
        WorkExecution execution = item.progress().execution();
        return "verify".equals(item.phase()) && "auto".equals(item.policy().effective().get(WorkPolicy.Phase.VERIFY))
                && item.preparation() != null && item.preparation().verifyCommands().isEmpty()
                && execution != null && execution.verification() != null && WorkVerification.NO_CHECKS.equals(execution.verification().reason());
    }

    /** Verify is over for this build, as after a pass. The result stays UNVERIFIED, and no operator is named. */
    public static WorkItemEvent skip(WorkItemEvent item, java.time.Instant at) {
        if (!skips(item)) throw new IllegalStateException("Verify of " + item.workItemId() + " has checks, or a mode that asks a person, so it is not skipped");
        WorkProgress progress = item.progress().reserve(false).withExecution(item.progress().execution().accepted(WorkAcceptance.ofPolicy(at)));
        return WorkItemLifecycle.state(item, "awaiting_input", SKIPPED_REASON, SKIPPED_MILESTONE, item.gate(), progress);
    }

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
