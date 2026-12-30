package dev.codespire.contract.lifecycle;

import dev.codespire.contract.core.Decider;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.DomainEvent.ConversationFindingRaised;
import dev.codespire.contract.event.DomainEvent.FindingDeclined;
import dev.codespire.contract.event.DomainEvent.FollowUpRecorded;
import dev.codespire.contract.event.DomainEvent.ReviewCancelled;
import dev.codespire.contract.event.DomainEvent.ReviewCompleted;
import dev.codespire.contract.event.DomainEvent.ReviewFailedTerminally;
import dev.codespire.contract.event.DomainEvent.ReviewOutcomeRecorded;
import dev.codespire.contract.event.DomainEvent.ReviewRequested;
import dev.codespire.contract.event.DomainEvent.ReviewSuperseded;
import dev.codespire.contract.event.DomainEvent.ThreadOpened;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.command.RecordCommand.CancelReview;
import dev.codespire.contract.command.RecordCommand.ContinueReview;
import dev.codespire.contract.command.RecordCommand.OpenThread;
import dev.codespire.contract.command.RecordCommand.RaiseConversationFinding;
import dev.codespire.contract.command.RecordCommand.RecordCommentsPosted;
import dev.codespire.contract.command.RecordCommand.RecordFailure;
import dev.codespire.contract.command.RecordCommand.RecordFindingDeclined;
import dev.codespire.contract.command.RecordCommand.RecordFollowUp;
import dev.codespire.contract.command.RecordCommand.RecordReviewOutcome;
import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.contract.command.RecordCommand.ReviveReview;
import dev.codespire.contract.command.RecordCommand.SkipReview;
import dev.codespire.contract.lifecycle.ReviewState.Status;
import dev.codespire.contract.lifecycle.ReviewState.ThreadState;
import dev.codespire.contract.review.Severity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The write model: pure implementation of the CONTRACT §6 decide table.
 *
 * Invariants encoded here:
 * - one active run per PR; latest-commit-wins supersession;
 * - a commit is reviewed at most once unless force=true (FR-12);
 * - stale results AND stale failures (commit != currentCommit) never flip the
 *   current run's state;
 * - a closed PR cancels the in-flight run; a reopened PR starts fresh;
 * - conversational threads never block or change the main status.
 */
public final class ReviewLifecycle implements Decider<RecordCommand, ReviewState, DomainEvent> {

    @Override
    public ReviewState initialState() {
        return ReviewState.initial();
    }

    @Override
    public List<DomainEvent> decide(RecordCommand command, ReviewState state) {
        return switch (command) {
            case RequestReview c -> decideRequestReview(c, state);
            case CancelReview c -> state.isReviewing() ? List.of(new ReviewCancelled(c.reason())) : List.of();
            case SkipReview c -> decideSkip(c, state);
            case ReviveReview c -> decideRevive(c, state);
            case RestartReview c -> decideRestart(c, state);
            case ContinueReview c -> decideContinue(c, state);
            case RecordReviewOutcome c -> currentRun(state, c.commit())
                    ? List.of(new ReviewOutcomeRecorded(c.commit(), c.findingsCount(), c.summaryDigest()))
                    : List.of();
            case RecordCommentsPosted c -> currentRun(state, c.commit())
                    ? List.of(new ReviewCompleted(c.commit(), c.summaryCommentId()))
                    : List.of();
            // Guarded by commit==currentCommit: a stale failure from a
            // superseded run must never fail the current run (CONTRACT §6).
            case RecordCommand.ResumePosting c -> state.status() == Status.FAILED
                    && "post-comments".equals(state.failurePhase()) && state.round() == c.round()
                    && c.round() > 0 && Objects.equals(c.commit(), state.currentCommit())
                    ? List.of(new DomainEvent.ReviewPostingResumed(c.commit(), c.round())) : List.of();
            case RecordFailure c -> currentRun(state, c.commit()) && !c.retryable()
                    ? List.of(new ReviewFailedTerminally(c.commit(), c.phase()))
                    : List.of();
            case OpenThread c -> List.of(new ThreadOpened(c.threadRef(), c.parentCommentId()));
            case RecordFollowUp c -> List.of(new FollowUpRecorded(c.threadRef(), c.commentId()));
            case RaiseConversationFinding c -> decideRaise(c, state);
            case RecordFindingDeclined c -> decideDecline(c, state);
        };
    }

