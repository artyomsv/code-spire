package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The re-review scope bound (review quality increment 3, design §3): on a review after an earlier posted one, a new
 * finding must sit on a line changed since the last reviewed head, unless it is MAJOR or above. Both review paths call
 * {@link #bound} after parsing, so the posted review, the stored result and a redelivery all see the same findings.
 * A dropped finding is counted in the summary; an unreachable prior head bounds nothing and says so. From the
 * repository's round threshold (round-aware re-review, spec §3) only a BLOCKER may be new off the changed lines.
 */
final class NewFindingScope {

    /**
     * The most characters the summary and the listed note may reach together; above it the note is the count alone.
     * Below GitHub's 65,536-character review body, leaving room for the header and footer the post adds.
     */
    static final int BODY_BUDGET = 60_000;

    private NewFindingScope() {
    }

    /** The result with out-of-scope findings below MAJOR removed, and a note in the summary when it matters. */
    static ReviewResult bound(ReviewResult result, InterHeadDiff diff) {
        return bound(result, diff, null);
    }

    /**
     * As {@link #bound(ReviewResult, InterHeadDiff)}, in {@code round}. From the round threshold a new finding off the
     * changed lines is kept only when it is a BLOCKER; before it, and for a command without a round (an orchestrator
     * from before rounds), MAJOR and above may be new anywhere.
     */
    static ReviewResult bound(ReviewResult result, InterHeadDiff diff, ReviewRound round) {
        // Slice 4. A full round (round 1, or the first after Re-run as full review or a retarget) bounds nothing, even
        // with a prior head. At the round limit a new Blocker, or a new Major on the delta, is posted (RoundLimitScope).
        if (round != null && round.mode() == ReviewRound.Mode.FULL) {
            return result;
        }
        if (round != null && round.atLimit()) {
            return RoundLimitScope.bound(result, diff, round);
        }
        boolean late = round != null && round.majorBlocks();
        return switch (diff) {
            case InterHeadDiff.NotBounded ignored -> result;
            case InterHeadDiff.Unreachable unreachable -> unbounded(result, unreachable.priorHead(), late);
            case InterHeadDiff.SameHead same -> keepOnly(result, Map.of(), "this head was reviewed before (`"
                    + shortSha(same.priorHead()) + "`)", round);
            case InterHeadDiff.Changed changed -> keepOnly(result, changed.newLines(), "they are on lines this pull request "
                    + "did not change since the previously reviewed head `" + shortSha(changed.priorHead()) + "`"
                    + (changed.rewritten() ? " (compared through a force push)" : ""), round);
        };
    }

    /** Fails open: every finding stays. The note is written only when a finding could have been dropped. */
    private static ReviewResult unbounded(ReviewResult result, String priorHead, boolean late) {
        if (result.degraded() || result.findings().stream().allMatch(f -> mayBeNewAnywhere(f.severity(), late))) {
            return result;
        }
        return result.withSummary(summaryOf(result) + "\n\n> **Note:** the previously reviewed head `"
                + shortSha(priorHead) + "` could not be compared, so new findings were not limited to lines changed "
                + "since it.");
    }

    private static ReviewResult keepOnly(ReviewResult result, Map<String, Set<Integer>> changed, String why,
                                         ReviewRound round) {
        if (result.findings().isEmpty()) { // a degraded result has none either
            return result;
        }
        boolean late = round != null && round.majorBlocks();
        List<Finding> kept = result.findings().stream()
                .filter(f -> mayBeNewAnywhere(f.severity(), late) || DeltaLines.inScope(f, changed))
                .toList();
        int dropped = result.findings().size() - kept.size();
        if (dropped == 0) {
            return result;
        }
        String findings = dropped == 1 ? " new finding" : " new findings";
        String were = dropped == 1 ? "was" : "were";
        String counted = late
                ? "\n\n> **Note:** " + dropped + findings + " " + were + " not posted: " + why + ". From round "
                        + round.majorBlocksFrom() + " a new finding off the changed lines is posted only when it is a "
                        + "Blocker."
                : "\n\n> **Note:** " + dropped + findings + " below Major " + were + " not posted: " + why + ".";
        // The count only: the list and its lead are drawn at post time, after the learned-preference filter.
        String note = counted + (dropped == 1 ? " It does not block." : " They do not block.");
        String summary = summaryOf(result) + note;
        List<Finding> listed = DroppedFindingsNote.dropped(result.findings(), kept);
        // A summary that is already long lists nothing, so the list never pushes a review body over a limit.
        List<Finding> shown = DroppedFindingsNote.fits(summary, listed) ? listed : List.of();
        return result.withFindings(kept).withSummary(summary).withListed(shown);
    }

    /** MAJOR and above may be new anywhere: a real bug found late is still worth a round. */
    static boolean atLeastMajor(Severity severity) {
        return severity == Severity.BLOCKER || severity == Severity.MAJOR;
    }

    /** Before the round threshold MAJOR and above may be new anywhere; from it, a BLOCKER only (spec §3). */
    private static boolean mayBeNewAnywhere(Severity severity, boolean late) {
        return late ? severity == Severity.BLOCKER : atLeastMajor(severity);
    }

    private static String summaryOf(ReviewResult result) {
        return result.summary() == null ? "" : result.summary();
    }

    private static String shortSha(String sha) {
        return sha.length() > 7 ? sha.substring(0, 7) : sha;
    }
}
