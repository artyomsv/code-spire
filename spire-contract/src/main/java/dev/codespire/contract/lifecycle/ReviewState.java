package dev.codespire.contract.lifecycle;

import dev.codespire.contract.scm.RepoRef;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * ReviewLifecycle aggregate state (CONTRACT §6). Holds only decision-relevant
 * state (idempotency + completion); fine-grained progress lives in read models.
 * {@code raisedFindingComments} is the idempotency key for {@code /finding}: the command
 * arrives at-least-once, and only the aggregate can stop a redelivery filing it twice.
 * {@code round} is the run's identity: the count of {@code ReviewRequested} folded so far (the same count
 * {@code ReviewRuns} reads), so a re-run on the same head is another round. Review waits for CI fences on it.
 * {@code cancelReason} is the reason of the {@code ReviewCancelled} that ended the current run, null otherwise: a skip
 * for failed checks ({@code CHECKS_FAILED}) may be revived when they pass, an operator's stop or a close never.
 * {@code runTrigger} is the trigger of the {@code ReviewRequested} that started the current run, null before any: a
 * revival's crash recovery takes a round as its own only when it was started by a revival ({@code checks-passed}).
 * {@code claimRounds} holds, for each commit, the last round that started afresh on it (artyomsv/code-spire#783).
 */
public record ReviewState(String reviewId,
                          RepoRef repo,
                          long prId,
                          Status status,
                          String currentCommit,
                          Set<String> reviewedCommits,
                          String summaryCommentId,
                          Map<String, ThreadState> threads,
                          Set<String> raisedFindingComments,
                          int round,
                          String cancelReason,
                          String runTrigger,
                          String failurePhase,
                          Map<String, Integer> claimRounds) {

    public enum Status { IDLE, REVIEWING, COMPLETED, FAILED, CANCELLED }

    public record ThreadState(String status, String lastCommentId) {
    }

    /** Callers from before the failed phase and the claim rounds were folded: no round started afresh. */
    public ReviewState(String reviewId, RepoRef repo, long prId, Status status, String currentCommit,
                       Set<String> reviewedCommits, String summaryCommentId, Map<String, ThreadState> threads,
                       Set<String> raisedFindingComments, int round, String cancelReason, String runTrigger) {
        this(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, round, cancelReason, runTrigger, null, Map.of());
    }

    /** Callers from before the run's trigger was folded. */
    public ReviewState(String reviewId, RepoRef repo, long prId, Status status, String currentCommit,
                       Set<String> reviewedCommits, String summaryCommentId, Map<String, ThreadState> threads,
                       Set<String> raisedFindingComments, int round, String cancelReason) {
        this(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, round, cancelReason, null);
    }

    /** Callers from before the cancel reason was folded: no run ended by a cancel. */
    public ReviewState(String reviewId, RepoRef repo, long prId, Status status, String currentCommit,
                       Set<String> reviewedCommits, String summaryCommentId, Map<String, ThreadState> threads,
                       Set<String> raisedFindingComments, int round) {
        this(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, round, null);
    }

    /** Callers from before the round was folded; round 0, no run yet. */
    public ReviewState(String reviewId, RepoRef repo, long prId, Status status, String currentCommit,
                       Set<String> reviewedCommits, String summaryCommentId, Map<String, ThreadState> threads,
                       Set<String> raisedFindingComments) {
        this(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, 0);
    }

    public static ReviewState initial() {
        return new ReviewState(null, null, 0, Status.IDLE, null, Set.of(), null, Map.of(), Set.of());
    }

    /** The same state one run later: a {@code ReviewRequested} was folded. */
    public ReviewState nextRound() {
        return new ReviewState(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, round + 1, cancelReason, runTrigger, failurePhase, claimRounds);
    }

    /** The same state with the trigger of the run that just started. */
    public ReviewState withRunTrigger(String trigger) {
        return new ReviewState(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, round, cancelReason, trigger, failurePhase, claimRounds);
    }

    /** The same state with the reason of the cancel that ended the current run, or null for none. */
    public ReviewState withCancelReason(String reason) {
        return new ReviewState(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, round, reason, runTrigger, failurePhase, claimRounds);
    }

    /** The same state with the phase in which the current run failed. */
    public ReviewState withFailurePhase(String phase) {
        return new ReviewState(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, round, cancelReason, runTrigger, phase, claimRounds);
    }

    /** The same state in which the current round started afresh on {@code commit}. */
    public ReviewState withClaimRound(String commit) {
        Map<String, Integer> replacement = new HashMap<>(claimRounds);
        replacement.put(commit, round);
        return withClaimRounds(replacement);
    }

    /** The same state in which {@code commit} is back on the claims that all its rounds share. */
    public ReviewState withSharedClaims(String commit) {
        Map<String, Integer> replacement = new HashMap<>(claimRounds);
        replacement.remove(commit);
        return withClaimRounds(replacement);
    }

    private ReviewState withClaimRounds(Map<String, Integer> replacement) {
        return new ReviewState(reviewId, repo, prId, status, currentCommit, reviewedCommits, summaryCommentId, threads,
                raisedFindingComments, round, cancelReason, runTrigger, failurePhase, Map.copyOf(replacement));
    }

    /**
     * Whose claims the worker uses for {@code commit}: those since the last round that started afresh on it, or 0 when
     * none did. Only a fresh start moves it, so what an older round stores late is not found by the fresh one. A push back
     * to the commit shares the number of the last fresh round, and finds what that round stored.
     */
    public int claimRound(String commit) {
        return claimRounds.getOrDefault(commit, 0);
    }

    public boolean isReviewing() {
        return status == Status.REVIEWING;
    }
}
