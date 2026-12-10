package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The re-review scope bound (review quality increment 3, design §3): on a review after an earlier posted one, a new
 * finding must sit on a line changed since the last reviewed head, unless it is MAJOR or above. Both review paths call
 * {@link #bound} after parsing, so the posted review, the stored result and a redelivery all see the same findings.
 * A dropped finding is counted in the summary; an unreachable prior head bounds nothing and says so.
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
        return switch (diff) {
            case InterHeadDiff.NotBounded ignored -> result;
            case InterHeadDiff.Unreachable unreachable -> unbounded(result, unreachable.priorHead());
            case InterHeadDiff.SameHead same -> keepOnly(result, Map.of(), "this head was reviewed before (`"
                    + shortSha(same.priorHead()) + "`)");
            case InterHeadDiff.Changed changed -> keepOnly(result, changed.newLines(), "they are on lines not changed "
                    + "since the previously reviewed head `" + shortSha(changed.priorHead()) + "`");
        };
    }

    /** Fails open: every finding stays. The note is written only when a finding below MAJOR could have been dropped. */
    private static ReviewResult unbounded(ReviewResult result, String priorHead) {
        if (result.degraded() || result.findings().stream().allMatch(f -> atLeastMajor(f.severity()))) {
            return result;
        }
        return result.withSummary(summaryOf(result) + "\n\n> **Note:** the previously reviewed head `"
                + shortSha(priorHead) + "` could not be compared, so new findings were not limited to lines changed "
                + "since it.");
    }

    private static ReviewResult keepOnly(ReviewResult result, Map<String, Set<Integer>> changed, String why) {
        if (result.findings().isEmpty()) { // a degraded result has none either
            return result;
        }
        List<Finding> kept = result.findings().stream()
                .filter(f -> atLeastMajor(f.severity()) || DeltaLines.inScope(f, changed))
                .toList();
        int dropped = result.findings().size() - kept.size();
        if (dropped == 0) {
            return result;
        }
        String counted = "\n\n> **Note:** " + dropped + (dropped == 1 ? " new finding" : " new findings")
                + " below Major " + (dropped == 1 ? "was" : "were") + " not posted: " + why + ".";
        String listed = counted + " " + (dropped == 1 ? "It does not block, and it is listed here so it"
                : "They do not block, and they are listed here so they") + " can be fixed in this round:"
                + DroppedFindingsNote.listOf(result.findings(), kept);
        String summary = summaryOf(result);
        // A summary that is already long gets the count alone, so the list never pushes a review body over a limit.
        String note = summary.length() + listed.length() <= BODY_BUDGET ? listed : counted;
        return result.withFindings(kept).withSummary(summary + note);
    }

    /** MAJOR and above may be new anywhere: a real bug found late is still worth a round. */
    static boolean atLeastMajor(Severity severity) {
        return severity == Severity.BLOCKER || severity == Severity.MAJOR;
    }

    private static String summaryOf(ReviewResult result) {
        return result.summary() == null ? "" : result.summary();
    }

    private static String shortSha(String sha) {
        return sha.length() > 7 ? sha.substring(0, 7) : sha;
    }
}
