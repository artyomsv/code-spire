package dev.codespire.contract.work;

import java.time.Instant;
import java.util.UUID;

/**
 * Attempt identities and usage survive generation changes. A held slot is released by a durable decision.
 *
 * @param runs the builds of the plan
 * @param repairs the builds started to repair an open pull request (artyomsv/code-spire#767), also one that pushed nothing;
 *     0 on every event written before them, whose repairs are in {@code runs}
 */
public record WorkProgress(UUID attemptId, String attemptPhase, String attemptState, boolean reserved,
                           Instant startedAt, long runs, long steps, long wallSeconds, long costMillicents, long calls,boolean usageUnknown,
                           WorkExecution execution, long repairs) {
    /** The repairs that every item may have, whatever its plan used. An admin can grant more to one item. */
    public static final long REPAIRS_PER_ITEM = 15;
    /** The name of the repairs' limit, beside the names that the policy gives its own. */
    public static final String REPAIR_LIMIT = "maxRepairsPerItem";

    public WorkProgress(UUID attemptId,String attemptPhase,String attemptState,boolean reserved,Instant startedAt,
                        long runs,long steps,long wallSeconds,long costMillicents,long calls,boolean usageUnknown,WorkExecution execution) {
        this(attemptId,attemptPhase,attemptState,reserved,startedAt,runs,steps,wallSeconds,costMillicents,calls,usageUnknown,execution,0);
    }
    public WorkProgress(UUID attemptId,String attemptPhase,String attemptState,boolean reserved,Instant startedAt,
                        long runs,long steps,long wallSeconds,long costMillicents,long calls,boolean usageUnknown) {
        this(attemptId,attemptPhase,attemptState,reserved,startedAt,runs,steps,wallSeconds,costMillicents,calls,usageUnknown,null);
    }
    public WorkProgress(UUID attemptId,String attemptPhase,String attemptState,boolean reserved,Instant startedAt,
                        long runs,long steps,long wallSeconds,long costMillicents,long calls) {
        this(attemptId,attemptPhase,attemptState,reserved,startedAt,runs,steps,wallSeconds,costMillicents,calls,false);
    }
    public static WorkProgress empty() { return new WorkProgress(null,null,null,false,null,0,0,0,0,0); }
    public WorkProgress reserve(boolean value) { return new WorkProgress(attemptId,attemptPhase,attemptState,value,startedAt,runs,steps,wallSeconds,costMillicents,calls,usageUnknown,execution,repairs); }
    public WorkProgress unknownUsage() { return new WorkProgress(attemptId,attemptPhase,attemptState,reserved,startedAt,runs,steps,wallSeconds,costMillicents,calls,true,execution,repairs); }
    public WorkProgress withExecution(WorkExecution value) { return new WorkProgress(attemptId,attemptPhase,attemptState,reserved,startedAt,runs,steps,wallSeconds,costMillicents,calls,usageUnknown,value,repairs); }
    /** What was used, with no attempt and no execution: where a resumed item starts from. */
    public WorkProgress usageOnly() { return new WorkProgress(null,null,null,false,null,runs,steps,wallSeconds,costMillicents,calls,usageUnknown,null,repairs); }
    public WorkProgress start(UUID id,String phase,Instant now) {
        boolean build="build".equals(phase);
        return new WorkProgress(id,phase,"started",true,now,runs+(build?1:0),steps,wallSeconds,costMillicents,calls,usageUnknown,build?null:execution,repairs);
    }
    /** A phase of a land fix or a review fix: it keeps the pull request it changes, and its build is a repair, not a build of the plan. */
    public WorkProgress startKeepingExecution(UUID id,String phase,Instant now) {
        boolean build="build".equals(phase);
        return new WorkProgress(id,phase,"started",true,now,runs,steps,wallSeconds,costMillicents,calls,usageUnknown,execution,repairs+(build?1:0));
    }
    /** The first limit that refuses {@code phase} outside a repair, named as the policy names it; null while every one allows more. */
    public String limitReached(WorkPolicyLimits limits,String phase) {
        boolean build="build".equals(phase);
        if(usageUnknown)return "usage_unknown";
        if(build && runs>=limits.maxRunsPerItem())return "maxRunsPerItem";
        if(build && steps>=limits.maxStepsPerPlan())return "maxStepsPerPlan";
        return spentLimit(limits);
    }
    /**
     * The first limit that refuses another repair; null while every one allows it. A repair counts on its own number and is
     * no plan step, so neither the builds of the plan nor its steps refuse one. A maximum of 0 builds refuses every build.
     */
    public String repairLimitReached(WorkPolicyLimits limits,long maxRepairs) {
        if(usageUnknown)return "usage_unknown";
        if(limits.maxRunsPerItem()==0)return "maxRunsPerItem";
        return repairs>=maxRepairs?REPAIR_LIMIT:spentLimit(limits);
    }
    private String spentLimit(WorkPolicyLimits limits) {
        if(wallSeconds>=limits.maxWallClockSeconds())return "maxWallClockSeconds";
        if(costMillicents>=limits.maxCostMillicents())return "maxCostMillicents";
        if(calls>=limits.maxCallsPerItem())return "maxCallsPerItem";
        return null;
    }
    /** Release the interrupted attempt without claiming its result or charging another run. */
    public WorkProgress supersedeBuild() {
        return "build".equals(attemptPhase) ? supersedeAttempt() : this;
    }

    public WorkProgress supersedeAttempt() {
        if (!"started".equals(attemptState)) return this;
        return new WorkProgress(attemptId, attemptPhase, "superseded", false, startedAt, runs, steps,
                wallSeconds, costMillicents, calls, usageUnknown, execution, repairs);
    }

    public WorkProgress finish(long wall,long cost,long callCount) {
        if(wall<0 || cost<0 || callCount<0)throw new IllegalArgumentException("Usage cannot be negative");
        return new WorkProgress(attemptId,attemptPhase,"completed",false,startedAt,runs,steps,
                Math.addExact(wallSeconds,wall),Math.addExact(costMillicents,cost),Math.addExact(calls,callCount),usageUnknown,execution,repairs);
    }
    /** Late spend belongs to the item even when its original attempt can no longer advance it. */
    public WorkProgress account(long wall,long cost,long callCount) {
        if(wall<0 || cost<0 || callCount<0)throw new IllegalArgumentException("Usage cannot be negative");
        return new WorkProgress(attemptId,attemptPhase,attemptState,reserved,startedAt,runs,steps,
                Math.addExact(wallSeconds,wall),Math.addExact(costMillicents,cost),Math.addExact(calls,callCount),usageUnknown,execution,repairs);
    }
    /** A plan step completed (M4 slice 3, A11): steps count completions, so a retried step counts once. */
    public WorkProgress completeStep() { return withSteps(Math.addExact(steps,1)); }
    /**
     * The most steps a plan may have now (M4 slice 3, A8, A11): the step limit, the cursor's {@link WorkSteps#MAX_STEPS},
     * and the runs left, because every step builds in at least one run and a plan delivers only at its end, so a longer
     * plan would stop partway with its runs spent and nothing delivered. Never negative.
     */
    public long planStepBound(WorkPolicyLimits limits) {
        return Math.max(0,Math.min(Math.min(limits.maxStepsPerPlan(),WorkSteps.MAX_STEPS),limits.maxRunsPerItem()-runs));
    }
    /** Readmission starts the count again (decision 12). */
    public WorkProgress withSteps(long value) { return new WorkProgress(attemptId,attemptPhase,attemptState,reserved,startedAt,runs,value,wallSeconds,costMillicents,calls,usageUnknown,execution,repairs); }
    public boolean within(WorkPolicyLimits limits,String phase) {
        return limitReached(limits,phase)==null;
    }
}