    /** The thread status a declined finding leaves in {@link ReviewState#threads()}: its decline is recorded once. */
    static final String DECLINED = "DECLINED";

    /**
     * Round-aware re-review, slice 3: a BLOCKER is never declined, a decline needs its thread, and a thread is declined
     * once whatever path saw it again (a redelivery, a reply after a reconcile).
     */
    private static List<DomainEvent> decideDecline(RecordFindingDeclined c, ReviewState state) {
        if (c.threadRef() == null || c.threadRef().value() == null || c.severity() == Severity.BLOCKER
                || isDeclined(state, c.threadRef().value())) {
            return List.of();
        }
        return List.of(new FindingDeclined(c.threadRef(), c.path(), c.line(), c.severity(), c.source(), c.actorId(),
                c.reviewRound()));
    }

    private static boolean isDeclined(ReviewState state, String thread) {
        ThreadState known = state.threads().get(thread);
        return known != null && DECLINED.equals(known.status());
    }

    /** Checks failed (review waits for CI): the same terminal event as a cancel, for the current run only. */
    private List<DomainEvent> decideSkip(SkipReview c, ReviewState state) {
        return currentRun(state, c.commit()) && state.round() == c.round()
                ? List.of(new ReviewCancelled(c.reason())) : List.of();
    }

    /**
     * Checks that failed passed on a re-run of the same commit: a new round, only while the run that ended last is that
     * very skip. A stop, a close, a newer commit or round, or a revival already made is a no-op.
     */
    private static List<DomainEvent> decideRevive(ReviveReview c, ReviewState state) {
        return endedBy(state, c) ? List.of(new ReviewRequested(c.commit(), ReviveReview.TRIGGER)) : List.of();
    }

    /** A failed run starts again as a new round, only while the review still stands at that very failure. */
    private static List<DomainEvent> decideRestart(RestartReview c, ReviewState state) {
        boolean stands = state.status() == Status.FAILED && !"post-comments".equals(state.failurePhase())
                && Objects.equals(c.commit(), state.currentCommit())
                && state.round() == c.round();
        return stands ? List.of(new ReviewRequested(c.commit(), RestartReview.TRIGGER)) : List.of();
    }

    /** The forced round of a continued work item, only while nothing was admitted since the item looked. */
    private List<DomainEvent> decideContinue(ContinueReview c, ReviewState state) {
        boolean unchanged = state.round() == c.seenRound() && Objects.equals(state.currentCommit(), c.seenCommit());
        return unchanged ? decideRequestReview(new RequestReview(c.commit(), c.trigger(), true), state) : List.of();
    }

    /**
     * Null-guarded: raisedFindingComments() is an immutable Set, whose contains(null) throws rather than answering
     * false. A null triggeringCommentId cannot be a redelivery of an already-raised comment (there is nothing to have
     * been raised under), so it always proceeds — mirrors the guard on the caller side
     * (IntegrationSaga.canFileConversationFinding). A redelivered webhook is an idempotent no-op.
     */
    private static List<DomainEvent> decideRaise(RaiseConversationFinding c, ReviewState state) {
        if (c.triggeringCommentId() != null && state.raisedFindingComments().contains(c.triggeringCommentId())) {
            return List.of();
        }
        return List.of(new ConversationFindingRaised(c.threadRef(), c.path(), c.line(), c.severity(),
                c.triggeringCommentId()));
    }

    private List<DomainEvent> decideRequestReview(RequestReview c, ReviewState state) {
        boolean alreadyHandled = state.reviewedCommits().contains(c.commit())
                || Objects.equals(c.commit(), state.currentCommit());

        if (!c.force() && alreadyHandled) {
            return List.of(); // idempotent no-op
        }

        List<DomainEvent> events = new ArrayList<>(2);
        if (state.isReviewing()) {
            // force on the active commit deliberately yields Superseded{c} +
            // Requested{c} — a commit superseding itself = restart the run.
            events.add(new ReviewSuperseded(state.currentCommit()));
        }
        events.add(new ReviewRequested(c.commit(), c.trigger()));
        return events;
    }

    private static boolean endedBy(ReviewState state, ReviveReview c) {
        return state.status() == Status.CANCELLED && Objects.equals(c.reason(), state.cancelReason())
                && Objects.equals(c.commit(), state.currentCommit()) && state.round() == c.round();
    }

