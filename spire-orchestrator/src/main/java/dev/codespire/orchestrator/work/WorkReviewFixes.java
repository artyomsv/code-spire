package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.orchestrator.readmodel.ReviewFixFindings;
import dev.codespire.orchestrator.repository.BlockingRule;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Review fixes (artyomsv/code-spire#623): with the profile's Review mode {@code auto}, a review that holds a factory pull
 * request is answered by one fix run for every open finding, the blocking ones first, on the item's bound harness, model
 * and payment. The run builds on the pull request's own branch at the reviewed head, is verified as any build is, pushes
 * to that branch with the reviewed head as the expected remote head, and the item waits for the review of the pushed
 * head. The loop ends when the repository's {@code BlockingRule} finds nothing blocking, when an item limit is reached,
 * or when the fixer leaves a blocking finding.
 *
 * <p>A batch reuses the land fix's path through build and delivery: {@link #current} gives the run dispatcher, the run
<<<<<<< HEAD
 * assembly and delivery the same {@link WorkLandFixes.Fix} a land fix does. V162 protects each reviewed head until an
 * explicit Recheck supersedes a proven unpublished batch.
=======
 * assembly and delivery the same {@link WorkLandFixes.Fix} a land fix does. A redelivered event or a restart never fixes
 * one head twice ({@link WorkReviewFixHeads}).
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
 */
@ApplicationScoped
public class WorkReviewFixes {
    /** The reason a review fix's {@link WorkLandFixes.Fix} carries; the land reasons are never this one. */
    public static final String REASON = "review_blockers_open";
    /** A person's {@code /fix} run on this review has not finished, so the loop waits rather than push beside it. */
    public static final String MANUAL_FIX_RUNNING = "review_fix_waits_for_manual_fix";
    private static final org.jboss.logging.Logger LOG = org.jboss.logging.Logger.getLogger(WorkReviewFixes.class);

    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject WorkClock clock;
    @Inject WorkReviewFixRows rows;
    @Inject ReviewFixFindings findings;
    @Inject WorkReviewFixModel models;

    /**
     * A review that held {@code seen}'s pull request at its delivered head, and the rule it is read under.
     *
     * @param rule the repository's {@code BlockingRule} for the round the review was posted in
     * @param runToken the run whose posted review was observed: the batch is made from that review only
     */
    record Request(WorkItemEvent seen, String reviewId, BlockingRule rule, String runToken) {}

    /**
     * Start a batch for the review, or hand the item over when an item limit would be crossed. Under the item lock the
     * item must still be at review on the same attempt and head with Review mode {@code auto}, and the review is read
     * again, so what blocks and the targets come from the review as it is then. A batch already made for this head is not
     * made again: the caller waits for a person, as before this loop.
     */
    WorkItemTransitions.Outcome request(Request request) {
        WorkItemEvent seen = request.seen();
        String head = seen.progress().execution().head();
        boolean sameModel = models.sameModel(seen);
        return transitions.underLock(seen.workItemId(), (c, history, item) -> {
            if (!WorkReview.sameAttempt(seen, item))
                return new WorkItemTransitions.Outcome(409, "work_item_changed", item);
            if (!WorkReview.reviewAuto(item)) return new WorkItemTransitions.Outcome(409, "review_fix_not_auto", item);
<<<<<<< HEAD
=======
            WorkReviewFixHeads.release(c, item, head);
            if (WorkReviewFixHeads.made(c, item, head)) return new WorkItemTransitions.Outcome(200, "review_fix_already_made", item);
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
            // Taken before the person's /fix is looked for and held until the batch's row commits (FixRunDispatcher).
            WorkReviewFixRows.lock(c, request.reviewId());
            if (WorkReviewFixRows.made(c, item, head)) return new WorkItemTransitions.Outcome(200, "review_fix_already_made", item);
            WorkReviewFixRows.withdrawStale(c, request.reviewId());
            if (WorkReviewFixRows.manualFixLive(c, request.reviewId())) return new WorkItemTransitions.Outcome(200, MANUAL_FIX_RUNNING, item);
            ReviewFixFindings.Snapshot open = findings.read(c, request.reviewId(), request.rule());
            if (!open.postedAt(head, request.runToken())) return new WorkItemTransitions.Outcome(409, "review_changed", item);
            if (open.blocking().isEmpty()) return new WorkItemTransitions.Outcome(409, "review_unblocked", item);
            return start(c, history, new Batch(request.reviewId(), WorkReviewFixPrompt.targetsOf(open), sameModel, "findings", null));
        });
    }

    /**
     * A head no review looks at: its checks failed, it conflicts with its base, or both.
     *
     * @param evidence why the checks failed; without targets when that is not known
     * @param sameModel whether the fix shares the review's model
     * @param base what to merge when the pull request conflicts, or null
     */
    record CheckRepair(String reviewId, WorkReviewChecks.Evidence evidence, boolean sameModel, WorkReviewFixRows.Base base,
                       Cause cause) {
        /** Why no review looks at the head: failed checks ended it, or it waits for checks a conflict keeps from starting. */
        enum Cause { CHECKS_FAILED, CONFLICT_WAIT }

        boolean checksLocated() {
            return evidence.outcome() == WorkReviewChecks.Outcome.READY && !evidence.targets().isEmpty();
        }
    }

    /** What one batch is asked to fix. @param kind {@code findings}, {@code checks} (V156) or {@code conflict} (V158) */
    private record Batch(String reviewId, List<WorkReviewFixPrompt.Target> targets, boolean sameModel, String kind,
                         WorkReviewFixRows.Base base) {}

    /**
     * One batch for the failed checks and the conflict. A conflict starts it even when no failed check could be located:
     * the merge gives the pull request a new CI run, which says again what fails. Caller has revalidated the skip or the
     * wait and excluded manual fixes under both locks. No provider calls here.
     */
    WorkItemTransitions.Outcome checks(Connection c, List<EventEnvelope> history, CheckRepair repair) throws SQLException, IOException {
        WorkReviewChecks.Evidence evidence = repair.evidence();
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemEvent item = facts.getLast();
        String head = item.progress().execution().head();
<<<<<<< HEAD
=======
        WorkReviewFixHeads.release(c, item, head);
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
        if (repair.cause() == CheckRepair.Cause.CONFLICT_WAIT) WorkReviewFixPush.conflicted(c, facts, repair.reviewId());
        else WorkReviewFixPush.ciFailed(c, facts, repair.reviewId());
        CheckLogNotices.record(c, item, evidence.logs());
        boolean made = WorkReviewFixHeads.made(c, item, head);
        if (made || repair.base() == null && !repair.checksLocated()) {
            String reason = made ? repair.base() == null ? "review_fix_already_made" : "review_fix_conflict_already_tried"
                    : evidence.outcome() == WorkReviewChecks.Outcome.UNLOCATED ? "review_fix_checks_unlocated" : "review_fix_checks_insufficient";
            WorkItemEvent next = WorkReviewFixLifecycle.handed(item, reason, item.progress().execution());
            store.appendDecision(c, history, next, "review-fix-evidence:" + item.progress().attemptId());
            return new WorkItemTransitions.Outcome(200, next.reason(), next);
        }
        List<WorkReviewFixPrompt.Target> targets = new ArrayList<>(repair.checksLocated() ? evidence.targets() : List.of());
        if (repair.base() != null) targets.add(WorkReviewFixPrompt.conflict(targets.size() + 1, repair.base().branch()));
        return start(c, history, new Batch(repair.reviewId(), List.copyOf(targets), repair.sameModel(),
                repair.checksLocated() ? "checks" : "conflict", repair.base()));
    }

    private WorkItemTransitions.Outcome start(Connection c, List<EventEnvelope> history, Batch batch) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        UUID fixId = item.progress().attemptId();
        String head = item.progress().execution().head();
        // Checked before the fix is requested, so the operator hears which limit, not policy_cap_reached deeper in build.
        String limit = item.progress().limitReachedKeepingExecution(item.policy().limits());
        String overLimit = batch.base() == null ? "review_fix_item_limit_reached" : "review_fix_conflict_limit_reached";
        rows.insert(c, new WorkReviewFixRows.Row(fixId, item, batch.reviewId(), head, limit == null ? "fixing" : "handed",
                limit == null ? null : overLimit, limit, batch.targets(), batch.sameModel(), batch.kind(), batch.base()));
        if (limit != null) {
            WorkItemEvent next = WorkReviewFixLifecycle.handed(item, overLimit, item.progress().execution());
            store.appendDecision(c, history, next, "review-fix-limit:" + fixId);
            return new WorkItemTransitions.Outcome(200, next.reason(), limit, next);
        }
        if (batch.sameModel())
            LOG.warnf("work item %s: the review fix builds on the repository's review model; the review is not independent of the fix",
                    item.workItemId());
        WorkItemEvent requested = WorkReviewFixLifecycle.requested(item);
        store.appendDecision(c, history, requested, "review-fix:" + fixId);
        WorkItemEvent next = transitions.enterPrepared(c, store.history(item.workItemId()), requested, false, clock.now(),
                WorkItemLifecycle.EntryMode.REVIEW_FIX, WorkArtifacts.Evidence.absent());
        next = transitions.decide(c, new WorkItemTransitions.Decision(store.history(item.workItemId()), next, "review-fix-transition:" + fixId));
        return new WorkItemTransitions.Outcome(200, next.reason(), next);
    }

    /**
     * The fix in progress, in the shape the run dispatcher, the run assembly and delivery read a land fix in: it clones the
     * item branch at the reviewed head, pushes to that branch expecting the reviewed head, and opens no pull request.
     * Caller holds the item lock.
     */
    Optional<WorkLandFixes.Fix> current(Connection c, List<EventEnvelope> history) throws SQLException {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        if (!WorkReviewFixLifecycle.inProgress(facts)) return Optional.empty();
        WorkItemEvent requested = WorkReviewFixLifecycle.request(facts);
        UUID fixId = requested.progress().attemptId();
        Set<String> runs = new HashSet<>();
        boolean after = false;
        for (WorkItemEvent event : facts) {
            if (event == requested) after = true;
            else if (after && "BUILD_DISPATCH_CLAIMED".equals(event.milestone()) && event.control() != null && event.control().runId() != null)
                runs.add(event.control().runId());
        }
        WorkReviewFixRows.Stored stored = rows.stored(c, fixId, false);
        if (stored == null) throw new IllegalStateException("The review fix " + fixId + " has no row");
        // A conflict is with the pull request's own base, which a person may have changed since the item was prepared.
        String baseBranch = stored.base() == null ? facts.getLast().preparation().baseBranch() : stored.base().branch();
        return Optional.of(new WorkLandFixes.Fix(fixId, REASON, stored.reviewedHead(), requested.progress().execution().pullRequest(),
                requested.control().branch(), baseBranch, stored.base() == null ? null : stored.base().tip(),
                stored.strict() ? WorkReviewFixPrompt.repairs(stored)
                        : WorkReviewFixPrompt.prompt(stored.reviewedHead(), stored.targets()), Set.copyOf(runs)));
    }

    /** The review fix a finished build belongs to, and what the build used. */
    private record Finished(WorkItemEvent requested, WorkReviewFixRows.Stored stored, WorkItemTransitions.PhaseResult usage) {
        UUID fixId() { return requested.progress().attemptId(); }
        boolean strict() { return stored.strict(); }
    }

    /**
     * The push gate refused the build ({@link WorkReviewFixRefusal}), the fixer cancelled a check repair, repaired
     * checks without saying which, left a blocking target or left targets in
     * a summary too full to tell (option A of the design): the build is charged, the item is handed to the operator at
     * review on the reviewed execution, and nothing is published; the held run keeps the work for inspection until the
     * held retention releases it. Lesser targets left alone are recorded on the batch and the build goes on: the next
     * review sees them again, and no person is asked. Null lets the ordinary result path settle the build.
     */
    WorkItemTransitions.Outcome blockedBuild(String itemId, WorkItemTransitions.PhaseResult usage, RunResult result) {
        boolean cancelled = result instanceof RunResult.RunFailed failed && "CANCELLED".equals(failed.cause());
<<<<<<< HEAD
        String category = WorkReviewFixFailure.category(result);
        if (category == null && !cancelled && !(result instanceof RunResult.RunWorkReady)) return null;
        if (summary == null && !cancelled && category == null && !rows.anyFixing(itemId, store.load(itemId).generation())) return null;
=======
        WorkReviewFixReport.Told told = WorkReviewFixReport.Told.by(result, usage);
        if (!cancelled && !WorkReviewFixRefusal.possible(result) && !told.ready() && told.summary() == null) return null;
        // Most builds have a summary or no batch: only a batch's missing summary is a question for the lock.
        if (!cancelled && told.summary() == null && !rows.anyFixing(itemId, store.load(itemId).generation())) return null;
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
        return transitions.underLock(itemId, (c, history, item) -> {
            Finished build = finished(c, WorkItemTransitions.facts(history), usage);
<<<<<<< HEAD
            if (build == null || category == null && !build.strict() && !usage.successful()) return null;
            if (category != null) return handBlocked(c, history, new Blocked(build, "review_fix_forge_refused", category));
            String reason = cancelled ? "review_fix_stopped" : unresolved(c, build, summary);
            return reason == null ? null : handBlocked(c, history, new Blocked(build, reason, null));
=======
            if (build == null) return null;
            WorkReviewFixRefusal refusal = WorkReviewFixRefusal.of(result, build.stored());
            // A findings fix that failed has its own path, but one the gate refused says what refused it.
            if (!build.strict() && !usage.successful() && refusal == null) return null;
            String reason = cancelled ? "review_fix_stopped" : unresolved(c, build, told);
            if (reason == null && refusal != null) reason = refusal.reason();
            return reason == null ? null : handBlocked(c, history, new Blocked(build, reason, refusal == null ? null : refusal.note()));
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
        });
    }

    /** Null when the result is not of the build a review fix has in progress. */
    private Finished finished(Connection c, List<WorkItemEvent> facts, WorkItemTransitions.PhaseResult usage) throws SQLException {
        WorkItemEvent item = facts.getLast();
        if (!"build".equals(item.phase()) || !"active".equals(item.workflowStatus()) || !Objects.equals(usage.attemptId(), item.progress().attemptId())
                || !WorkReviewFixLifecycle.inProgress(facts)) return null;
        WorkItemEvent requested = WorkReviewFixLifecycle.request(facts);
        WorkReviewFixRows.Stored stored = rows.stored(c, requested.progress().attemptId(), true);
        return stored == null ? null : new Finished(requested, stored, usage);
    }

    /** Why the build must not be published, by the fixer's own report; null when it reports nothing that holds it. */
    private String unresolved(Connection c, Finished build, WorkReviewFixReport.Told told) throws SQLException, IOException {
        WorkReviewFixReport report = WorkReviewFixReport.of(build.stored(), told);
        if (!report.left().isEmpty()) rows.recordLeft(c, build.fixId(), report.left());
        return report.reason();
    }

    private record Blocked(Finished build, String reason, String note) {}

    private WorkItemTransitions.Outcome handBlocked(Connection c, List<EventEnvelope> history, Blocked blocked) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        WorkItemTransitions.PhaseResult usage = blocked.build().usage();
        WorkReviewFixRows.handed(c, blocked.build().fixId(), blocked.reason(), blocked.note());
        var progress = item.progress().finish(usage.wallSeconds(), usage.costMillicents(), usage.calls());
        if (!usage.usageKnown()) progress = progress.unknownUsage();
        WorkItemEvent charged = WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), item.milestone(), item.gate(), progress);
        WorkItemEvent next = WorkReviewFixLifecycle.handed(charged, blocked.reason(), blocked.build().requested().progress().execution());
        store.appendDecision(c, history, next, "review-fix-blocked:" + usage.attemptId());
        return new WorkItemTransitions.Outcome(200, next.reason(), next);
    }

    /** A posted review of an item's current head and the findings it holds open. */
    record PostedReview(String reviewId, ReviewFixFindings.Snapshot open) {}

    /**
     * The review of the item's current head was observed, complete and posted. If that head is the one the item's latest
     * batch pushed, the batch is done and records how many of its targets the review still holds open, matched by the key
     * the review tracks each finding by. A review does not say how many failed checks are left, so a check batch is done
     * with an unknown count. Under the item lock, for that batch only: a batch of an earlier head or another generation is
     * never closed by this review. Idempotent.
     */
    void reviewed(Connection c, List<WorkItemEvent> facts, PostedReview posted) throws SQLException {
        if (!WorkReviewFixLifecycle.inProgress(facts)) return;
        WorkReviewFixRows.Stored stored = rows.stored(c, WorkReviewFixLifecycle.request(facts).progress().attemptId(), true);
        if (stored == null) return;
        Integer stillOpen = stored.strict() ? null : stillOpen(stored, posted.open());
        WorkReviewFixPush.finish(c, facts, WorkReviewFixPush.Outcome.reviewed(posted.reviewId(), stillOpen));
    }

    private static int stillOpen(WorkReviewFixRows.Stored stored, ReviewFixFindings.Snapshot open) {
        Set<String> still = new HashSet<>();
        for (ReviewFixFindings.Open finding : open.open()) still.add(finding.key());
        return (int) stored.targets().stream().filter(t -> still.contains(t.key())).count();
    }

    /**
     * Whether the item waited for a person's {@code /fix} on its current review attempt. Read from its history, so a later
     * wait reason (a re-review in progress) cannot erase it.
     */
    static boolean waitedForManualFix(List<WorkItemEvent> facts, WorkItemEvent item) {
        for (WorkItemEvent event : facts)
            if (event.generation() == item.generation() && MANUAL_FIX_RUNNING.equals(event.reason())
                    && Objects.equals(event.progress().attemptId(), item.progress().attemptId())) return true;
        return false;
    }

    /**
     * A person's {@code /fix} the item waited for ({@link #waitedForManualFix}) ended and the pull request moved: it no
     * longer holds the head the item delivered, and the loop cannot take over a head nobody verified. The item goes to the
     * operator, who may Stop it; the factory pushes nothing.
     */
    void manualFixPushed(WorkItemEvent seen, String reviewId) {
        transitions.underLock(seen.workItemId(), (c, history, item) -> {
            WorkReviewFixRows.lock(c, reviewId);
            if (!"review".equals(item.phase()) || !"active".equals(item.workflowStatus())
                    || !waitedForManualFix(WorkItemTransitions.facts(history), item) || WorkReviewFixRows.manualFixLive(c, reviewId)
                    || !Objects.equals(item.progress().attemptId(), seen.progress().attemptId())) return null;
            WorkItemEvent next = WorkReviewFixLifecycle.handed(item, "review_fix_manual_fix_pushed", item.progress().execution());
            store.appendDecision(c, history, next, "review-fix-manual:" + item.progress().attemptId());
            return new WorkItemTransitions.Outcome(200, next.reason(), next);
        });
    }
}
