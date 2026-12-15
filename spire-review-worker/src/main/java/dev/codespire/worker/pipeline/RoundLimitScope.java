package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;

import java.util.List;
import java.util.stream.Stream;

/**
 * The round limit (round-aware re-review slice 4, spec §2 and §6): from it no new finding is posted but a Blocker, which
 * a round rule never hides. Every other new finding is listed in the body and counted; the Major-and-above ones on a
 * line changed since the last reviewed head (or anywhere, when that change is unknown) are counted in
 * {@link ReviewResult#limitHeld()}, which makes the orchestrator post a Comment and ask a person to decide. Prior
 * findings are verified as in every round: this bounds only what is new.
 *
 * <p>Invariant (artyomsv/code-spire#529): when {@code listed} is not empty, its first {@code limitHeld} entries are the
 * held findings, in review order, and the rest follow in review order. The orchestrator's learned-preference filter
 * relies on it to lower {@code limitHeld} by the held findings it hides.
 */
final class RoundLimitScope {

    private RoundLimitScope() {
    }

    /** The result with every new finding but a Blocker listed instead of posted, and the held-back count. */
    static ReviewResult hold(ReviewResult result, InterHeadDiff diff, ReviewRound round) {
        if (result.findings().isEmpty()) { // a degraded result has none either
            return result;
        }
        List<Finding> kept = result.findings().stream().filter(f -> f.severity() == Severity.BLOCKER).toList();
        if (kept.size() == result.findings().size()) {
            return result;
        }
        List<Finding> held = result.findings().stream().filter(f -> heldBack(f, diff)).toList();
        Stream<Finding> rest = result.findings().stream()
                .filter(f -> f.severity() != Severity.BLOCKER && !heldBack(f, diff));
        List<Finding> listed = Stream.concat(held.stream(), rest).toList();
        return withNote(result.withFindings(kept), listed, round).withLimitHeld(held.size());
    }

    /** A Major on the delta: it holds the review for a person. */
    private static boolean heldBack(Finding finding, InterHeadDiff diff) {
        return finding.severity() == Severity.MAJOR && onTheDelta(finding, diff);
    }

    /** Whether a finding is on a line changed since the last reviewed head; an unknown change counts every line. */
    private static boolean onTheDelta(Finding finding, InterHeadDiff diff) {
        return switch (diff) {
            case InterHeadDiff.Changed changed -> DeltaLines.inScope(finding, changed.newLines());
            case InterHeadDiff.SameHead ignored -> false;
            case InterHeadDiff.Unreachable ignored -> true;
            case InterHeadDiff.NotBounded ignored -> true;
        };
    }

    /**
     * The result, its summary counting the findings not posted. They travel as {@link ReviewResult#listed()}, held
     * ones first, and are drawn with their lead at post time (artyomsv/code-spire#529); above the body budget nothing
     * is listed and the note is the count alone, as the scope note does.
     */
    private static ReviewResult withNote(ReviewResult result, List<Finding> listed, ReviewRound round) {
        int count = listed.size();
        String summary = (result.summary() == null ? "" : result.summary()) + "\n\n> **Note:** " + count
                + (count == 1 ? " new finding was" : " new findings were") + " not posted: this pull request reached "
                + "the round limit (round " + round.number() + "). Only a Blocker is opened from this round; a person "
                + "decides whether " + (count == 1 ? "it matters." : "they matter.");
        List<Finding> shown = DroppedFindingsNote.fits(summary, listed) ? listed : List.of();
        return result.withSummary(summary).withListed(shown);
    }
}
