package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunIds;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.buildstore.SealedBuildStores;
import dev.codespire.orchestrator.work.PromptPaths;
import dev.codespire.orchestrator.work.WorkArtifacts;
import dev.codespire.orchestrator.work.WorkStepAssembly;
import dev.codespire.orchestrator.work.WorkSourceRegistry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.util.*;

/** Reuses M2 input validation, explicit machine identity, credential pool, pricing and deployment caps. */
@ApplicationScoped
public class WorkRunAssembly {
    @Inject FactoryConfig config;
    @Inject RunFunding funding;
    @Inject RunCredentials credentials;
    @Inject dev.codespire.orchestrator.work.WorkVerifyHistory verifyHistory;
    @Inject dev.codespire.orchestrator.work.WorkStepAssembly steps;
    @Inject SealedBuildStores stores;
    /** @param store the build store that is selected, or null for disk. It is not on the command when its keys cannot be read. */
    public record Prepared(RunCommand.ExecuteWorkRun command,FactoryRunProjection.QueuedRun row,SealedBuildStores.Selected store) {}

    /**
     * Refuses a preparation whose build prompt a dispatch would refuse. Pass {@link #composedTask}: the restrictions every
     * build is given come first, so the tickets alone fitting proves nothing.
     */
    public void validate(WorkSourceRegistry.Source source,dev.codespire.contract.work.WorkPreparation preparation,String prompt) {
        parse(source,preparation,prompt,"work-validation");
    }

    /** A composed or supplied single-step build's whole prompt: the item's restrictions, then the task. */
    public static String composedTask(WorkItemEvent item, WorkArtifacts.Evidence evidence) {
        return composedTask(item.policy(), evidence);
    }

    /** The same prompt under {@code policy}: a registration checks it with the policy it is about to store. */
    public static String composedTask(dev.codespire.contract.work.WorkPolicy.Selection policy, WorkArtifacts.Evidence evidence) {
        return PromptPaths.forPolicy(policy).build() + composedPrompt(evidence);
    }
    private static String composedPrompt(WorkArtifacts.Evidence evidence) {
        if(evidence.failure()!=null || evidence.specification()==null || evidence.instruction()==null)
            throw new IllegalArgumentException("Validated tracker artifacts are required");
        return "Implement this one prepared task.\n\nSpecification:\n"+evidence.specification()+"\n\nSingle plan step:\n"+evidence.instruction();
    }

    private static String otherBuild(WorkItemEvent item, WorkArtifacts.Evidence evidence,
                                     dev.codespire.orchestrator.work.WorkLandFixes.Fix fix) {
        if (fix == null || item.steps() == null) return composedTask(item, evidence);
        return PromptPaths.forItem(item).build() + WorkStepAssembly.landFixPrompt(evidence, item.steps());
    }

