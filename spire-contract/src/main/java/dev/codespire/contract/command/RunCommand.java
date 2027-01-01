package dev.codespire.contract.command;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import dev.codespire.contract.image.SealedImageRegistry;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.contract.work.CheckImage;
import dev.codespire.contract.work.HarnessPayer;

import java.util.List;
import java.util.Objects;

/**
 * Run dispatch. A SEPARATE hierarchy from {@code ActionCommand}, which declares {@code reviewId()}
 * as mandatory — a run has a {@code runId}, and a run id behind a method named {@code reviewId()}
 * is a name that lies. Rides {@code cs.run-commands}, keyed by {@code runId}.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = RunCommand.ExecuteRun.class, name = "ExecuteRun"),
        @JsonSubTypes.Type(value = RunCommand.ExecuteWorkRun.class, name = "ExecuteWorkRun"),
        @JsonSubTypes.Type(value = RunCommand.ExecuteWorkDraftRun.class, name = "ExecuteWorkDraftRun"),
        @JsonSubTypes.Type(value = RunCommand.ExecuteReviewRun.class, name = "ExecuteReviewRun"),
        @JsonSubTypes.Type(value = RunCommand.ExecuteUntrustedReviewRun.class, name = "ExecuteUntrustedReviewRun"),
        @JsonSubTypes.Type(value = RunCommand.PublishWorkRun.class, name = "PublishWorkRun"),
        @JsonSubTypes.Type(value = RunCommand.HoldWorkRun.class, name = "HoldWorkRun"),
        @JsonSubTypes.Type(value = RunCommand.CancelRun.class, name = "CancelRun"),
        @JsonSubTypes.Type(value = RunCommand.SteerRun.class, name = "SteerRun"),
        @JsonSubTypes.Type(value = RunCommand.VerifyWork.class, name = "VerifyWork")
})
public sealed interface RunCommand {

    String runId();

    /**
     * Opaque, KEK-encrypted machine-account SCM credential (ADR-038) — never the review bot's.
     * Base64 Tink ciphertext, packed by the orchestrator. Never logged.
     */
    default String scmCredential() {
        return null;
    }

    /** Opaque, KEK-encrypted harness credential (ADR-031). Never logged. */
    default String harnessCredential() {
        return null;
    }

    /**
     * The AAD both credentials are bound to: the run they were packed for, and which of the two
     * they are. Bound to the run rather than the workspace (the review path's choice) because a run
     * is the unit of dispatch here — a ciphertext lifted from one command cannot be replayed on
     * another run's command even within the same workspace. The two slots differ so an SCM token
     * cannot be presented where a harness key is expected.
     */
    static String scmCredentialAad(String runId) {
        return "run-scm:" + Objects.requireNonNull(runId, "runId");
    }

    static String harnessCredentialAad(String runId) {
        return "run-harness:" + Objects.requireNonNull(runId, "runId");
    }

    /**
     * One agent run.
     *
     * <p><b>Its {@code toString} redacts both credentials.</b> A record prints every component, and
     * {@code log.info("dispatching {}", command)} is the obvious line to write — the same leak
     * already closed on {@code HarnessInvocation} and {@code ContainerSpec}. These two are Tink
     * ciphertext rather than plaintext, so a leak is not immediately usable, but a ciphertext in a
     * log is still a credential in a log: it survives key rotation, it is attacker-collectable, and
     * the whole point of the KEK boundary is that the ciphertext never leaves the paths that need it.
     *
     * @param existingBranch whether this run pushes to a branch that already exists — a pull
     *     request's own source branch, under ADR-040. False means the M0 rule: the publisher
     *     pushes only inside the factory's {@code spire/} namespace and never to the branch it
     *     forked from. The flag is explicit rather than inferred from {@code branch.equals}
     *     {@code (baseBranch)}, because an inference is a default and a default is what a bug
     *     reaches by accident.
     * @param protectedBranch the pull request's DESTINATION branch, which the publisher refuses
     *     as a push target in every mode. A name rather than a rule, because the publisher holds
     *     a write credential and under ADR-039 may make no API call to discover it — and a
     *     deployment whose trunk is {@code develop} is covered by no convention list it could
     *     hold. Empty when the run is not pushing to an existing branch, except on a harness review run, which
     *     pushes nothing and names its pull request's target branch so init keeps it under refs/spire-base.
     * @param payer the pool member {@code harnessCredential} came from, returned on {@code RunStarted}. Null from an
     *     orchestrator that does not name it.
     */
    record ExecuteRun(String runId, RepoRef repo, String remoteUri,
                      String baseBranch, String baseCommit, String branch,
                      String prompt, String harness, String model, String agentImage,
                      List<String> protectedPaths, long maxWallClockSeconds,
                      String scmCredential, String harnessCredential,
                      boolean existingBranch, String protectedBranch,
                      String reasoningEffort, boolean harnessSignIn,
                      String startFromRunId, String startFromHead,
                      dev.codespire.contract.work.AgentInternet agentInternet, HarnessPayer payer) implements RunCommand {

        /** A command that does not name its payer. One already on the bus decodes the same way. */
        public ExecuteRun(String runId, RepoRef repo, String remoteUri,
                          String baseBranch, String baseCommit, String branch,
                          String prompt, String harness, String model, String agentImage,
                          List<String> protectedPaths, long maxWallClockSeconds,
                          String scmCredential, String harnessCredential,
                          boolean existingBranch, String protectedBranch,
                          String reasoningEffort, boolean harnessSignIn,
                          String startFromRunId, String startFromHead,
                          dev.codespire.contract.work.AgentInternet agentInternet) {
            this(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential,
                    harnessCredential, existingBranch, protectedBranch, reasoningEffort, harnessSignIn,
                    startFromRunId, startFromHead, agentInternet, null);
        }

        /**
         * Every caller written before a build could start from a checkpoint starts from its base (M4 retry
         * build). A run already on the bus decodes with both null, which is what every such run did.
         */
        public ExecuteRun(String runId, RepoRef repo, String remoteUri,
                          String baseBranch, String baseCommit, String branch,
                          String prompt, String harness, String model, String agentImage,
                          List<String> protectedPaths, long maxWallClockSeconds,
                          String scmCredential, String harnessCredential,
                          boolean existingBranch, String protectedBranch,
                          String reasoningEffort, boolean harnessSignIn) {
            this(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential,
                    harnessCredential, existingBranch, protectedBranch, reasoningEffort, harnessSignIn, null, null, null);
        }

        // Every call site that predates ADR-040 keeps working and keeps the M0 rule — the
        // additive treatment the other wire records take. A run already on the bus reads as
        // namespace-mode, which is what every such run was.
        public ExecuteRun(String runId, RepoRef repo, String remoteUri,
                          String baseBranch, String baseCommit, String branch,
                          String prompt, String harness, String model, String agentImage,
                          List<String> protectedPaths, long maxWallClockSeconds,
                          String scmCredential, String harnessCredential) {
            this(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential,
                    harnessCredential, false, "", null, false, null, null, null);
        }

        /**
         * Every caller written before thinking levels existed runs at the model's own default (M3.5 part M).
         * A run already on the bus decodes with a null level, which is what every such run was.
         */
        public ExecuteRun(String runId, RepoRef repo, String remoteUri,
                          String baseBranch, String baseCommit, String branch,
                          String prompt, String harness, String model, String agentImage,
                          List<String> protectedPaths, long maxWallClockSeconds,
                          String scmCredential, String harnessCredential,
                          boolean existingBranch, String protectedBranch) {
            this(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential,
                    harnessCredential, existingBranch, protectedBranch, null, false, null, null, null);
        }

        /** Every caller written before subscriptions existed passes an API key (M3.5 part F). */
        public ExecuteRun(String runId, RepoRef repo, String remoteUri,
                          String baseBranch, String baseCommit, String branch,
                          String prompt, String harness, String model, String agentImage,
                          List<String> protectedPaths, long maxWallClockSeconds,
                          String scmCredential, String harnessCredential,
                          boolean existingBranch, String protectedBranch, String reasoningEffort) {
            this(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential,
                    harnessCredential, existingBranch, protectedBranch, reasoningEffort, false, null, null, null);
        }

        public ExecuteRun {
            // The vendor CLI does not check this (measured 2026-09-22: a nonsense level is echoed back and
            // sent on), and it reaches a shell line in the agent container. So its shape is fixed here,
            // once, before anything downstream can quote it wrongly.
            reasoningEffort = dev.codespire.contract.work.ThinkingLevel.normalise(reasoningEffort);
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(repo, "repo");
            // The clone URL cannot be derived from RepoRef: that is (workspace, slug) with no host,
            // and a self-hosted GitLab or Bitbucket DC has its own base URL. The orchestrator knows
            // which provider instance this repository belongs to; this call site does not.
            Objects.requireNonNull(remoteUri, "remoteUri");
            // Two different branches, and conflating them is a real hazard: baseBranch is what the
            // publisher CLONES (the target the work is based on) and branch is what it PUSHES to.
            // One name for both would make the factory push onto the branch it forked from.
            Objects.requireNonNull(baseBranch, "baseBranch");
            Objects.requireNonNull(baseCommit, "baseCommit");
            Objects.requireNonNull(branch, "branch");
            Objects.requireNonNull(prompt, "prompt");
            protectedPaths = List.copyOf(Objects.requireNonNull(protectedPaths, "protectedPaths"));
            if (maxWallClockSeconds <= 0) {
                throw new IllegalArgumentException(
                        "a run needs a wall clock; unlimited is not a limit: " + maxWallClockSeconds);
            }
            protectedBranch = protectedBranch == null ? "" : protectedBranch;
            // Both or neither: a run id without its head would start from whatever that run last wrote.
            WorkCommandRules.requireWholeStart(startFromRunId, startFromHead);
            // Refused HERE rather than left to the publisher. The publisher does refuse it, and
            // that refusal is the floor -- but it fires inside a container after an image pull
            // and a clone, and reports as a misconfigured publisher rather than as a command that
            // should never have been sent.
            if (existingBranch && protectedBranch.isBlank()) {
                throw new IllegalArgumentException("a run pushing to an existing branch must name "
                        + "the pull request's destination branch, which it may never push to");
            }
            // The other half of what the publisher checks, refused here for the same reason.
            if (existingBranch && branch.equals(protectedBranch.strip())) {
                throw new IllegalArgumentException("a fix is pushed to a pull request's SOURCE "
                        + "branch, and this run names its destination: " + branch);
            }
        }

        /** Whether this run pushes to a branch that already exists (ADR-040). */
        public boolean pushesToAnExistingBranch() {
            return existingBranch;
        }

        /**
         * The same run, pushing to an existing branch whose pull request targets {@code destination}.
         *
         * <p>A wither rather than a longer constructor at each call site, because adding a component
         * to a wire record keeps every shorter constructor valid — so a rebuild site still compiles
         * while quietly losing the new value. Enumerating the components once, here, is what this
         * repository does instead.
         */
        public ExecuteRun onExistingBranch(String destination) {
            return new ExecuteRun(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt,
                    harness, model, agentImage, protectedPaths, maxWallClockSeconds, scmCredential,
                    harnessCredential, true, destination, reasoningEffort, harnessSignIn, startFromRunId, startFromHead, agentInternet, payer);
        }

        /** The same run at a chosen thinking level, a wither for the reason {@link #onExistingBranch} gives. */
        public ExecuteRun atEffort(String level) {
            return new ExecuteRun(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt,
                    harness, model, agentImage, protectedPaths, maxWallClockSeconds, scmCredential,
                    harnessCredential, existingBranch, protectedBranch, level, harnessSignIn, startFromRunId, startFromHead, agentInternet, payer);
        }

        /**
         * The same run, where {@code harnessCredential} is a sealed sign-in file rather than an API key
         * (M3.5 part F). The worker needs to know which, because the two are handed to the harness
         * differently — and guessing from the bytes is how a key ends up written as a file.
         */
        public ExecuteRun paidBySignIn() {
            return new ExecuteRun(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt,
                    harness, model, agentImage, protectedPaths, maxWallClockSeconds, scmCredential,
                    harnessCredential, existingBranch, protectedBranch, reasoningEffort, true, startFromRunId, startFromHead, agentInternet, payer);
        }

        /** The same run, starting from another held run's checkpoint instead of the base (M4 retry build). */
        public ExecuteRun fromCheckpoint(String previousRunId, String head) {
            return new ExecuteRun(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential, harnessCredential,
                    existingBranch, protectedBranch, reasoningEffort, harnessSignIn, previousRunId, head, agentInternet, payer);
        }

        /**
         * The same run from the base after all, with {@code note} added to its prompt. A retry whose checkpoint
         * cannot be read falls back to the base; its prompt was written to say it continues from the previous
         * commits, so the agent must be told otherwise (review of PR #184).
         */
        public ExecuteRun fromBaseInstead(String note) {
            return new ExecuteRun(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt + note, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential, harnessCredential,
                    existingBranch, protectedBranch, reasoningEffort, harnessSignIn, null, null, agentInternet, payer);
        }

        /** The same run with the repository's internet setting; null runs as installed. */
        public ExecuteRun withAgentInternet(dev.codespire.contract.work.AgentInternet setting) {
            return new ExecuteRun(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential, harnessCredential,
                    existingBranch, protectedBranch, reasoningEffort, harnessSignIn, startFromRunId, startFromHead, setting, payer);
        }

        /** The same run, naming the pool member that pays for it. */
        public ExecuteRun paidWith(HarnessPayer member) {
            return new ExecuteRun(runId, repo, remoteUri, baseBranch, baseCommit, branch, prompt, harness, model,
                    agentImage, protectedPaths, maxWallClockSeconds, scmCredential, harnessCredential,
                    existingBranch, protectedBranch, reasoningEffort, harnessSignIn, startFromRunId, startFromHead,
                    agentInternet, member);
        }

        @Override
        public String toString() {
            return "ExecuteRun[runId=" + runId
                    + ", repo=" + repo.full()
                    + ", remoteUri=" + remoteUri
                    + ", baseCommit=" + baseCommit
                    + ", baseBranch=" + baseBranch
                    + ", branch=" + branch
                    + ", harness=" + harness
                    + ", model=" + model
                    + ", agentImage=" + agentImage
                    + ", protectedPaths=" + protectedPaths
                    + ", maxWallClockSeconds=" + maxWallClockSeconds
                    + ", existingBranch=" + existingBranch
                    + ", harnessSignIn=" + harnessSignIn
                    + ", protectedBranch=" + protectedBranch
                    + ", reasoningEffort=" + reasoningEffort
                    + ", startFromRunId=" + startFromRunId + ", agentInternet=" + agentInternet
                    + ", payer=" + payer
                    + ", promptChars=" + prompt.length()
                    + ", scmCredential=" + (scmCredential == null ? "absent" : "***")
                    + ", harnessCredential=" + (harnessCredential == null ? "absent" : "***") + "]";
        }
    }

    /**
     * A distinct discriminator prevents an old worker from treating a held build as an automatic push.
     *
     * <p>{@code mergedBaseTip} is a land fix's pull request base as the orchestrator read it (M4 slice 7a), null for
     * every other build. The held build gates the base merge before any permit exists, so it excuses the same tip the
     * permit will; like the permit's, it never comes from the workspace.
     *
     * <p>{@code checkpointRequired} is a later plan step's start (M4 slice 3, A2, decision 11): the checkpoint it names
     * must be read, and the worker fails the step with {@code CHECKPOINT_MISSING} rather than starting from the base.
     * {@code emptyAllowed} says a plan step may finish with no commit (decision 14). Both are false for every other build,
     * and for a command decoded from before they existed.
     *
     * <p>{@code store} is where this build is to be kept, and {@code startStore} is where the build it starts from is
     * kept. They differ after the setting was changed. Null means the worker's disk, also in an older command.
     *
     * <p>{@code dispatchedAt} says which send this is, as the row of the run has it: the same run is sent again after a worker
     * gave it back. Null in an older command.
     */
    record ExecuteWorkRun(String runId,ExecuteRun execution,dev.codespire.contract.work.WorkRunBinding work,
                          String mergedBaseTip,boolean checkpointRequired,boolean emptyAllowed,
                          SealedBuildStore store,SealedBuildStore startStore,java.time.Instant dispatchedAt) implements RunCommand {
        static final String ITEM_BRANCH_PREFIX="spire/work-";
        /** Every build written before plan steps (M4 slice 3) starts where its command says and may not finish empty. */
        public ExecuteWorkRun(String runId,ExecuteRun execution,dev.codespire.contract.work.WorkRunBinding work,String mergedBaseTip) {
            this(runId,execution,work,mergedBaseTip,false,false);
        }
        /** Every build written before a build store could be selected: it is kept on the worker's disk, and so is its start. */
        public ExecuteWorkRun(String runId,ExecuteRun execution,dev.codespire.contract.work.WorkRunBinding work,
                              String mergedBaseTip,boolean checkpointRequired,boolean emptyAllowed) {
            this(runId,execution,work,mergedBaseTip,checkpointRequired,emptyAllowed,null,null,null);
        }
        public ExecuteWorkRun(ExecuteRun execution,dev.codespire.contract.work.WorkRunBinding work) {
            this(execution.runId(),execution,work,null);
        }
        /** Every build written before a land fix could merge its base. One already on the bus decodes with no tip. */
        public ExecuteWorkRun(String runId,ExecuteRun execution,dev.codespire.contract.work.WorkRunBinding work) {
            this(runId,execution,work,null);
        }
        public ExecuteWorkRun {
            WorkCommandRules.requireBuild(runId,execution,work);
            WorkCommandRules.requireMergedBase(execution,mergedBaseTip);
            WorkCommandRules.requireStart(execution,checkpointRequired,startStore);
        }
        public ExecuteWorkRun withMergedBaseTip(String tip){return new ExecuteWorkRun(runId,execution,work,tip,checkpointRequired,emptyAllowed,store,startStore,dispatchedAt);}
        /**
         * The same build over another execution of the same run; the base tip and both step flags are the orchestrator's and
         * stay. An execution that starts from the base reads no checkpoint, so its start store goes.
         */
        public ExecuteWorkRun withExecution(ExecuteRun next){
            return new ExecuteWorkRun(runId,next,work,mergedBaseTip,checkpointRequired,emptyAllowed,store,next.startFromRunId()==null?null:startStore,dispatchedAt);
        }
        /** A later plan step's start, which must be read and is never replaced by the base (A2). */
        public ExecuteWorkRun requiringCheckpoint(){return new ExecuteWorkRun(runId,execution,work,mergedBaseTip,true,emptyAllowed,store,startStore,dispatchedAt);}
        /** A plan step, which may finish with no commit (decision 14). */
        public ExecuteWorkRun allowingEmpty(){return new ExecuteWorkRun(runId,execution,work,mergedBaseTip,checkpointRequired,true,store,startStore,dispatchedAt);}
        /** The build store that is selected now, null for the worker's disk. */
        public ExecuteWorkRun withStore(SealedBuildStore selected){return new ExecuteWorkRun(runId,execution,work,mergedBaseTip,checkpointRequired,emptyAllowed,selected,startStore,dispatchedAt);}
        /** The build store that holds the checkpoint this build starts from, null for the worker's disk. */
        public ExecuteWorkRun withStartStore(SealedBuildStore holder){return new ExecuteWorkRun(runId,execution,work,mergedBaseTip,checkpointRequired,emptyAllowed,store,holder,dispatchedAt);}
        /** The same build as it is sent now. */
        public ExecuteWorkRun sentAt(java.time.Instant now){return new ExecuteWorkRun(runId,execution,work,mergedBaseTip,checkpointRequired,emptyAllowed,store,startStore,now);}
        /** What a service may keep: a deleted build store must leave no copy of its keys behind. */
        public ExecuteWorkRun withoutStores(){return withStore(null).withStartStore(null);}
        @Override public String scmCredential(){return execution.scmCredential();}
        @Override public String harnessCredential(){return execution.harnessCredential();}
    }

    /**
     * A specification or plan run (M4 slice 3, ADR-049): a fresh clone of the base, read by the agent, and its
     * artifact handed back as {@code RunWorkArtifact}. Nothing is pushed. A distinct discriminator, for the reason
     * {@link ExecuteWorkRun} has one: an older worker must refuse it, never run it as a pushing {@link ExecuteRun}.
     *
     * <p>{@code execution.branch()} is the clone's local branch, {@code spire/draft-<attempt>}; it never reaches a
     * remote, and naming it after the attempt keeps it from ever looking like an item branch.
     */
    record ExecuteWorkDraftRun(String runId, ExecuteRun execution, dev.codespire.contract.work.WorkDraftBinding draft)
            implements RunCommand {
        public static final String DRAFT_BRANCH_PREFIX = "spire/draft-";
        public ExecuteWorkDraftRun {
            WorkCommandRules.requireDraft(runId, execution, draft);
        }
        @Override public String scmCredential(){return execution.scmCredential();}
        @Override public String harnessCredential(){return execution.harnessCredential();}
    }

    /**
     * A harness review run (harness reviews, step 4): a read-only clone of the pull request's head, read by the agent,
     * and its answer handed back as {@code RunReviewArtifact}. Nothing is pushed. It rides {@code cs.review-runs}, the
     * run-worker's review lane, so a review never waits behind a build.
     */
    record ExecuteReviewRun(String runId, ExecuteRun execution, dev.codespire.contract.review.ReviewRunBinding review,
                            dev.codespire.contract.review.HarnessReviewInputs inputs)
            implements RunCommand {
        public ExecuteReviewRun {
            WorkCommandRules.requireReview(runId, execution, review);
            // A step 5 command still in flight has no inputs member: it runs, and its agent finds /inputs empty.
            if (inputs == null) inputs = dev.codespire.contract.review.HarnessReviewInputs.NONE;
        }
        @Override public String scmCredential(){return execution.scmCredential();}
        @Override public String harnessCredential(){return execution.harnessCredential();}
    }

    /**
     * A harness review run of a fork pull request (harness reviews, step 8). The head is fetched from the base
     * repository's pull ref, {@code pullRef}, onto the local branch {@code spire/review-<pr>}, and the run is
     * untrusted: it has its own discriminator, so a worker built before this type existed refuses the command rather
     * than reading it as an {@link ExecuteReviewRun} and cloning the fork's branch name.
     */
    record ExecuteUntrustedReviewRun(String runId, ExecuteRun execution,
                                     dev.codespire.contract.review.ReviewRunBinding review,
                                     dev.codespire.contract.review.HarnessReviewInputs inputs, String pullRef)
            implements RunCommand {
        public ExecuteUntrustedReviewRun {
            // The checks of ExecuteReviewRun, by building one: a trusted and an untrusted review never drift apart.
            new ExecuteReviewRun(runId, execution, review, inputs);
            dev.codespire.contract.review.PullRefs.requireForkReview(pullRef, execution.branch(), review.prId());
            if (inputs == null) inputs = dev.codespire.contract.review.HarnessReviewInputs.NONE;
        }
        /** The same review as the unit build sees it: the shared build takes an {@link ExecuteReviewRun}. */
        public ExecuteReviewRun asReview(){return new ExecuteReviewRun(runId,execution,review,inputs);}
        @Override public String scmCredential(){return execution.scmCredential();}
        @Override public String harnessCredential(){return execution.harnessCredential();}
    }

    /** Resume only the trusted publisher, with the currently selected FACTORY credential. */
    record PublishWorkRun(String runId,dev.codespire.contract.work.WorkPublicationPermit permit,
                          String scmCredential,SealedBuildStore store) implements RunCommand {
        /** A publication of a build on the worker's disk. */
        public PublishWorkRun(String runId,dev.codespire.contract.work.WorkPublicationPermit permit,String scmCredential) {
            this(runId,permit,scmCredential,null);
        }
        public PublishWorkRun {
            WorkCommandRules.requirePublication(runId,permit,scmCredential);
        }
        @Override public String toString(){return "PublishWorkRun[runId="+runId+", permit="+permit+", scmCredential=***, store="+store+"]";}
        /** The same publication under a land fix's permit, enumerating the components once. */
        public PublishWorkRun withPermit(dev.codespire.contract.work.WorkPublicationPermit next){return new PublishWorkRun(runId,next,scmCredential,store);}
        /** The build store that holds the build, null for the worker's disk. */
        public PublishWorkRun withStore(SealedBuildStore holder){return new PublishWorkRun(runId,permit,scmCredential,holder);}
    }

    /** Irreversible for this build identity, including permits queued before human takeover. */
    record HoldWorkRun(String runId,dev.codespire.contract.work.WorkRunBinding work) implements RunCommand {
        public HoldWorkRun {
            if(runId==null || runId.isBlank())throw new IllegalArgumentException("A held run is required");
            Objects.requireNonNull(work,"A hold must bind the exact work generation and build");
        }
    }

    /**
     * Check a held build's checkpoint with the operator's commands (M4 verify). Rides the WORK topic: it
     * takes one of the worker's build slots like a build. It carries no credential: the worker reuses the
     * held build's own read credential, and the check containers receive none.
     *
     * <p>A check without tools is written exactly as before there were tools: its three last components are left out.
     *
     * @param timeoutSeconds not the limit of a check with tools: read {@link #limitSeconds()}
     * @param images   the image of each command, in the same order; empty when every check runs in the agent image
     * @param registry where the worker saves those images and pulls them from; null when there is none. Never stored
     * @param toolsTimeoutSeconds the limit of a check that {@link #forImageMakers()} sent; null in every other one
     */
    record VerifyWork(String runId, dev.codespire.contract.work.WorkRunBinding work, java.util.UUID attemptId, String head,
                      List<String> commands, long timeoutSeconds, SealedBuildStore store, java.time.Instant expiresAt,
                      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<CheckImage> images,
                      @JsonInclude(JsonInclude.Include.NON_NULL) SealedImageRegistry registry,
                      @JsonInclude(JsonInclude.Include.NON_NULL) Long toolsTimeoutSeconds) implements RunCommand {
        /** More than any run worker allows, so each one that reads only {@code timeoutSeconds} refuses before a container. */
        private static final long OVER_EVERY_MAXIMUM = Long.MAX_VALUE;

        /** A check of a build on the worker's disk, with no end of its own. */
        public VerifyWork(String runId, dev.codespire.contract.work.WorkRunBinding work, java.util.UUID attemptId, String head,
                          List<String> commands, long timeoutSeconds) {
            this(runId, work, attemptId, head, commands, timeoutSeconds, null, null);
        }

        /** For callers from before the tools. A rebuild uses the {@code with...} methods, or it loses the images. */
        public VerifyWork(String runId, dev.codespire.contract.work.WorkRunBinding work, java.util.UUID attemptId, String head,
                          List<String> commands, long timeoutSeconds, SealedBuildStore store, java.time.Instant expiresAt) {
            this(runId, work, attemptId, head, commands, timeoutSeconds, store, expiresAt, List.of(), null, null);
        }

        public VerifyWork {
            WorkCommandRules.requireVerify(runId, work, attemptId, head);
            commands = WorkCommandRules.commands(commands);
            WorkCommandRules.requireTime(timeoutSeconds);
            images = WorkCommandRules.checkImages(images, commands.size());
            if (toolsTimeoutSeconds != null) WorkCommandRules.requireTime(toolsTimeoutSeconds);
        }

        /** The time limit of the check. Nothing else may read {@code timeoutSeconds}. */
        public long limitSeconds() {
            return toolsTimeoutSeconds == null ? timeoutSeconds : toolsTimeoutSeconds;
        }

        /** A check with tools whose real limit was lost on the way, as in a row that an older run worker stored. */
        public boolean hasNoLimit() {
            return limitSeconds() == OVER_EVERY_MAXIMUM;
        }

        /**
         * The form in which a check with tools is sent, and the last change before that. A run worker of an older version can
         * get it after all, and it does not know of images: it would run the check in the agent image. It refuses this one,
         * because the time limit that it reads is over its maximum. A check without tools stays as it is.
         */
        public VerifyWork forImageMakers() {
            return hasTools() ? new VerifyWork(runId, work, attemptId, head, commands, OVER_EVERY_MAXIMUM, store, expiresAt, images,
                    registry, limitSeconds()) : this;
        }

        /** Whether a check has an image of its own. */
        public boolean hasTools() {
            return !images.isEmpty();
        }

        /** The build store that holds the build, null for the worker's disk. */
        public VerifyWork withStore(SealedBuildStore holder) {
            return new VerifyWork(runId, work, attemptId, head, commands, timeoutSeconds, holder, expiresAt, images, registry, toolsTimeoutSeconds);
        }

        /** When the orchestrator stops waiting for the check. Null from an older one: then the message's own time counts. */
        public VerifyWork endingAt(java.time.Instant end) {
            return new VerifyWork(runId, work, attemptId, head, commands, timeoutSeconds, store, end, images, registry, toolsTimeoutSeconds);
        }

        /** The image of each check, as the approval of the build named it. */
        public VerifyWork withImages(List<CheckImage> bound) {
            return new VerifyWork(runId, work, attemptId, head, commands, timeoutSeconds, store, expiresAt, bound, registry, toolsTimeoutSeconds);
        }

        /** The registry for the images of the checks, or null. */
        public VerifyWork withRegistry(SealedImageRegistry selected) {
            return new VerifyWork(runId, work, attemptId, head, commands, timeoutSeconds, store, expiresAt, images, selected, toolsTimeoutSeconds);
        }
    }

    record CancelRun(String runId, String reason) implements RunCommand {

        public CancelRun {
            Objects.requireNonNull(runId, "runId");
        }
    }

    /**
     * A new instruction for a run that is already going.
     *
     * <p>Capability-gated at the worker: a harness that does not declare {@code steer} must REFUSE
     * this visibly rather than drop it. A silent drop is the shape this project has already been
     * burned by — an operator who steers a run and sees nothing cannot tell "not supported" from
     * "the message was lost", and the second sends them looking for a broker fault that is not there.
     *
     * <p>The instruction is bounded for the same reason the prompt is: it rides every copy of the
     * command, the dead-letter row, and the transcript.
     */
    record SteerRun(String runId, String instruction) implements RunCommand {

        /** The same ceiling the dispatch prompt has, and for the same reasons. */
        public static final int MAX_INSTRUCTION_CHARS = 64 * 1024;

        public SteerRun {
            Objects.requireNonNull(runId, "runId");
            WorkCommandRules.requireInstruction(instruction);
        }
    }
}
