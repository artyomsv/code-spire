package dev.codespire.contract.llm;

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

    public static final String SEVERITY = "From this round a Minor finding no longer blocks approval, so grade "
            + "severity strictly: MAJOR is a bug or risk a user meets in ordinary use; a failure that needs an unlikely "
            + "input is MINOR.";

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

    /**
     * The round's text for the system message: the delta paragraph when the model reads the change since
     * {@code deltaFrom} (ignored unless it is a commit id), then the severity sentence when only Major and above block.
     * Empty when neither applies, so a review without a round renders exactly as before.
     */
    public static String text(String deltaFrom, boolean majorBlocks) {
        List<String> parts = new ArrayList<>(2);
        if (isCommitId(deltaFrom)) {
            parts.add(DELTA.formatted(deltaFrom));
        }
        if (majorBlocks) {
            parts.add(SEVERITY);
        }
        return String.join("\n\n", parts);
    }
}
