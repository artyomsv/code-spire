package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.GenerateReview;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.command.ActionCommand.PostComments;

/**
 * The commit part of a claim's slot. The rounds of one commit share its claims, so a push back to it finds the answer that
 * was paid for. A round that started afresh there (Re-run, Continue, a restart) has claims of its own: a command of an
 * older round can still claim or store something late, and the newer round must not find it (artyomsv/code-spire#783).
 */
final class ClaimSpace {

    /** Part of stored keys: another value loses every claim of a fresh round. */
    private static final String ROUND_SEPARATOR = PostComments.CLAIM_ROUND_SEPARATOR;

    private ClaimSpace() {
    }

    static String of(GenerateReview command) {
        return of(command.commit(), command.claimRound());
    }

    static String of(MergeFindings command) {
        return of(command.commit(), command.claimRound());
    }

    static String of(PostComments command) {
        return of(command.commit(), command.claimRound());
    }

    private static String of(String commit, int claimRound) {
        return claimRound > 0 ? commit + ROUND_SEPARATOR + claimRound : commit;
    }
}
