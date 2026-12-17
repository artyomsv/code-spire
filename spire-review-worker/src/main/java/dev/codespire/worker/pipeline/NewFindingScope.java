package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.DocumentPaths;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Which new findings a re-review posts (severity ladder, docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md;
 * first the scope bound of review quality increment 3). Every review path calls {@link #bound} after parsing, so the
 * posted review, the stored result and a redelivery all see the same findings. A Blocker is always posted. Below the
 * repository's Major threshold a new finding must sit on a line changed since the last reviewed head, unless it is a
 * Major; from it only a Major on a changed line is posted; from the Blocker threshold nothing else is. A finding in a
 * document is posted in the first review only. The others are counted in the summary, never listed there (a list
 * reads as work owed), and kept as {@link ReviewResult#deferred()}.
 */
final class NewFindingScope {

    /** The most findings one round keeps for later, so a result stays a small message; the most severe are kept. */
    static final int DEFERRED_MAX = 50;

    private NewFindingScope() {
    }

    /**
     * The change to bound against: {@code diff}, or no bound by line when the last posted review did not read the whole
     * change. What that review missed is new to this one, so an unchanged line says nothing about it, and a Re-run on the
     * same head would otherwise hide every Major and approve. A null round (none known) keeps the rule from before.
     */
    static InterHeadDiff scopeOf(InterHeadDiff diff, PriorRun prior, ReviewRound round) {
        return round != null && prior != null && prior.headCommit() == null ? new InterHeadDiff.NotBounded() : diff;
    }

    /** The result bounded as before rounds: below MAJOR only on the changed lines. */
    static ReviewResult bound(ReviewResult result, InterHeadDiff diff) {
        return bound(result, diff, null);
    }

    /** The result with only the new findings {@code round} posts; a null round (no round known) is a delta round. */
    static ReviewResult bound(ReviewResult parsed, InterHeadDiff diff, ReviewRound round) {
        ReviewResult result = DocumentSeverity.capped(parsed, round);
        // A full round (round 1, or the first after Re-run as full review or a retarget) bounds nothing, even with a
        // prior head.
        if (mode(round) == ReviewRound.Mode.FULL || result.findings().isEmpty()) {
            return result;
        }
        List<Finding> kept = result.findings().stream().filter(finding -> posted(finding, diff, round)).toList();
        int dropped = result.findings().size() - kept.size();
        String summary = summaryOf(result) + unreachableNote(kept, diff, round) + countNote(dropped);
        return dropped == 0 && summary.equals(summaryOf(result)) ? result
                : result.withFindings(kept).withSummary(summary)
                        .withDeferred(deferred(result.findings().stream().filter(f -> !posted(f, diff, round)).toList()));
    }

    /** The findings not posted that are worth a later look: Minor and above, the most severe first. */
    private static List<Finding> deferred(List<Finding> notPosted) {
        return notPosted.stream()
                .filter(finding -> finding.severity() != null && finding.severity().compareTo(Severity.MINOR) <= 0)
                .sorted(Comparator.comparing(Finding::severity)).limit(DEFERRED_MAX).toList();
    }

    private static ReviewRound.Mode mode(ReviewRound round) {
        return round == null ? ReviewRound.Mode.DELTA : round.mode();
    }

    private static boolean posted(Finding finding, InterHeadDiff diff, ReviewRound round) {
        if (finding.severity() == Severity.BLOCKER) {
            return true;
        }
        if (round != null && !round.documentsBlock() && DocumentPaths.isDocument(finding.path())) {
            return false;
        }
        boolean major = finding.severity() == Severity.MAJOR;
        return switch (mode(round)) {
            case FULL -> true;
            case DELTA -> major || onTheDelta(finding, diff);
            case MAJOR_BLOCKS -> major && onTheDelta(finding, diff);
            case BLOCKERS_ONLY -> false;
        };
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

    /** Said when the earlier head could not be compared and a posted finding could be on a line that did not change. */
    private static String unreachableNote(List<Finding> kept, InterHeadDiff diff, ReviewRound round) {
        Set<Severity> anywhere = mode(round) == ReviewRound.Mode.DELTA
                ? Set.of(Severity.BLOCKER, Severity.MAJOR) : Set.of(Severity.BLOCKER);
        if (!(diff instanceof InterHeadDiff.Unreachable unreachable)
                || kept.stream().allMatch(finding -> anywhere.contains(finding.severity()))) {
            return "";
        }
        return "\n\n> **Note:** the previously reviewed head `" + shortSha(unreachable.priorHead())
                + "` could not be compared, so new findings were not limited to lines changed since it.";
    }

    /** The count of the findings not posted, and nothing more: they are not work owed in this pull request. */
    static String countNote(int dropped) {
        if (dropped == 0) {
            return "";
        }
        return "\n\n> **Note:** " + dropped + (dropped == 1
                ? " new finding was not posted. It does not block and needs no change in this pull request."
                : " new findings were not posted. They do not block and need no change in this pull request.");
    }

    private static String summaryOf(ReviewResult result) {
        return result.summary() == null ? "" : result.summary();
    }

    private static String shortSha(String sha) {
        return sha.length() > 7 ? sha.substring(0, 7) : sha;
    }
}
