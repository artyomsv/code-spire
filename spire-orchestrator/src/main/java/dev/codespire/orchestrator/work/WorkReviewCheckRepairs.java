package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.CheckReruns.Possible;
import dev.codespire.contract.port.CheckReruns.Settlement;
import dev.codespire.contract.port.CheckReruns.State;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.review.checks.ChecksReader;
import dev.codespire.orchestrator.review.checks.ChecksVerdict;
import dev.codespire.orchestrator.review.checks.ChecksWait;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import dev.codespire.orchestrator.review.checks.SkippedRunRevival;
import dev.codespire.orchestrator.review.checks.StartReviewSetting;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/**
 * Review {@code auto} on a head no review looks at: its checks failed and the review was skipped, or the pull request
 * conflicts with its base and the review waits for checks that cannot start (artyomsv/code-spire#664). Reads why, then
<<<<<<< HEAD
 * starts one repair batch for both or hands the item over. On a conflict-free skip, eligible checks run again first
=======
 * starts one repair batch for both or hands the item over. Jobs without actionable evidence can run again first
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
 * ({@link WorkCheckReruns}). Every forge read is made before the locks, so each fact it
 * rests on is read again under them.
 */
@ApplicationScoped
public class WorkReviewCheckRepairs {
    /** The skip is claimed for a review, which starts after the commit. Never stored on the item. */
    private static final String REVIVING = "review_reviving";

    @Inject dev.codespire.orchestrator.readmodel.ReviewFixFindings findings;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkSourceRegistry sources;
    @Inject WorkReviewStatusReader statuses;
    @Inject WorkReviewFixes reviewFixes;
    @Inject WorkReviewFixModel models;
    @Inject WorkReviewChecks checks;
    @Inject WorkCheckReruns reruns;
    @Inject SkippedRunRevival revival;
    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    /** The review gate's own read: the live pull request and the checks the repository waits for (V151). */
    @Inject ChecksReader gate;

    /** An item at review and the skipped, waiting or clear posted review it was seen with. */
    record Skip(WorkItemEvent item, WorkReviewStatusReader.Observation observed, WorkReview.Posted posted) {
        Skip(WorkItemEvent item, WorkReviewStatusReader.Observation observed) { this(item, observed, null); }

        boolean completed(ReviewState state) {
            return state.round() == observed.round() && state.status() == ReviewState.Status.COMPLETED
                    && item.progress().execution().head().equals(state.currentCommit());
        }

        /** Whether the review still waits, on a conflict, rather than having been skipped for failed checks. */
        boolean waiting() { return WorkReviewStatusReader.CONFLICT.equals(observed.reason()); }

        ChecksWait.Run run() { return new ChecksWait.Run(observed.review(), item.progress().execution().head(), observed.round()); }
    }

    /**
     * What was read before the locks: who and what policy the item acts under, why its checks failed, and the "Wait for"
     * setting they were read in (null when the gate could not read them at all). {@code rerun} is what runs again
     * before diagnostics. A rerun needs no evidence or model comparison.
     */
    private record Measured(WorkItemTransitions.Observation authority, WorkReviewChecks.Evidence evidence, boolean sameModel,
                            ChecksVerdict verdict, WorkReviewFixRows.Base base, Possible rerun, WorkCheckReruns.Tries tries) {
        Measured claimedBy(UUID attempt) {
            return new Measured(authority, evidence, sameModel, verdict, base, rerun, tries.claimedBy(attempt, rerun.runs()));
        }
    }

    /** Reads this service's own rows only, so the review sweep may ask it for every item. */
    boolean repairable(Skip skip) {
        WorkReviewStatusReader.Observation observed = skip.observed();
        return (skip.waiting() || "review_skipped".equals(observed.reason())) && WorkReview.reviewAuto(skip.item()) && observed.open()
                && observed.runToken() != null && observed.round() > 0 && runStands(skip.item(), skip);
    }

    /** The review's current run is the one observed: still waiting on this head, or ended by its failed checks. */
    private boolean runStands(WorkItemEvent item, Skip skip) {
        ReviewState state = lifecycle.currentState(skip.observed().review());
        if (skip.posted() != null) return skip.completed(state);
        boolean stands = skip.waiting() ? state.isReviewing() : checksFailed(state);
        return stands && skip.observed().round() == state.round() && item.progress().execution().head().equals(state.currentCommit());
    }

