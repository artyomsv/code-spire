package dev.codespire.contract.work;

import dev.codespire.contract.scm.PullRequestRef;
import java.util.Objects;
import java.util.UUID;

/**
 * Evidence attached to the aggregate's phase result; it contains references, never artifact bodies.
 *
 * <p>{@code verification} is the M4 result and is null in every execution stored before it; such an
 * execution keeps its bare {@code verificationAttempt}, which delivery no longer accepts on its own.
 * {@code landing} is the merge of this execution's pull request (M4 land) and is null until it lands.
 * {@code acceptance} is the decision, a person's or the policy's, to go on with an UNVERIFIED result (ADR-046, amended 2026-12-20); it is
 * null on every other execution, and a new verification removes it.
 */
public record WorkExecution(String runId,WorkRunBinding build,String head,UUID verificationAttempt,
                            WorkVerification verification,PullRequestRef pullRequest,String reviewId,WorkLanding landing,
                            WorkAcceptance acceptance) {
    /** Every execution recorded before an unverified result could be accepted carried no acceptance. */
    public WorkExecution(String runId,WorkRunBinding build,String head,UUID verificationAttempt,WorkVerification verification,PullRequestRef pullRequest,String reviewId,WorkLanding landing) {
        this(runId,build,head,verificationAttempt,verification,pullRequest,reviewId,landing,null);
    }
    /** Every execution recorded before M4 land carried no landing. */
    public WorkExecution(String runId,WorkRunBinding build,String head,UUID verificationAttempt,WorkVerification verification,PullRequestRef pullRequest,String reviewId) {
        this(runId,build,head,verificationAttempt,verification,pullRequest,reviewId,null,null);
    }
    /** Every execution recorded before M4 carried an attempt id only. */
    public WorkExecution(String runId,WorkRunBinding build,String head,UUID verificationAttempt,PullRequestRef pullRequest,String reviewId) {
        this(runId,build,head,verificationAttempt,null,pullRequest,reviewId,null,null);
    }
    public WorkExecution {
        if(runId==null || runId.isBlank())throw new IllegalArgumentException("A work execution needs its run");
        Objects.requireNonNull(build,"build");
        if(head==null || !head.matches("[0-9a-f]{40}"))throw new IllegalArgumentException("A work execution needs its full checkpoint head");
        if(reviewId!=null && reviewId.isBlank())throw new IllegalArgumentException("A review reference cannot be blank");
        if(verification!=null && (!verification.attemptId().equals(verificationAttempt) || !verification.head().equals(head)))
            throw new IllegalArgumentException("A verification must name this execution's attempt and head");
        if(landing!=null && (pullRequest==null || landing.pullRequest().number()!=pullRequest.number()))
            throw new IllegalArgumentException("A landing must name this execution's pull request");
        if(acceptance!=null && (verification==null || !verification.acceptable()))
            throw new IllegalArgumentException("Only an unverified result whose checks did not run can be accepted");
        if(acceptance!=null && acceptance.byPolicy() && !WorkVerification.NO_CHECKS.equals(verification.reason()))
            throw new IllegalArgumentException("Without a person, only a build with no check commands goes on unverified");
    }
    /** Stored history and TEST-only drivers before M4: an attempt with no outcome. Delivery refuses it. */
    public WorkExecution verified(UUID attempt) {return new WorkExecution(runId,build,head,Objects.requireNonNull(attempt),null,pullRequest,reviewId,landing,null);}
    public WorkExecution verified(WorkVerification result) {
        Objects.requireNonNull(result);
        if(!result.head().equals(head))throw new IllegalArgumentException("A verification of another head cannot verify this build");
        return new WorkExecution(runId,build,head,result.attemptId(),result,pullRequest,reviewId,landing,null);
    }
    /** A person, or the policy, accepted this execution's unverified result. The result itself does not change. */
    public WorkExecution accepted(WorkAcceptance value) {return new WorkExecution(runId,build,head,verificationAttempt,verification,pullRequest,reviewId,landing,Objects.requireNonNull(value));}
    /**
     * Whether this execution may complete a step and be delivered: its checks passed, or they did not run and a person
     * or the policy accepted that. A bare attempt id from history written before M4, and a failed result, never may.
     */
    public boolean deliverable() {
        return verificationAttempt!=null && verification!=null && verification.attemptId().equals(verificationAttempt)
                && (verification.passed() || acceptance!=null);
    }
    public WorkExecution delivered(PullRequestRef ref) {return new WorkExecution(runId,build,head,verificationAttempt,verification,Objects.requireNonNull(ref),reviewId,landing,acceptance);}
    public WorkExecution reviewed(String id) {return new WorkExecution(runId,build,head,verificationAttempt,verification,pullRequest,Objects.requireNonNull(id),landing,acceptance);}
    public WorkExecution landed(WorkLanding value) {return new WorkExecution(runId,build,head,verificationAttempt,verification,pullRequest,reviewId,Objects.requireNonNull(value),acceptance);}
}
