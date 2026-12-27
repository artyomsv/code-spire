package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkTicket;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Prepares a work item from the one ticket a person wrote (M3.5 part C).
 *
 * <p>Until now a human had to create a specification ticket, create a plan ticket, paste JSON into it,
 * type a branch, a commit, a harness and a model, and press two buttons — for every item. Everything
 * that list contains is either already known (the repository's build setup) or already written (the
 * ticket). This sweep does it: the ticket becomes the specification, the plan is the single step the
 * schema requires, the base commit is the head of the default branch when the task is prepared, and the
 * registration is the system's own act.
 *
 * <p>It registers through {@link WorkItemTransitions#prepare}, the same entry point the manual form
 * uses, so it inherits that path's authority protocol whole: the source and policy versions are
 * compared under lock, the item's revision, status, attempts and open gate are checked, and the
 * decision is appended in one transaction. A sweep that loses a race is refused exactly as a second
 * operator would be.
 *
 * <p>It copies only items admitted as {@code composed} (M4 slice 3, A5). The ITEM's recorded mode decides, not the
 * repository's setting now: a switch applies only to items admitted after it (A16), so an item admitted composed is
 * still copied after its repository switches to generated, and one admitted generated, which {@link WorkDraftSweep}
 * starts, is never copied after a switch back.
 */
@ApplicationScoped
public class WorkPreparationSweep {
    private static final Logger LOG = Logger.getLogger(WorkPreparationSweep.class);

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemArtifacts artifacts;
    @Inject WorkPreparationAttempts attempts;
    @Inject WorkPreparationComposer composer;
    @Inject WorkSourceRegistry sources;
    @Inject BuildDefaults defaults;
    @Inject dev.codespire.orchestrator.factory.AgentInternetSettings internet;
    @Inject WorkPreparationEligibility eligibility;
    @Inject WorkPreparationComments comments;
    @Inject BuildSetupChecks checks;


    @Scheduled(every = "${spire.work-preparation-interval:20s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    public void sweep() {
        for (String id : candidates()) {
            // prepare() records its own health against the generation it captured, faults included.
            // An outer handler that reloaded the item to learn the generation would write the failed
            // attempt's reason onto whatever generation exists NOW — the contamination this whole round
            // set out to remove, reintroduced one level up.
            try { prepare(id); }
            catch (RuntimeException failure) {
                LOG.warnf(failure, "work item %s could not be prepared automatically", id);
            }
        }
    }

    List<String> candidates() { return eligibility.candidates(); }

    /**
     * Compose this item again on purpose, whatever it already has.
     *
     * <p>The ticket is the source of the specification, so an edited ticket means the prepared task is
     * out of date — but only a person can say whether that edit was meant for this task. Preparing
     * again writes NEW stored rows and supersedes an open decision (the shared registration path does
     * that), so nothing rewrites the text somebody already approved.
     */
    /** Whether the item is now prepared, and the reason to show either way. */
    public record Result(boolean prepared, String reason) {}

    /**
     * @param expectedRevision the revision the operator's screen was showing. Required, positive, and
     *     carried unchanged to the locked comparison.
     */
    public Result prepareAgain(String id, long expectedRevision, String actor) {
        WorkItemEvent item = store.load(id);
        if (item == null) return new Result(false, "work_item_unknown");
        // Health is cleared only by a registration that actually happens; clearing it here made a
        // refused compose look like an item with nothing wrong.
        return prepare(id, true, actor, expectedRevision);
    }

    /** Compose, store and register one item. Every refusal is recorded as this item's health. */
    Result prepare(String id) { return prepare(id, false, null, 0); }

    /**
     * The sweep's own trigger, as a predicate on an item rather than only as SQL.
     *
     * <p>{@code candidates()} asks the same question of the projection; this asks it of the snapshot the
     * attempt actually captured, so the two cannot disagree across the gap between them.
     */
    static boolean automatic(WorkItemEvent item) { return WorkPreparationEligibility.automatic(item); }

    /**
     * @param again compose even though something is prepared already — a person asking for it after an
     *     edit, never the sweep
     * @param actor the operator who asked, recorded as the registrant; null for the sweep's own work
     * @param callerRevision the revision the OPERATOR was looking at, or 0 for the sweep, which reads
     *     its own. A caller that supplies one gets it carried all the way to the locked comparison: an
     *     earlier version checked it in the resource and then read a fresh revision here, which is the
     *     very race the parameter exists to close — between those two reads a competing registration
     *     could open a newer gate that this stale call then superseded.
     */
    Result prepare(String id, boolean again, String actor, long callerRevision) {
        // The revision is captured HERE, with the item, and carried to the registration below. Reading
        // it again after the forge call would adopt whatever happened meanwhile: a manual preparation
        // that landed in between would be superseded by this older composition, and work begun for one
        // generation could register into the next.
        var snapshot = eligibility.capture(id, callerRevision, new WorkPreparationEligibility.Request(again, actor));
        if (snapshot.refusal() != null) return new Result(false, snapshot.refusal());
        long generation = snapshot.item().generation(), expectedRevision = snapshot.revision();
        try { return attempt(id, actor, snapshot); }
        catch (RuntimeException failure) {
            Instant retryAt = WorkRateWait.retryAtOf(failure);
            if (retryAt != null) return unanswered(id, new WorkPreparationAttempts.Unanswered(generation, expectedRevision, "preparation_failed", retryAt));
            LOG.warnf(failure, "work item %s could not be prepared automatically", id);
            return refuse(id, generation, expectedRevision, "preparation_failed");
        }
    }

    private Result attempt(String id, String actor, WorkPreparationEligibility.Snapshot snapshot) {
        var item = snapshot.item();
        long expectedRevision = snapshot.revision(), generation = item.generation();
        BuildDefaults.Defaults setup = defaults.get(item.repositoryId());
        String local = checks.refusal(setup);
        if (local != null) return refuse(id, generation, expectedRevision, local);

        var observed = transitions.observe(item.sourceId(), item.issue());
        if (observed.evidence().failure() != null) return unanswered(id,
                new WorkPreparationAttempts.Unanswered(generation, expectedRevision, observed.evidence().failure(), observed.evidence().retryAt()));
        WorkSource.Fetch fetched = sources.client(observed.source()).fetch(item.issue());
        if (fetched instanceof WorkSource.Fetch.Unavailable unavailable)
            return unanswered(id, new WorkPreparationAttempts.Unanswered(generation, expectedRevision, "artifacts_unavailable", unavailable.retryAt()));
        if (!(fetched instanceof WorkSource.Fetch.Found found))
            return refuse(id, generation, expectedRevision, "artifacts_unavailable");

        String specification, plan;
        try {
            specification = composer.specification(found.ticket());
            plan = composer.plan(specification);
        } catch (WorkPreparationComposer.NotComposable refused) { return refuse(id, generation, expectedRevision, refused.reason()); }

        String head;
        try { head = head(item, setup.baseBranch()); }
        catch (RuntimeException unavailable) {
            return unanswered(id, new WorkPreparationAttempts.Unanswered(generation, expectedRevision, "branch_head_unconfirmed", WorkRateWait.retryAtOf(unavailable)));
        }

        UUID specificationId, planId;
        try (Connection c = dataSource.getConnection()) {
            // Written before the item transaction on purpose: encryption and two inserts have no business
            // inside the lock that guards the item's history. A refused registration leaves these rows
            // unreferenced — they are immutable and nothing reads them without a preparation that names
            // them, and the event that DOES name them always points at bytes that already exist.
            specificationId = artifacts.store(c, id, WorkItemArtifacts.Kind.SPEC, specification);
            planId = artifacts.store(c, id, WorkItemArtifacts.Kind.PLAN, plan);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }

        WorkPreparation prepared = new WorkPreparation(
                new WorkPreparation.Artifact(item.issue(), WorkPreparation.digest(specification),
                        WorkPreparation.Origin.STORED, specificationId),
                new WorkPreparation.Artifact(item.issue(), WorkPreparation.digest(plan),
                        WorkPreparation.Origin.STORED, planId),
                setup.baseBranch(), head, setup.harness(), setup.model(),
                actor == null ? "system:build-defaults@" + setup.revision() : actor,
                WorkPreparation.VERIFY_BINDING, setup.effort(), setup.payWith(),
                setup.verifyCommands(), setup.verifyTimeoutSeconds()).withAgentInternet(internet.get(item.repositoryId()).setting())
                .withToolchain(setup.toolchain());

        // The saved setup is compared again INSIDE the registration's own transaction: it was read
        // before a forge call this waited on, and a repository whose setup or internet setting changed since is refused.
        var outcome = transitions.prepare(id, expectedRevision, prepared, c ->
                defaults.get(c, item.repositoryId(), false).revision() == setup.revision() ? null : "build_defaults_changed");
        if (outcome.status() != 200) {
            String refusal = outcome.detail() == null ? outcome.reason() : outcome.detail();
            // The registration reads the ticket once more, and a rate limit can refuse that read too.
            return outcome.retryAt() == null ? refuse(id, generation, expectedRevision, refusal)
                    : unanswered(id, new WorkPreparationAttempts.Unanswered(generation, expectedRevision, refusal, outcome.retryAt()));
        }
        attempts.clear(id, generation);
        comments.enqueue(id);
        // The reason is the workflow's own: a plan gate opens as approval_required, an autonomous item
        // goes straight on. Both are prepared; only the sentence differs.
        return new Result(true, outcome.reason());
    }

    /** The head of the default base branch, through the repository's own account (decision 2A); a draft run reads it too. */
    String head(WorkItemEvent item, String branch) { return eligibility.head(item, branch); }

    /**
     * Records the refusal against the generation this attempt began in, and answers it to the caller.
     *
     * <p>One reason is deliberately NOT recorded. {@code work_item_changed} says somebody else acted —
     * a person registered a preparation, or a newer generation began. It is a fact about the item, not
     * about the factory's ability to prepare it, and writing it as health made the list tell an operator
     * "the factory could not prepare this task" beside the open plan gate that had just been created
     * for it.
     */
    private Result refuse(String id, long generation, long expectedRevision, String reason) {
        if (!"work_item_changed".equals(reason)) attempts.record(id, generation, expectedRevision, reason);
        return new Result(false, reason);
    }

    private Result unanswered(String id, WorkPreparationAttempts.Unanswered read) {
        return new Result(false, attempts.recordUnanswered(id, read));
    }
}
