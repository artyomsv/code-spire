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
 * assembly and delivery the same {@link WorkLandFixes.Fix} a land fix does. V162 protects each reviewed head until an
 * explicit Recheck supersedes a proven unpublished batch.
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
    @Inject WorkCheckHandoffs handoffs;
    @Inject WorkReviewRecheck recheck;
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
     * item must still be at review on the same attempt and head with Review mode {@code auto}, and the review is read again.
     * A batch already made for this head is not made again: the caller waits for a person, as before this loop.
     */
    WorkItemTransitions.Outcome request(Request request) {
        WorkItemEvent seen = request.seen();
        String head = seen.progress().execution().head();
        boolean sameModel = models.sameModel(seen);
        return transitions.underLock(seen.workItemId(), (c, history, item) -> {
            if (!WorkReview.sameAttempt(seen, item))
                return new WorkItemTransitions.Outcome(409, "work_item_changed", item);
            if (!WorkReview.reviewAuto(item)) return new WorkItemTransitions.Outcome(409, "review_fix_not_auto", item);
            // Taken before the person's /fix is looked for and held until the batch's row commits (FixRunDispatcher).
            WorkReviewFixRows.lock(c, request.reviewId());
            if (WorkReviewFixRows.manualFixHolds(c, request.reviewId())) return new WorkItemTransitions.Outcome(200, MANUAL_FIX_RUNNING, item);
            WorkReviewFixHeads.release(c, item, head);
            if (WorkReviewFixHeads.made(c, item, head)) return new WorkItemTransitions.Outcome(200, "review_fix_already_made", item);
            ReviewFixFindings.Snapshot open = findings.read(c, request.reviewId(), request.rule());
            if (!open.postedAt(head, request.runToken())) return new WorkItemTransitions.Outcome(409, "review_changed", item);
            if (open.blocking().isEmpty()) return new WorkItemTransitions.Outcome(409, "review_unblocked", item);
            return start(c, history, new Batch(request.reviewId(), WorkReviewFixPrompt.targetsOf(open), sameModel, "findings", null));
        });
    }

    /** What one batch is asked to fix. @param kind {@code findings}, {@code checks} (V156) or {@code conflict} (V158) */
    private record Batch(String reviewId, List<WorkReviewFixPrompt.Target> targets, boolean sameModel, String kind,
                         WorkReviewFixRows.Base base) {}

    /**
     * Caller revalidated the skip or conflict wait and asked {@link WorkReviewFixRows#manualFixHolds} under both locks.
     * A conflict starts a batch unless a round of this head merged the same base commit. No provider calls here.
     */
    WorkItemTransitions.Outcome checks(Connection c, List<EventEnvelope> history, WorkReviewCheckRepair repair) throws SQLException, IOException {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemEvent item = facts.getLast();
        WorkReviewCheckRepair.Place place = place(c, history, repair);
        if (repair.cause() == WorkReviewCheckRepair.Cause.CONFLICT_WAIT) WorkReviewFixPush.conflicted(c, facts, repair.reviewId());
        else WorkReviewFixPush.ciFailed(c, facts, repair.reviewId());
        CheckLogNotices.record(c, item, repair.evidence().logs());
        if (!repair.startsAt(place)) {
            if (repair.base() == null && !repair.evidence().targets().isEmpty())
                handoffs.record(c, item, repair.evidence().targets());
            WorkItemEvent next = WorkReviewFixLifecycle.handed(item, repair.reasonAt(place), item.progress().execution());
            store.appendDecision(c, history, next, "review-fix-evidence:" + item.progress().attemptId());
            return new WorkItemTransitions.Outcome(200, next.reason(), next);
        }
        List<WorkReviewFixPrompt.Target> targets = new ArrayList<>(repair.checksLocated() ? repair.evidence().targets() : List.of());
        if (repair.base() != null) targets.add(WorkReviewFixPrompt.conflict(targets.size() + 1, repair.base().branch()));
        return start(c, history, new Batch(repair.reviewId(), List.copyOf(targets), repair.sameModel(),
                repair.checksLocated() ? "checks" : "conflict", repair.base()));
    }

    /** A conflict's repair that no review asked for: the review, what to merge, and whether the fix shares the review's model. */
    record ConflictStart(String reviewId, WorkReviewFixRows.Base base, boolean sameModel) {}

    /**
     * One batch for the conflict alone, on the review attempt the item is at. The caller holds the locks that {@link #checks}
     * needs. Answers 409 when a round of this head already merged this base commit or may still push.
     */
    WorkItemTransitions.Outcome startConflict(Connection c, List<EventEnvelope> history, ConflictStart start) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        String head = item.progress().execution().head();
        WorkReviewFixHeads.release(c, item, head);
        if (WorkReviewFixHeads.usedFor(c, item, head, start.base())) return new WorkItemTransitions.Outcome(409, "review_fix_already_made", item);
        return start(c, history, new Batch(start.reviewId(), List.of(WorkReviewFixPrompt.conflict(1, start.base().branch())),
                start.sameModel(), "conflict", start.base()));
    }

    /** Only a repair of the same checks asks {@code replace}: it protects against a second build for them, not for a conflict. */
    private WorkReviewCheckRepair.Place place(Connection c, List<EventEnvelope> history, WorkReviewCheckRepair repair) throws SQLException {
        // An infrastructure failure alone must never release or replace a held build.
        if (repair.externalOnly()) return WorkReviewCheckRepair.Place.HELD;
        if (repair.base() == null && !recheck.replace(c, history, repair)) return WorkReviewCheckRepair.Place.HELD;
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        String head = item.progress().execution().head();
        WorkReviewFixHeads.release(c, item, head);
        if (!WorkReviewFixHeads.usedFor(c, item, head, repair.base())) return WorkReviewCheckRepair.Place.FREE;
        return repair.base() != null && WorkReviewFixHeads.merged(c, item, head, repair.base().tip())
                ? WorkReviewCheckRepair.Place.TRIED : WorkReviewCheckRepair.Place.MADE;
    }

    private WorkItemTransitions.Outcome start(Connection c, List<EventEnvelope> history, Batch batch) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        UUID fixId = item.progress().attemptId();
        String head = item.progress().execution().head();
        // Checked before the fix is requested, so the operator hears which limit, not policy_cap_reached deeper in build.
        String limit = item.repairLimitReached();
        String overLimit = batch.base() == null ? "review_fix_item_limit_reached" : "review_fix_conflict_limit_reached";
        WorkItemEvent requested = WorkReviewFixLifecycle.requested(item);
        // In the batch's transaction, and only when its build begins: a /fix that no batch replaces keeps its place.
        if (limit == null && transitions.begins(requested, history.size() + 1, clock.now(), WorkItemLifecycle.EntryMode.REVIEW_FIX))
            StaleManualFixes.withdraw(c, batch.reviewId());
        if (limit == null && batch.base() != null) WorkReviewFixHeads.supersede(c, item, head);
        // A limit stops a conflict's repair on a head that has its round: that round stays, and the item names the limit.
        if (limit == null || !WorkReviewFixHeads.occupied(c, item, head))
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
        store.appendDecision(c, history, requested, "review-fix:" + fixId);
        WorkItemEvent next = transitions.enterPrepared(c, store.history(item.workItemId()), requested, false, clock.now(),
                WorkItemLifecycle.EntryMode.REVIEW_FIX, WorkArtifacts.Evidence.absent());
        next = transitions.decide(c, new WorkItemTransitions.Decision(store.history(item.workItemId()), next, "review-fix-transition:" + fixId));
        return new WorkItemTransitions.Outcome(200, next.reason(), next);
    }

    /**
     * The fix in progress, in the shape the run dispatcher, the run assembly and delivery read a land fix in: it clones the
     * item branch at the reviewed head or the resumed lease. Preview repeats this read under lock before admission.
     */
    Optional<WorkLandFixes.Fix> current(Connection c, List<EventEnvelope> history) throws SQLException {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        if (!WorkReviewFixLifecycle.inProgress(facts)) return Optional.empty();
        WorkItemEvent requested = WorkReviewFixLifecycle.request(facts);
        UUID fixId = requested.progress().attemptId();
        Set<String> runs = WorkLandFixes.runs(facts, requested);
        WorkReviewFixRows.Stored stored = rows.stored(c, fixId, false);
        if (stored == null || stored.targets().isEmpty() || !requested.progress().execution().head().equals(stored.reviewedHead()))
            throw new IllegalStateException("Missing or inconsistent targets for review fix " + fixId);
        // A conflict is with the pull request's own base, which a person may have changed since the item was prepared.
        String baseBranch = stored.base() == null ? facts.getLast().preparation().baseBranch() : stored.base().branch();
        String head = WorkLandFixes.lease(facts, requested, stored.reviewedHead());
        if (!head.equals(stored.reviewedHead()))
            stored = new WorkReviewFixRows.Stored(head, stored.targets(), stored.targetKind(), stored.base());
        return Optional.of(new WorkLandFixes.Fix(fixId, REASON, head, requested.progress().execution().pullRequest(),
                requested.control().branch(), baseBranch, stored.base() == null ? null : stored.base().tip(),
                stored.strict() ? WorkReviewFixPrompt.repairs(stored)
                        : WorkReviewFixPrompt.prompt(stored.reviewedHead(), stored.targets()), runs));
    }

    /** The review fix a finished build belongs to, and what the build used. */
    private record Finished(WorkItemEvent requested, WorkReviewFixRows.Stored stored, String lease, WorkItemTransitions.PhaseResult usage) {
        UUID fixId() { return requested.progress().attemptId(); }
        boolean strict() { return stored.strict(); }
    }

    /**
     * The push gate refused the build ({@link WorkReviewFixRefusal}), the fixer cancelled a check repair, repaired checks
     * without saying which, left a blocking target or left targets in a summary too full to tell (option A of the design):
     * the build is charged, the item is handed to the operator at review on the reviewed execution, and nothing is published;
     * the held run keeps the work until the held retention releases it. Lesser findings and confirmed external checks left after a code
     * correction stay on the batch as the build goes on to verification. Null lets the ordinary result path settle the build.
     */
    WorkItemTransitions.Outcome blockedBuild(String itemId, WorkItemTransitions.PhaseResult usage, RunResult result) {
        boolean cancelled = result instanceof RunResult.RunFailed failed && "CANCELLED".equals(failed.cause());
        String category = WorkReviewFixFailure.category(result);
        WorkReviewFixReport.Told told = WorkReviewFixReport.Told.by(result, usage);
        if (!cancelled && category == null && !WorkReviewFixRefusal.possible(result) && !told.ready() && told.summary() == null) return null;
        // Most builds have a summary or no batch: only a batch's missing summary is a question for the lock.
        if (!cancelled && category == null && told.summary() == null && !rows.anyFixing(itemId, store.load(itemId).generation())) return null;
        return transitions.underLock(itemId, (c, history, item) -> {
            Finished build = finished(c, WorkItemTransitions.facts(history), usage);
            if (build == null) return null;
            if (category != null) return handBlocked(c, history, new Blocked(build, "review_fix_forge_refused", category));
            WorkReviewFixRefusal refusal = WorkReviewFixRefusal.of(result, build.stored());
            // A findings fix that failed has its own path, but one the gate refused says what refused it.
            if (!build.strict() && !usage.successful() && refusal == null) return null;
            String reason = cancelled ? "review_fix_stopped" : unresolved(c, build, told);
            if (reason == null && refusal != null) reason = refusal.reason();
            return reason == null ? null : handBlocked(c, history, new Blocked(build, reason, refusal == null ? null : refusal.note()));
        });
    }

    /** Null when the result is not of the build a review fix has in progress. */
    private Finished finished(Connection c, List<WorkItemEvent> facts, WorkItemTransitions.PhaseResult usage) throws SQLException {
        WorkItemEvent item = facts.getLast();
        if (!"build".equals(item.phase()) || !"active".equals(item.workflowStatus()) || !Objects.equals(usage.attemptId(), item.progress().attemptId())
                || !WorkReviewFixLifecycle.inProgress(facts)) return null;
        WorkItemEvent requested = WorkReviewFixLifecycle.request(facts);
        WorkReviewFixRows.Stored stored = rows.stored(c, requested.progress().attemptId(), true);
        return stored == null ? null : new Finished(requested, stored,
                WorkLandFixes.lease(facts, requested, requested.progress().execution().head()), usage);
    }

    /** Why the build must not be published, by the fixer's own report; null when it reports nothing that holds it. */
    private String unresolved(Connection c, Finished build, WorkReviewFixReport.Told told) throws SQLException, IOException {
        WorkReviewFixReport report = WorkReviewFixReport.of(build.stored(), build.lease(), told);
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
        Integer stillOpen = stored.strict() ? null : stored.stillOpen(posted.open());
        WorkReviewFixPush.finish(c, facts, WorkReviewFixPush.Outcome.reviewed(posted.reviewId(), stillOpen));
    }

    /**
     * Whether this review attempt waited for a manual fix, even if its wait reason changed later.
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
            WorkItemEvent next = WorkReviewFixLifecycle.handed(item, StaleManualFixes.PUSHED, item.progress().execution());
            store.appendDecision(c, history, next, "review-fix-manual:" + item.progress().attemptId());
            return new WorkItemTransitions.Outcome(200, next.reason(), next);
        });
    }
}
