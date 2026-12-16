package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;

import java.util.List;

/**
 * The round limit (round-aware re-review; docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md):
 * from it a new Blocker is posted anywhere, a new Major only on a line changed since the last reviewed head (or anywhere,
 * when that change is unknown), and nothing else. The findings not posted are counted in the summary and never listed:
 * on stukans/monorepo#2034 the list was read as work owed, and every push to clear it started another round. Nothing is
 * held for a person: what blocks is posted, and blocks at the repository's level as in any round from the threshold.
 * Prior findings are verified as in every round: this bounds only what is new.
 */
final class RoundLimitScope {

    /** The length of a commit as the note shows it: the same as the orchestrator's round line. */
    static final int SHORT_SHA = 7;

    private RoundLimitScope() {
    }

    /** The result with only the new findings the limit posts, and the others counted in its summary. */
    static ReviewResult bound(ReviewResult result, InterHeadDiff diff, ReviewRound round) {
        if (result.findings().isEmpty()) { // a degraded result has none either
            return result;
        }
        List<Finding> kept = result.findings().stream().filter(f -> posted(f, diff)).toList();
        int dropped = result.findings().size() - kept.size();
        if (dropped == 0) {
            return result;
        }
        return result.withFindings(kept).withSummary(withNote(result.summary(), dropped, diff, round))
                .withListed(List.of());
    }

    /** A Blocker anywhere; a Major on the delta. */
    private static boolean posted(Finding finding, InterHeadDiff diff) {
        return finding.severity() == Severity.BLOCKER
                || finding.severity() == Severity.MAJOR && onTheDelta(finding, diff);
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

    /** The summary with the count of the findings not posted: a count only, so nothing reads as work owed. */
    private static String withNote(String summary, int dropped, InterHeadDiff diff, ReviewRound round) {
        String changedSince = diff instanceof InterHeadDiff.Changed changed
                ? " since `" + shortSha(changed.priorHead()) + "`"
                : diff instanceof InterHeadDiff.SameHead same ? " since `" + shortSha(same.priorHead()) + "`" : "";
        return (summary == null ? "" : summary) + "\n\n> **Note:** " + dropped
                + (dropped == 1 ? " new finding was" : " new findings were") + " not posted: from the round limit (round "
                + round.number() + ") only a new Blocker, or a new Major on a line changed" + changedSince
                + ", is posted. " + (dropped == 1 ? "It does" : "They do") + " not block.";
    }

    private static String shortSha(String sha) {
        return sha.length() > SHORT_SHA ? sha.substring(0, SHORT_SHA) : sha;
    }
}
