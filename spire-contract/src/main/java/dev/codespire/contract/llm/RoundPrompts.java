package dev.codespire.contract.llm;

import dev.codespire.contract.review.ReviewRound;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The locked texts a round adds to a review's system message (round-aware re-review, spec §4). From round 2 the model
 * reads only what changed since the last reviewed head, and is told so; from the repository's round threshold it gets
 * one severity sentence, since Minor then no longer blocks. It never names what does block: that is the repository's
 * "Block approval at" (Blocker by default), which the verdict applies (review of PR #535). Reconcile, on both paths, judges each prior finding
 * as it was written. No text tells the model to report less on new lines: new code is always reviewed fully.
 */
public final class RoundPrompts {

    static final String DELTA = "This pull request was reviewed before, at commit %s. The diff below holds only the "
            + "parts of the pull request that changed since then. Report new findings only on lines this diff adds or "
            + "changes. Read the rest of each file, and the callers, to judge them.";

    /**
     * Review of PR #535: no definition of its own. A rule such as "an unlikely input is MINOR" would grade a rare data
     * loss below the line that blocks; the review prompt's own severity definitions stay the only ones.
     */
    public static final String SEVERITY = "From this round a Minor finding no longer blocks approval. Grade each "
            + "finding by the severity definitions above, as strictly as before: never raise a finding to MAJOR only so "
            + "that it blocks, and never lower one below its definition.";

    /** The same request from the Blocker threshold, where a wrong grade decides whether a finding is seen at all. */
    public static final String BLOCKERS_ONLY = "From this round only a new BLOCKER is posted. Grade each finding by the "
            + "severity definitions above, as strictly as before: never raise a finding to BLOCKER only so that it is "
            + "posted, and never lower one below its definition.";

    public static final String AS_WRITTEN = "Judge each prior finding as it was written. When the failure scenario it "
            + "states no longer happens, it is resolved, even if other code nearby could still fail; a different failure "
            + "scenario is a new finding, never a reason for \"still-open\".";

    /** A commit id as a forge gives it; anything else never reaches a prompt or a shell command. */
    private static final Pattern COMMIT_ID = Pattern.compile("[0-9a-fA-F]{7,64}");

    private RoundPrompts() {
    }

    /**
     * The locked RECONCILE suffix's contract part: the "as written" rule first, so a repository's own RECONCILE text
     * still judges each prior finding as written (spec §4).
     */
    static String reconcileSuffix(String contract) {
        return AS_WRITTEN + "\n\n" + contract;
    }

    /** Whether {@code value} is a commit id, the only prior head a prompt may name. */
    public static boolean isCommitId(String value) {
        return value != null && COMMIT_ID.matcher(value).matches();
    }

    /** The severity sentence of a round; empty before the thresholds and for no round. */
    public static String severity(ReviewRound round) {
        if (round == null) {
            return "";
        }
        return switch (round.mode()) {
            case FULL, DELTA -> "";
            case MAJOR_BLOCKS -> SEVERITY;
            case BLOCKERS_ONLY -> BLOCKERS_ONLY;
        };
    }

    /**
     * The round's text for the system message: the delta paragraph when the model reads the change since
     * {@code deltaFrom} (ignored unless it is a commit id), then the severity sentence of {@code round}.
     * Empty when neither applies, so a review without a round renders exactly as before.
     */
    public static String text(String deltaFrom, ReviewRound round) {
        List<String> parts = new ArrayList<>(2);
        if (isCommitId(deltaFrom)) {
            parts.add(DELTA.formatted(deltaFrom));
        }
        if (!severity(round).isEmpty()) {
            parts.add(severity(round));
        }
        return String.join("\n\n", parts);
    }
}
