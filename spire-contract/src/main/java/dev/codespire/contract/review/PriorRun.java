package dev.codespire.contract.review;

import java.util.List;

/**
 * The last posted run's snapshot a follow-up review reconciles against (ADR-019).
 *
 * <p>{@code summaryThreadRef} is the summary's THREAD — the one ref that both locates the
 * conversation and, via {@code CommentSink.updateComment}, the comment to rewrite in place. It is
 * opaque: whether a provider's thread and comment ids coincide is the adapter's business.
 *
 * <p>{@code decided} are the pull request's closed findings (resolved, acknowledged, superseded), which no longer
 * take a verdict and must not be reported again. A message from before it existed reads as empty.
 */
public record PriorRun(String headCommit, String summaryThreadRef, List<PriorFinding> findings,
                       List<DecidedFinding> decided) {
    public PriorRun {
        findings = findings == null ? List.of() : List.copyOf(findings);
        decided = decided == null ? List.of() : List.copyOf(decided);
    }

    /** A prior run with no closed finding. */
    public PriorRun(String headCommit, String summaryThreadRef, List<PriorFinding> findings) {
        this(headCommit, summaryThreadRef, findings, List.of());
    }

    /** The same prior run with {@code decided} as its closed findings. */
    public PriorRun withDecided(List<DecidedFinding> decided) {
        return new PriorRun(headCommit, summaryThreadRef, findings, decided);
    }
}
