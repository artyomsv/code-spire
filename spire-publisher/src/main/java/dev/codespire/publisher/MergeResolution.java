package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;

import java.io.IOException;
import java.util.List;

/**
 * Whether the agent resolved the conflicts of the base merge init made (artyomsv/code-spire#694). Init commits a conflict
 * with its marks, so the agent's first saves hold them: that is no checkpoint, and no reason to stop the agent either.
 * Only the last bundle decides.
 */
final class MergeResolution {

    /** How many files with conflict marks a failure names. */
    private static final int FILES_NAMED = 10;

    private final PublishRepo repo;

    private final String baseCommit;

    private final String mergedBaseTip;

    private List<String> unresolved = List.of();

    /** @param mergedBaseTip what init merged, or null when it merged nothing */
    MergeResolution(PublishRepo repo, String baseCommit, String mergedBaseTip) {
        this.repo = repo;
        this.baseCommit = baseCommit;
        this.mergedBaseTip = mergedBaseTip;
    }

    /** The files of {@code sha} with marks left. */
    List<String> marksIn(String sha) throws IOException {
        return mergedBaseTip == null ? List.of() : repo.conflictMarksLeft(baseCommit, sha, mergedBaseTip);
    }

    /** Remembers the marks of the bundle just judged. @return whether it holds none */
    boolean settled(List<String> marks) {
        unresolved = marks;
        return marks.isEmpty();
    }

    /** The last word, once no bundle can follow. @return whether nothing was left, which is reported when something was */
    boolean finish(OutcomeWriter outcome) {
        if (unresolved.isEmpty()) {
            return true;
        }
        outcome.failed("MERGE_UNRESOLVED", "Conflict marks are left in " + unresolved.size() + " file(s): "
                + String.join(", ", unresolved.subList(0, Math.min(unresolved.size(), FILES_NAMED))));
        return false;
    }
}