    private boolean currentRun(ReviewState state, String commit) {
        return state.isReviewing() && Objects.equals(commit, state.currentCommit());
    }

    @Override
    public ReviewState evolve(ReviewState state, DomainEvent event) {
        return switch (event) {
            case ReviewRequested e -> requested(state, e);
            case ReviewSuperseded e -> state; // the paired ReviewRequested carries the new commit
            case ReviewOutcomeRecorded e -> state;
            case ReviewCompleted e -> {
                Set<String> reviewed = new HashSet<>(state.reviewedCommits());
                reviewed.add(e.commit());
                yield with(state, Status.COMPLETED, state.currentCommit(),
                        Set.copyOf(reviewed), e.summaryCommentId(), state.threads());
            }
            case ReviewFailedTerminally e -> with(state, Status.FAILED, state.currentCommit(),
                    state.reviewedCommits(), state.summaryCommentId(), state.threads()).withFailurePhase(e.phase());
            case DomainEvent.ReviewPostingResumed e -> with(state, Status.REVIEWING, e.commit(),
                    state.reviewedCommits(), state.summaryCommentId(), state.threads());
            case ReviewCancelled e -> with(state, Status.CANCELLED, state.currentCommit(),
                    state.reviewedCommits(), state.summaryCommentId(), state.threads()).withCancelReason(e.reason());
            case ThreadOpened e -> withThread(state, e.threadRef().value(), new ThreadState("OPEN", e.parentCommentId()));
            // A turn in a declined thread keeps it declined, so a later withdrawal there is not recorded twice.
            case FollowUpRecorded e -> withThread(state, e.threadRef().value(), new ThreadState(
                    isDeclined(state, e.threadRef().value()) ? DECLINED : "OPEN", e.commentId()));
            case ConversationFindingRaised e -> withRaisedFinding(state, e.triggeringCommentId());
            case FindingDeclined e -> withThread(state, e.threadRef().value(), new ThreadState(DECLINED,
                    lastCommentOf(state, e.threadRef().value())));
        };
    }

    private static ReviewState requested(ReviewState state, ReviewRequested e) {
        ReviewState next = with(state, Status.REVIEWING, e.commit(), state.reviewedCommits(), state.summaryCommentId(),
                state.threads()).nextRound().withCancelReason(null).withRunTrigger(e.trigger());
        if (e.ownClaims()) return next.withClaimRound(e.commit());
        // A fresh round of a version from before the field works under the shared claims, whatever a newer version did first.
        return RequestReview.startsAfresh(e.trigger()) ? next.withSharedClaims(e.commit()) : next;
    }

    private static ReviewState with(ReviewState s, Status status, String currentCommit,
                                    Set<String> reviewed, String summaryCommentId,
                                    Map<String, ThreadState> threads) {
        return new ReviewState(s.reviewId(), s.repo(), s.prId(), status, currentCommit,
                reviewed, summaryCommentId, threads, s.raisedFindingComments(), s.round(), s.cancelReason(),
                s.runTrigger(), status == Status.FAILED ? s.failurePhase() : null, s.claimRounds());
    }

    private static String lastCommentOf(ReviewState s, String thread) {
        ThreadState known = s.threads().get(thread);
        return known == null ? null : known.lastCommentId();
    }

    private static ReviewState withThread(ReviewState s, String key, ThreadState thread) {
        Map<String, ThreadState> threads = new HashMap<>(s.threads());
        threads.put(key, thread);
        return with(s, s.status(), s.currentCommit(), s.reviewedCommits(), s.summaryCommentId(),
                Map.copyOf(threads));
    }

    /** Null-guarded: {@code Set.copyOf} itself throws on a null element, and a null comment id
     *  cannot serve as an idempotency key anyway (see the matching guard in {@code decide}) — there
     *  is nothing to add. */
    private static ReviewState withRaisedFinding(ReviewState s, String commentId) {
        if (commentId == null) {
            return s;
        }
        Set<String> raised = new HashSet<>(s.raisedFindingComments());
        raised.add(commentId);
        return new ReviewState(s.reviewId(), s.repo(), s.prId(), s.status(), s.currentCommit(),
                s.reviewedCommits(), s.summaryCommentId(), s.threads(), Set.copyOf(raised), s.round(), s.cancelReason(),
                s.runTrigger(), s.failurePhase(), s.claimRounds());
    }
}
