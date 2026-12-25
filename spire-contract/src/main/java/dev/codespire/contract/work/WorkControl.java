package dev.codespire.contract.work;

/** Recorded serving identities belong to the build, even after account rotation or a rename. */
public record WorkControl(String runId,WorkRunBinding build,String branch,String factoryActor,String reviewerActor,
                          String operator,String note,String observedHead,String trackerActor,Takeover takeover,
                          Long resumeBuildGeneration,String resumeCheckpointRun) {
    /** Only the verified login and the adapter's description belong in the decision. */
    public record Takeover(String login,String action) {}

    public WorkControl(String runId,WorkRunBinding build,String branch,String factoryActor,String reviewerActor,
                       String operator,String note,String observedHead,String trackerActor) {
        this(runId,build,branch,factoryActor,reviewerActor,operator,note,observedHead,trackerActor,null,null,null);
    }

    /** Pin a pending build through an approval gate and any wait for a slot. A null run means the prepared base. */
    public WorkControl withBuildStart(long generation, String checkpointRun) {
        return new WorkControl(runId,build,branch,factoryActor,reviewerActor,operator,note,observedHead,trackerActor,
                takeover,generation,checkpointRun);
    }

    public WorkControl(String runId,WorkRunBinding build,String branch,String factoryActor,String reviewerActor,String operator,String note,String observedHead) {
        this(runId,build,branch,factoryActor,reviewerActor,operator,note,observedHead,null);
    }
    public WorkControl action(String subject,String decisionNote,String head) {
        return new WorkControl(runId,build,branch,factoryActor,reviewerActor,subject,decisionNote,head,trackerActor);
    }
    public WorkControl withTakeover(Takeover cause) {
        return new WorkControl(runId,build,branch,factoryActor,reviewerActor,operator,note,observedHead,trackerActor,cause,
                resumeBuildGeneration,resumeCheckpointRun);
    }
    public boolean machine(String actor) {
        return actor!=null && !actor.isBlank() && (actor.equals(factoryActor) || actor.equals(reviewerActor));
    }
    public boolean trackerMachine(String actor) {return actor!=null && !actor.isBlank() && actor.equals(trackerActor);}
}
