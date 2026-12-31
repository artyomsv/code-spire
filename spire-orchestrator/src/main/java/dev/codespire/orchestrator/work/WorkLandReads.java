package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.ActorDirectory;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.work.WorkLandDecision.Next;
import dev.codespire.orchestrator.work.WorkLandEffects.Effect;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * The forge reads around a landing (M4 land, spec §7.8): the pull request and the merger's handle, read through the
 * repository's FACTORY account, or its REVIEWER account when the factory is unavailable. A forge read never runs under
 * the item lock, so the land transitions read here first.
 */
@ApplicationScoped
public class WorkLandReads {
    private static final Logger LOG = Logger.getLogger(WorkLandReads.class);

    @Inject WorkItemStore store;
    @Inject WorkPreparationSweep branches;
    @Inject WorkReviewStatusReader statuses;
    @Inject dev.codespire.orchestrator.readmodel.ReviewFixFindings findings;
    @Inject WorkSourceRegistry sources;
    @Inject RepositoryAccounts accounts;
    @Inject ProviderClients clients;

    static boolean pendingMerge(java.sql.Connection c, WorkItemEvent item) throws java.sql.SQLException {
        try (var ps = c.prepareStatement("SELECT 1 FROM work_land_observation WHERE work_item_id=? AND generation=?")) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            try (var rows = ps.executeQuery()) { return rows.next(); }
        }
    }

    static boolean owned(WorkItemEvent item, WorkSourceRegistry.Source source) {
        var execution = item.progress().execution();
        if (execution == null || execution.pullRequest() == null || execution.landing() != null
                || item.control() == null || item.preparation() == null || item.control().branch() == null
                || item.control().branch().equals(item.preparation().baseBranch())) return false;
        var build = execution.build();
        String review = dev.codespire.contract.event.ReviewIds.reviewId(source.repository(), execution.pullRequest().number());
        return item.repositoryId().equals(source.repositoryId()) && item.workItemId().equals(build.workItemId())
                && build.generation() == item.generation() && item.preparation().binding().equals(build.preparationBinding())
                && build.equals(item.control().build()) && execution.runId().equals(item.control().runId())
                && (execution.reviewId() == null || review.equals(execution.reviewId()));
    }

    Next checking(Effect effect, LandState pr, WorkLandDecision.Methods methods) {
        return recheck(effect, WorkLandDecision.checking(pr, effect.approvedHead(), methods), pr);
    }

    /** After a definite refusal only a closure or a verified repair supersedes the forge refusal. */
    Next afterRefusal(Effect effect, LandState pr, PullRequestLander.MergeMethod method) {
        // The method was checked before the merge call (A5).
        var unchecked = new WorkLandDecision.Methods(new PullRequestLander.AllowedMethods(false, Set.of()), method);
        Next next = WorkLandDecision.checking(pr, effect.approvedHead(), unchecked);
        if (next instanceof Next.Fix || next instanceof Next.Closed) return recheck(effect, next, pr);
        return new Next.Hand("land_merge_refused");
    }

    /** Merge and repair require the prepared base branch. Merge also requires a proven head.
     * Continued land also binds merge and repair to the approved branches.
     * An unreadable branch returns null so the sweep retries the read before acting. */
    private Next recheck(Effect effect, Next next, LandState pr) {
        if (!(next instanceof Next.Merge || next instanceof Next.Fix)) return next;
        var history = store.history(effect.item());
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (!hasPreparedBase(item, pr)) return new Next.Hand("land_head_moved");
        if (!WorkContinuedLand.continued(history))
            return next instanceof Next.Merge && !proven(item, pr) ? new Next.Wait() : next;
        if (!WorkLandSweep.atAttempt(item, effect)) return new Next.Hand(WorkLandSweep.WORK_ITEM_CHANGED);
        String failure = next instanceof Next.Merge ? approvalFailure(item, pr) : targetFailure(item, pr);
        if (failure == null) return next;
        if ("land_read_failed".equals(failure)) return null;
        if ("land_checks_required".equals(failure)) return new Next.Wait();
        return new Next.Hand("land_head_moved");
    }

    /**
     * The one rule for a head that the factory did not verify, such as a person's commit: at least one check of the forge
     * must have succeeded on it. No checks, and checks that were only skipped, prove nothing about it.
     */
    private static boolean proven(WorkItemEvent item, LandState pr) {
        return verified(item) || pr.checks() != null && pr.checks().hasSuccess();
    }

    private static boolean hasPreparedBase(WorkItemEvent item, LandState pr) {
        return item.preparation() != null && pr.baseBranch() != null && !pr.baseBranch().isBlank()
                && pr.baseBranch().equals(item.preparation().baseBranch());
    }

    static boolean verified(WorkItemEvent item) {
        WorkExecution execution = item.progress().execution();
        return execution != null && execution.deliverable();
    }

    record AnswerRequirements(boolean continued, boolean replacement) {}

    /**
     * Why the open land gate cannot be approved now; null when the forge says nothing against it. It reads the forge, so
     * never call it under the item lock.
     */
    String answerFailure(WorkItemEvent item, WorkSourceRegistry.Source source, AnswerRequirements requirements) {
        boolean continued = requirements.continued();
        boolean replacement = requirements.replacement();
        if (!replacement && !continued && verified(item)) return null;
        WorkExecution execution = item.progress().execution();
        // A failed fix leaves its own run as the item's control, so an ordinary land is not asked for its ownership.
        if (continued ? !owned(item, source) : execution == null || execution.pullRequest() == null) return "land_read_failed";
        LandState pr = readPullRequest(item, execution.pullRequest().number());
        if (pr == null) return "land_read_failed";
        if (replacement && (!hasPreparedBase(item, pr) || pr.merged() || !"open".equals(pr.state()) || !execution.head().equals(pr.headSha())))
            return "land_head_moved";
        if (continued) return approvalFailure(item, pr);
        // The sweep has its own answer to an ended or moved pull request, and to checks that failed or still run.
        boolean settled = pr.checks() == null || pr.checks().state() == PullRequestLander.Checks.PASSED;
        boolean current = "open".equals(pr.state()) && execution.head().equals(pr.headSha());
        return current && settled && !proven(item, pr) ? "land_checks_required" : null;
    }

    String approvalFailure(WorkItemEvent item, PullRequestLander.LandState pr) {
        String failure = targetFailure(item, pr);
        if (failure != null) return failure;
        var checks = pr.checks();
        if (checks == null || checks.state() != PullRequestLander.Checks.PASSED || checks.done() != checks.total()
                || !proven(item, pr)) return "land_checks_required";
        return null;
    }

    private String targetFailure(WorkItemEvent item, PullRequestLander.LandState pr) {
        var execution = item.progress().execution();
        if (pr == null) return "land_read_failed";
        if (!execution.head().equals(pr.headSha())) return "land_head_moved";
        String tip;
        try {
            tip = branches.head(item, item.control().branch());
        } catch (RuntimeException unavailable) {
            return "land_read_failed";
        }
        if (tip == null || !tip.matches("[0-9a-f]{40}")) return "land_read_failed";
        if (!execution.head().equals(tip)) return "land_head_moved";
        return ResumeTargets.refusal(new ResumeTargets.Branch(item.control().branch(), tip),
                pr, item.preparation().baseBranch());
    }

    boolean reviewed(java.sql.Connection c, WorkItemEvent item) throws java.sql.SQLException {
        var execution = item.progress().execution();
        var posted = statuses.locked(c, item);
        if (posted.reason() != null || !posted.review().equals(execution.reviewId())
                || statuses.superseded(posted)) return false;
        var open = findings.read(c, posted.review(), statuses.ruleOf(item, posted.review()));
        return open.postedAt(execution.head(), posted.runToken()) && open.blocking().isEmpty();
    }

    /**
     * The pull request as GitHub reports it now; null when it cannot be read. The reader only reads, so the reviewer's
     * token is never asked to merge (code-quality review of the branch).
     */
    PullRequestLander.LandState readPullRequest(WorkItemEvent item,long pullRequest) {
        return readPullRequest(item,pullRequest,PullRequestLander::read);
    }
    /** The same without its checks, for a page only. */
    PullRequestLander.LandState readForDisplay(WorkItemEvent item,long pullRequest) {
        return readPullRequest(item,pullRequest,PullRequestLander::readForDisplay);
    }
    private interface PullRequestRead { LandState of(PullRequestLander reader,RepoRef repository,long pullRequest); }
    private LandState readPullRequest(WorkItemEvent item,long pullRequest,PullRequestRead read) {
        Optional<ScmProvider> account=readingAccount(item.repositoryId());
        if(account.isEmpty())return null;
        try {
            PullRequestLander reader=clients.pullRequestReader(account.orElseThrow());
            if(!reader.available())return null;
            return read.of(reader,sources.get(item.sourceId()).orElseThrow(NotFoundException::new).repository(),pullRequest);
        }catch(RuntimeException unreadable) {
            LOG.warnf("Work item %s: pull request #%d could not be read (%s)",item.workItemId(),pullRequest,WorkLandTarget.cause(unreadable));
            return null;
        }
    }
    /** Reconcile an old review repair against its destination before locking the item. */
    boolean reviewedHeadUnchanged(WorkItemEvent item, WorkSourceRegistry.Source source) {
        var execution = item.progress().execution();
        if (execution == null || execution.pullRequest() == null || item.control() == null
                || item.control().branch() == null || !item.repositoryId().equals(source.repositoryId())) return false;
        try {
            var account = readingAccount(item.repositoryId()).orElseThrow();
            return execution.head().equals(clients.diffSource(account).fetchBranchHead(source.repository(), item.control().branch()));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }


    /** One of the two is null. */
    record Head(Outcome refused,String sha) {}

    /** The head of the item's open pull request, for a new land decision. One that is merged or closed has nothing left to land. */
    Head pullRequestHead(WorkItemEvent item) {
        WorkExecution execution=item.progress().execution();
        if(execution==null || execution.pullRequest()==null)return new Head(new Outcome(409,"retry_land_unavailable",item),null);
        PullRequestLander.LandState pullRequest=readPullRequest(item,execution.pullRequest().number());
        if(pullRequest!=null && (pullRequest.merged() || "closed".equals(pullRequest.state())))
            return new Head(new Outcome(409,"retry_land_unavailable",item),null);
        if(pullRequest==null || !"open".equals(pullRequest.state()) || pullRequest.headSha()==null || pullRequest.headSha().isBlank())
            return new Head(new Outcome(503,"retry_land_head_unavailable",item),null);
        return new Head(null,pullRequest.headSha());
    }
    /** The merger's observed handle; null when neither account can say. */
    String mergerHandle(WorkItemEvent item,String providerUserId) {
        Optional<ScmProvider> account=readingAccount(item.repositoryId());
        if(account.isEmpty())return null;
        try {
            ActorDirectory.Result result=clients.actorDirectory(account.orElseThrow()).byId(providerUserId);
            boolean found=result.status()==ActorDirectory.Status.FOUND && result.actors().size()==1
                    && providerUserId.equals(result.actors().getFirst().providerUserId());
            return found?result.actors().getFirst().handle():null;
        }catch(RuntimeException unavailable) {
            LOG.warnf("Work item %s: the merger's handle could not be read (%s); the ticket names a person",item.workItemId(),WorkLandTarget.cause(unavailable));
            return null;
        }
    }
    /** The account that reads the pull request: FACTORY, else REVIEWER. Empty when the repository has neither. */
    Optional<ScmProvider> readingAccount(UUID repository) {
        return accounts.resolve(repository,ProviderRole.FACTORY).or(()->accounts.resolve(repository,ProviderRole.REVIEWER));
    }
}
