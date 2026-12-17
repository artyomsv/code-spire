package dev.codespire.orchestrator.repository;

import dev.codespire.contract.review.DocumentPaths;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;


/**
 * Which open findings hold a pull request in one round: the repository's level as the round raises it, and whether a
 * finding in a document counts (severity ladder, spec sections 1 and 2). The verdict, the land gate and the review page
 * all count with this, so they never disagree.
 *
 * @param documentsBlock when false a finding in a document counts only as a Blocker. The worker keeps a Blocker in a
 *                       document only for a security finding, so no category is needed here
 */
public record BlockingRule(BlockApprovalAt level, boolean documentsBlock) {

    /** The repository's level alone, documents included: the rule before the severity ladder. */
    public static BlockingRule at(BlockApprovalAt level) {
        return new BlockingRule(level, true);
    }

    /** The rule of {@code round}; with none known (null), {@link #at} the repository's own level. */
    public static BlockingRule of(BlockApprovalAt repositoryLevel, ReviewRound round) {
        return round == null ? at(repositoryLevel)
                : new BlockingRule(repositoryLevel.in(round), round.documentsBlock());
    }

    /** Whether an open finding holds the pull request; a finding with no path is not in a document. */
    public boolean blocks(String path, Severity severity) {
        return level.blocks(severity)
                && (documentsBlock || severity == Severity.BLOCKER || !DocumentPaths.isDocument(path));
    }
}
