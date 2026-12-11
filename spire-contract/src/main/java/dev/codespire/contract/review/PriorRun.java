package dev.codespire.contract.review;

import java.util.List;

/**
 * The last posted run's snapshot a follow-up review reconciles against (ADR-019).
 *
 * <p>{@code summaryThreadRef} is the summary's THREAD — the one ref that both locates the
 * conversation and, via {@code CommentSink.updateComment}, the comment to rewrite in place. It is
 * opaque: whether a provider's thread and comment ids coincide is the adapter's business.
 *
 * <p>{@code decided} are the pull request's declined findings (ACKNOWLEDGED, the newest 40), which no longer take a
 * verdict and must not be reported again. A message from before it existed reads as empty.
 *
 * <p>{@code complete} is true when the last posted review read the whole change: it was not degraded and no changed
 * file was left out of its diff (round-aware re-review, slice 2). Only then may the next round read just the change
 * since {@code headCommit}. A message from before it existed reads false, so that round reads the whole change.
 */
public record PriorRun(String headCommit, String summaryThreadRef, List<PriorFinding> findings,
                       List<DecidedFinding> decided, boolean complete) {
    public PriorRun {
        findings = findings == null ? List.of() : List.copyOf(findings);
        decided = decided == null ? List.of() : List.copyOf(decided);
    }

    /** A prior run with no closed finding, not known to be complete. */
    public PriorRun(String headCommit, String summaryThreadRef, List<PriorFinding> findings) {
        this(headCommit, summaryThreadRef, findings, List.of(), false);
    }

    /** A prior run not known to be complete. */
    public PriorRun(String headCommit, String summaryThreadRef, List<PriorFinding> findings,
                    List<DecidedFinding> decided) {
        this(headCommit, summaryThreadRef, findings, decided, false);
    }

    /** The same prior run with {@code decided} as its closed findings. */
    public PriorRun withDecided(List<DecidedFinding> decided) {
        return new PriorRun(headCommit, summaryThreadRef, findings, decided, complete);
    }

    /** The same prior run, marked as having read the whole change or not. */
    public PriorRun withComplete(boolean replacement) {
        return new PriorRun(headCommit, summaryThreadRef, findings, decided, replacement);
    }
}