    private DispatchRequestParser.Parsed parse(WorkSourceRegistry.Source source,dev.codespire.contract.work.WorkPreparation preparation,
                                               String prompt,String subject) {
        return DispatchRequestParser.parse(new RunResource.DispatchRequest(source.repository().workspace(),source.repository().slug(),source.scm().providerType(),
                preparation.baseBranch(),preparation.baseCommit(),prompt,preparation.harness(),preparation.model(),subject,null,source.repositoryId()),config);
    }
    /** Caller holds registry and item locks. This method performs local reads and encryption, no network calls. */
    public Prepared assemble(Connection c,WorkSourceRegistry.Source source,WorkItemEvent item,WorkArtifacts.Evidence evidence) throws SQLException {
        return assemble(c,source,item,evidence,null);
    }
    /**
     * @param fix the land fix this build is (M4 land, spec §7.5, A7), or null. A fix goes through every check an ordinary
     *     build does; it clones the item branch at the approved head from the forge, pushes to that existing branch, never
     *     resumes a checkpoint, and is told what land refused.
     */
    public Prepared assemble(Connection c,WorkSourceRegistry.Source source,WorkItemEvent item,WorkArtifacts.Evidence evidence,
                             dev.codespire.orchestrator.work.WorkLandFixes.Fix fix) throws SQLException {
        HarnessRefusals.refuseReviewOnlyBuild(item.preparation().harness());
        String subject="work-"+item.progress().attemptId();
        // A plan step (M4 slice 3) builds its own prompt and start; a land fix after the plan is no step (decision 12),
        // and is told which steps were delivered, never given step 1 as a single-step task.
        WorkStepAssembly.Step step = fix == null && WorkStepAssembly.buildsStep(item) ? steps.step(c, item, evidence) : null;
        String task = step == null ? otherBuild(item, evidence, fix) : step.prompt();
        DispatchRequestParser.Parsed in = parse(source, item.preparation(), task, subject);
        // How the APPROVED preparation pays — not the build setup now, which may have changed since.
        boolean subscription=dev.codespire.contract.work.PayWith.SUBSCRIPTION.equals(item.preparation().payWith());
        var account=funding.account(c,source.repositoryId());
        // The model, the image, the price list, the spend gate and the seat or key, asked as a draft run asks them (RunFunding).
        // Every build of the item, a plan step, a retry and a fix included, runs in the image its approval bound.
        RunFunding.Funded funded=funding.fund(new RunFunding.Choice(in.harness(),in.model(),item.preparation().effort(),subscription,
                item.preparation().toolchain()),item.workItemId());
        String id=RunIds.of(source.scm(),in.workspace(),in.slug(),subject,1),branch=fix==null?DispatchRequestParser.RUN_BRANCH_PREFIX+subject:fix.branch();
        String baseBranch=fix==null?in.baseBranch():fix.branch(),baseCommit=fix==null?in.baseCommit():fix.approvedHead();
        long wall=Math.min(config.wallClockSeconds(),Math.subtractExact(item.policy().limits().maxWallClockSeconds(),item.progress().wallSeconds()));
        // A retried build (M4): the failure goes in its prompt, and it continues from the failed checkpoint unless that could not be read.
        // Inside a land fix only that fix's own verify counts; a failure from before the pull request was opened is history.
        java.util.Optional<dev.codespire.orchestrator.work.WorkVerifyHistory.Previous> previous=verifyHistory.lastNotPassed(c,item.workItemId(),item.generation())
                .filter(p->fix==null || fix.runs().contains(p.runId()));
        String prompt=step!=null?in.prompt():fix==null
                ?in.prompt()+previous.map(p->dev.codespire.orchestrator.work.WorkVerifyHistory.promptSection(p.verification())).orElse("")
                :in.prompt()+dev.codespire.orchestrator.work.WorkLandFixes.promptSection(fix)
                        +previous.map(p->dev.codespire.orchestrator.work.WorkVerifyHistory.landFixPromptSection(p.verification())).orElse("");
        RunCommand.ExecuteRun command=new RunCommand.ExecuteRun(id,source.repository(),FactoryCloneUrls.cloneUrl(source.scm(),account.baseUrl(),source.repository()),
                // The image the checked list was read from, not the tag, which may name another by now.
                baseBranch,baseCommit,branch,prompt,in.harness(),in.model(),funded.image(),
                item.policy().limits().protectedPaths().stream().sorted().toList(),wall,
                credentials.packScm(id,account.botUsername(),account.secret()),credentials.packHarness(id,funded.handedOver()))
                // The level the approved binding hashed, so the build runs at what was approved (M3.5 part M).
                // The internet setting is the approved one too, not the repository's now.
                .atEffort(item.preparation().effort()).withAgentInternet(item.preparation().agentInternet())
                .paidWith(funded.member().payer());
        if(subscription)command=command.paidBySignIn();
        if(fix!=null)command=command.onExistingBranch(fix.baseBranch());
        var resumable=previous.filter(p->fix==null && step==null && dev.codespire.orchestrator.work.WorkVerifyHistory.checkpointReadable(p.verification()));
        if(resumable.isPresent())command=command.fromCheckpoint(resumable.orElseThrow().runId(),resumable.orElseThrow().head());
        if(step!=null && step.start().fromRunId()!=null)command=command.fromCheckpoint(step.start().fromRunId(),step.start().fromHead());
        var held=new RunCommand.ExecuteWorkRun(command,new dev.codespire.contract.work.WorkRunBinding(
                item.workItemId(),item.generation(),item.progress().attemptId(),item.preparation().binding()));
        // The base tip the land effect read, never the workspace's: the held gate excuses only what that base brought.
        if(fix!=null && fix.baseTip()!=null)held=held.withMergedBaseTip(fix.baseTip());
        var row=new FactoryRunProjection.QueuedRun(id,in.harness(),in.model(),baseBranch,baseCommit,branch,account.botUsername(),funded.member().id())
                .withCredentialVersion(funded.member().secretVersion());
        if(step!=null) {
            // Every plan step may finish empty (decision 14); one after a step that holds a bundle never falls back to the base (A2).
            held=held.allowingEmpty();
            if(step.start().required())held=held.requiringCheckpoint();
            row=row.atStep(step.index());
        }
        // Where the finished build is to go, and where the build it starts from is: that one may be in an earlier store.
        SealedBuildStores.Selected store=stores.selected(c,id).orElse(null);
        if(store!=null)held=held.withStore(store.sealed());
        if(held.execution().startFromRunId()!=null)held=held.withStartStore(stores.holding(c,held.execution().startFromRunId(),id).orElse(null));
        return new Prepared(held,subscription?row.paidBySubscription():row,store);
    }

}