    /** Nothing is written while a forge cannot be read or the checks may still pass: the next try reads again. */
<<<<<<< HEAD
    void repair(Skip skip) {
        WorkCheckReruns.Tries tries = reruns.of(skip.item());
=======
    void repair(Skip skip) { repair(skip, null); }

    void repair(Skip skip, ChecksVerdict read) {
        WorkCheckReruns.Tries tries = reruns.of(skip.item().progress().attemptId());
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
        if (tries.fresh()) return;
        Measured measured = measure(skip, tries, read);
        if (measured == null) return;
        boolean review = measured.evidence() != null && measured.evidence().outcome() == WorkReviewChecks.Outcome.NOT_RESTARTED && tries.restarts();
        WorkItemTransitions.Outcome outcome = locked(new Decision(skip, measured, review));
        if (outcome == null) return;
        if (WorkCheckReruns.RUNNING.equals(outcome.reason())) dispatch(new Skip(outcome.item(), skip.observed()), measured);
        if (!REVIVING.equals(outcome.reason())) return;
        revival.resumeClaimed(skip.run());
        // Only a review that was refused leaves the skip as it was seen; then the item is handed over.
        if (runStands(skip.item(), skip)) locked(new Decision(skip, measured, false));
    }

    /** Only the winner gets here. Even an interrupted dispatch leaves a spent claim, never a queued send. */
    private void dispatch(Skip skip, Measured measured) {
        WorkItemEvent waiting = skip.item();
        ChecksVerdict live = gate.read(ChecksWait.admitted(skip.run(), waiting.repositoryId()));
        if (!live.pullRequestOpen() || live.conflicting() || live.kind() != ChecksVerdict.Kind.RED
                || live.asked() != measured.verdict().asked() || scope(live) != scope(measured.verdict())
                || !live.red().equals(measured.verdict().red())) return;
        Decision claimed = new Decision(skip, measured.claimedBy(waiting.progress().attemptId()), false);
        String review = skip.observed().review();
        WorkItemTransitions.Outcome current = rounds.holding(review, () -> transitions.underLock(waiting.workItemId(),
                (c, history, item) -> waiting.equals(item) && still(c, history, claimed) && !WorkReviewFixRows.manualFixHolds(c, review)
                        ? new WorkItemTransitions.Outcome(200, WorkCheckReruns.RUNNING, item) : null));
        if (current != null) reruns.start(waiting, measured.rerun().runs(), measured.tries().nextNumber());
    }

    /** The round lock owns a separate connection and outlives the item transaction's commit. */
    private WorkItemTransitions.Outcome locked(Decision decision) {
        // Diagnostics and a refused revival can both outlive their gate. Keep forge calls outside the locks.
        Measured measured = decision.measured();
        Skip skip = decision.skip();
        if (!measured.tries().claims().isEmpty() && !skip.waiting() && !measured.verdict().conflicting()) {
            ChecksVerdict live = gate.read(ChecksWait.admitted(skip.run(), skip.item().repositoryId()));
            if (!measured.verdict().equals(live) || !measured.rerun().equals(offer(skip, live, measured.tries()))) return null;
        }
        return rounds.holding(decision.skip().observed().review(), () -> transitions.underLock(decision.skip().item().workItemId(),
                (c, history, item) -> still(c, history, decision) ? decide(c, history, decision) : null));
    }

    /** @param review the checks pass and nothing keeps a review from starting, so the skip is claimed for one */
    private record Decision(Skip skip, Measured measured, boolean review) {}

<<<<<<< HEAD
    private Possible offer(Skip skip, ChecksVerdict verdict, WorkCheckReruns.Tries tries) {
        if (skip.waiting() || !verdict.pullRequestOpen() || verdict.conflicting()) return Possible.not(State.IMPOSSIBLE);
        if (!tries.claims().isEmpty()) {
            if (!verdict.lasting() && verdict.kind() != ChecksVerdict.Kind.RED && verdict.kind() != ChecksVerdict.Kind.GREEN)
                return Possible.not(State.NOT_YET);
            Settlement state = reruns.settlement(skip.item(), verdict.red(), tries);
            if (state == Settlement.PENDING) return Possible.not(State.NOT_YET);
            if (state == Settlement.REFUSED && verdict.kind() != ChecksVerdict.Kind.GREEN) return Possible.not(State.REFUSED);
        }
        // The gate already selected the failed jobs. Repair targets may omit a summary or add related jobs.
        return verdict.kind() == ChecksVerdict.Kind.RED && !verdict.red().isEmpty()
                ? reruns.next(skip.item(), verdict.red(), tries) : Possible.not(State.IMPOSSIBLE);
    }

    private Measured measure(Skip skip, WorkCheckReruns.Tries tries) {
=======
    private Measured measure(Skip skip, WorkCheckReruns.Tries tries, ChecksVerdict read) {
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
        WorkItemEvent item = skip.item();
        WorkSourceRegistry.Source source = sources.get(item.sourceId()).orElseThrow();
        String review = skip.observed().review();
        if (!item.repositoryId().equals(source.repositoryId())
                || !review.equals(ReviewIds.reviewId(source.repository(), item.progress().execution().pullRequest().number()))) return null;
        WorkItemTransitions.Observation authority = transitions.observe(item.sourceId(), item.issue());
        if (!selected(authority, item)) return null; // The next intake pass gives the item its new policy.
<<<<<<< HEAD
        ChecksVerdict verdict = gate.read(ChecksWait.admitted(skip.run(), item.repositoryId()));
        Possible rerun = offer(skip, verdict, tries);
        if (rerun.state() == State.NOT_YET) return null;
        if (rerun.state() == State.POSSIBLE) return new Measured(authority, null, false, verdict, null, rerun, tries);

        // A green skip gets a review first, even on a conflicting head or outside the restart window.
=======
        ChecksVerdict verdict = read != null ? read : gate.read(ChecksWait.admitted(skip.run(), item.repositoryId()));
        // A review is next, on a head that conflicts too: it comes before a repair. The check resolver starts it as well, but it
        // stops looking after the window of the setting, and an item must not wait for ever.
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
        boolean passed = !skip.waiting() && verdict.pullRequestOpen() && verdict.kind() == ChecksVerdict.Kind.GREEN;
<<<<<<< HEAD
        WorkReviewChecks.Evidence evidence = passed
                ? new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.NOT_RESTARTED) : evidence(skip, verdict);
        if (evidence == null || evidence.retryable() && !verdict.conflicting()
                && tries.claims().stream().anyMatch(WorkCheckReruns.Claim::retryDiagnostics)) return null;
        if (rerun.state() == State.REFUSED && evidence.outcome() != WorkReviewChecks.Outcome.READY)
            evidence = new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.RERUN_REFUSED, evidence.targets(), evidence.logs());
        WorkReviewFixRows.Base base = verdict.conflicting() && !passed
                ? new WorkReviewFixRows.Base(verdict.merge().baseBranch(), verdict.merge().baseTip()) : null;
        return new Measured(authority, evidence, models.sameModel(item), verdict, base, rerun, tries);
=======
        if (skip.waiting() && !verdict.conflicting()) return null;
        WorkReviewChecks.Evidence evidence = passed ? new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.NOT_RESTARTED)
                : checks.evidence(item, verdict);
        if (evidence == null) return null;
        WorkReviewFixRows.Base base = verdict.needsBase() && !passed
                ? new WorkReviewFixRows.Base(verdict.merge().baseBranch(), verdict.merge().baseTip(), verdict.conflicting()) : null;
        List<FailedCheck> jobs = WorkReviewChecks.jobs(verdict.red());
        Possible rerun = !verdict.conflicting() && evidence.targets().isEmpty() && !jobs.isEmpty()
                ? reruns.next(item, jobs, tries) : Possible.not(State.IMPOSSIBLE);
        if (rerun.state() == State.NOT_YET) return null;
        if (rerun.state() == State.REFUSED)
            evidence = new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.RERUN_REFUSED, List.of(), evidence.logs());
        return new Measured(authority, evidence, models.sameModel(item), verdict.asked(), base, rerun, tries);
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
    }

