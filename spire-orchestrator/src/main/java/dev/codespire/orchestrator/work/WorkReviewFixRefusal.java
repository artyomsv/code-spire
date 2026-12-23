package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import java.util.List;
import java.util.Set;

/**
 * Why the push gate published nothing of a review fix's build (artyomsv/code-spire#694), as the operator reads it.
 *
 * @param reason the item's hand-off reason
 * @param note   the protected files that refused it, or null when the reason says everything
 */
record WorkReviewFixRefusal(String reason, String note) {
    static final String PROTECTED_PATHS = "review_fix_protected_paths";
    static final String MERGE_MISSING = "review_fix_merge_missing";
    /** The base's commit is not in the build, or conflict marks are left in it: either way the merge is not done. */
    private static final Set<String> NOT_MERGED = Set.of("BASE_TIP_UNAVAILABLE", "MERGE_UNRESOLVED");
    private static final int PATHS_NAMED = 10;

    /** Null when the gate did not refuse {@code result}. */
    static WorkReviewFixRefusal of(RunResult result) {
        return switch (result) {
            case RunResult.RunFinished finished when finished.refused() -> new WorkReviewFixRefusal(PROTECTED_PATHS, named(finished.blocked()));
            case RunResult.RunFailed failed when NOT_MERGED.contains(failed.cause()) -> new WorkReviewFixRefusal(MERGE_MISSING, null);
            default -> null;
        };
    }

    private static String named(List<RunResult.BlockedChange> blocked) {
        List<String> paths = blocked.stream().map(RunResult.BlockedChange::path).distinct().toList();
        String named = String.join(", ", paths.subList(0, Math.min(paths.size(), PATHS_NAMED)));
        return paths.size() <= PATHS_NAMED ? named : named + " and " + (paths.size() - PATHS_NAMED) + " more";
    }
}
