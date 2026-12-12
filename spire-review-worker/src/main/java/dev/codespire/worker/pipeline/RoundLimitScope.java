package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;

import java.util.List;

/**
 * The round limit (round-aware re-review slice 4, spec §2 and §6): from it no new finding is posted but a Blocker, which
 * a round rule never hides. Every other new finding is listed in the body and counted; the Major-and-above ones on a
 * line changed since the last reviewed head (or anywhere, when that change is unknown) are counted in
 * {@link ReviewResult#limitHeld()}, which makes the orchestrator post a Comment and ask a person to decide. Prior
 * findings are verified as in every round: this bounds only what is new.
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
        int listed = result.findings().size() - kept.size();
        if (listed == 0) {
            return result;
        }
        int held = (int) result.findings().stream()
                .filter(f -> f.severity() == Severity.MAJOR && onTheDelta(f, diff))
                .count();
        return result.withFindings(kept).withSummary(withNote(result, kept, listed, round)).withLimitHeld(held);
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

    private static String withNote(ReviewResult result, List<Finding> kept, int listed, ReviewRound round) {
        String findings = listed == 1 ? " new finding was" : " new findings were";
        String counted = "\n\n> **Note:** " + listed + findings + " not posted: this pull request reached the round "
                + "limit (round " + round.number() + "). Only a Blocker is opened from this round; a person decides "
                + "whether " + (listed == 1 ? "it matters. It is" : "they matter. They are") + " listed here:";
        String summary = result.summary() == null ? "" : result.summary();
        String listedNote = counted + DroppedFindingsNote.listOf(result.findings(), kept);
        // A summary that is already long gets the count alone, as the scope note does.
        String note = summary.length() + listedNote.length() <= NewFindingScope.BODY_BUDGET ? listedNote : counted;
        return summary + note;
    }
}
