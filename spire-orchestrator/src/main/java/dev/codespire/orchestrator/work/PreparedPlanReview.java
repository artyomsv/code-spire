package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;

/**
 * Whether a prepared plan waits for a person although the policy would accept it (artyomsv/code-spire#629): a plan whose
 * steps were not read, or one that {@link PlanReview} flags, such as a step that names a protected path. Even under
 * {@code plan: auto} such a plan opens the plan gate.
 */
final class PreparedPlanReview {
    private PreparedPlanReview() {}

    /**
     * @param next the item about to accept its next artifact
     * @param planApproved whether a person approved this plan in this decision; intake or specification approval never
     *     answers the plan gate
     * @param evidence the digest-checked artifacts already read outside the item lock, on resume and readmission too
     */
    static boolean needsPerson(WorkItemEvent next, boolean planApproved, WorkArtifacts.Evidence evidence) {
        if (!"plan".equals(next.phase()) || planApproved) return false;
        if (next.draft() != null && !next.draft().planApproved()) return true;
        return evidence.steps().isEmpty() || !PlanReview.inspect(next, evidence.steps()).findings().isEmpty();
    }
}