<<<<<<< HEAD
    /**
     * Null while the checks may still change: one of them runs, or this read failed and the next may answer. A gate the
     * reviewer may no longer read, or whose check list is longer than one read, never answers, so the operator hears of it.
     *
     * <p>A conflict does not wait for checks that have not finished: they may never start, and the merge gives them a new
     * run. What failed already is repaired with it. A waiting review is repaired for its conflict only, so nothing
     * happens once that is gone or not known. While the base branch's commit is not known there is nothing to merge, and
     * a batch would spend the head's only repair, so the next try reads again.
     */
    private WorkReviewChecks.Evidence evidence(Skip skip, ChecksVerdict verdict) {
        if (!verdict.pullRequestOpen() || skip.waiting() && !verdict.conflicting()) return null;
        if (verdict.conflicting() && !verdict.merge().repairable()) return null;
        boolean conflict = verdict.conflicting() && verdict.kind() != ChecksVerdict.Kind.GREEN;
        if (verdict.kind() == ChecksVerdict.Kind.RED || conflict && !verdict.red().isEmpty()) {
            return checks.read(skip.item(), verdict.red(), scope(verdict));
        }
        return conflict || verdict.lasting() ? new WorkReviewChecks.Evidence(WorkReviewChecks.Outcome.INSUFFICIENT) : null;
    }

    /** The effective scope may be ALL even while the saved setting asks for REQUIRED. */
    private static CheckScope scope(ChecksVerdict verdict) {
        return verdict.counts() == null ? null : verdict.counts().scope();
    }

=======
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
    /** The dispatcher refuses a build whose policy moved on ({@code policy_changed_before_dispatch}); so does this. */
    private boolean selected(WorkItemTransitions.Observation authority, WorkItemEvent item) {
        return authority.evidence().failure() == null && authority.policy().revision() == item.policyRevision()
                && transitions.select(authority, item).equals(item.policy());
    }

    private boolean still(Connection c, List<EventEnvelope> history, Decision decision) throws SQLException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        WorkReviewStatusReader.Observation observed = decision.skip().observed();
        if (WorkReviewRecheckHistory.start(history) >= 0 && (!decision.skip().item().equals(item)
                || !item.authority().sameDecisionAuthority(WorkItemTransitions.authority(decision.measured().authority().source()))))
            return false;
        if (!WorkReview.sameAttempt(decision.skip().item(), item) || !WorkReview.reviewAuto(item)
                || !transitions.current(c, decision.measured().authority())) return false;
        // Taken before the person's /fix is looked for and held until the batch's row commits.
        WorkReviewFixRows.lock(c, observed.review());
        // A try of another worker answers this look, a repair included: the checks run now. A saved setting asks for a new look.
        if (!reruns.of(c, item, history).equals(decision.measured().tries())) return false;
        return observed.equals(statuses.locked(c, item)) && stillHeld(c, item, decision) && runStands(item, decision.skip());
    }

    private WorkItemTransitions.Outcome decide(Connection c, List<EventEnvelope> history, Decision decision)
            throws SQLException, IOException {
        String review = decision.skip().observed().review();
        if (!WorkReviewFixRows.manualFixHolds(c, review)) {
            if (decision.review()) return SkippedRunRevival.claim(c, decision.skip().run())
                    ? new WorkItemTransitions.Outcome(200, REVIVING, decision.skip().item()) : null;
            if (decision.measured().rerun().state() == State.POSSIBLE) return runAgain(c, history, decision.measured());
            return reviewFixes.checks(c, history, new WorkReviewCheckRepair(review,
                    decision.measured().evidence(), decision.measured().sameModel(), decision.measured().base(), decision.skip().waiting()
                    ? WorkReviewCheckRepair.Cause.CONFLICT_WAIT : WorkReviewCheckRepair.Cause.CHECKS_FAILED));
        }
        waiting(c, history, WorkReviewFixes.MANUAL_FIX_RUNNING);
        return null;
    }

    private WorkItemTransitions.Outcome runAgain(Connection c, List<EventEnvelope> history, Measured measured) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (!reruns.claim(c, item, new WorkCheckReruns.Request(measured.tries(), measured.rerun().runs()))) return null;
        return new WorkItemTransitions.Outcome(200, WorkCheckReruns.RUNNING, waiting(c, history, WorkCheckReruns.RUNNING));
    }

    private WorkItemEvent waiting(Connection c, List<EventEnvelope> history, String reason) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (reason.equals(item.reason())) return item;
        WorkItemEvent next = WorkItemLifecycle.state(item, "active", reason, "REVIEW_WAITING", item.gate(), item.progress());
        store.appendDecision(c, history, next, "review-wait:" + UUID.randomUUID());
        return next;
    }

    private static boolean checksFailed(ReviewState state) {
        return state.status() == ReviewState.Status.CANCELLED && ChecksWaitStatus.CHECKS_FAILED.equals(state.cancelReason());
    }

    // Revival, a start and a skip claim the row before taking the round lock. Freeze the claim through the item commit.
    // A verdict read in one "Wait for" setting decides nothing after a save of another, as in the review wait's own claim.
    private boolean stillHeld(Connection c, WorkItemEvent item, Decision decision) throws SQLException {
        WorkReviewStatusReader.Observation observed = decision.skip().observed();
<<<<<<< HEAD
        CheckScope asked = decision.measured().verdict().asked();
=======
        CheckScope asked = decision.measured().asked();
        WorkReview.Posted posted = decision.skip().posted();
        if (posted != null) {
            if (!findings.read(c, observed.review(), posted.rule()).equals(posted.open())) return false;
            if (asked == null) return true;
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM repository WHERE id=? AND checks_scope=? FOR SHARE")) {
                ps.setObject(1, item.repositoryId());
                ps.setString(2, asked.name());
                try (ResultSet rows = ps.executeQuery()) { return rows.next(); }
            }
        }
>>>>>>> spire-base-2860d2292b24430562032cbee1fee33d33801590
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM review_checks_wait WHERE review_id=? AND repository_id=?"
                + " AND head_commit=? AND round=? AND state=" + (decision.skip().waiting() ? "'waiting' AND conflicting" : "'skipped'")
                + (asked == null ? "" : StartReviewSetting.STILL_ASKED)
                + " FOR SHARE")) {
            ps.setString(1, observed.review());
            ps.setObject(2, item.repositoryId());
            ps.setString(3, item.progress().execution().head());
            ps.setInt(4, observed.round());
            if (asked != null) StartReviewSetting.bindStillAsked(ps, 5, asked);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }
}
