package dev.codespire.runworker;

import java.util.List;
import java.util.UUID;

/**
 * What a claim on a held build's kept work answered. It is decided from the database, under {@link HeldBuildRows#lock}.
 *
 * @param checks the checks of that build which run, or whose removal is still owed: the claimant ends them first
 */
record HeldClaim(Answer answer, List<UUID> checks) {
    enum Answer {
        /** The claimant is the build's one user, once {@link #checks} have ended. */
        CLAIMED,
        /** This command was already claimed: a second delivery starts nothing. */
        REDELIVERED,
        /** Something else uses the build, or the claimant may not use it. */
        REFUSED,
        /** Only {@link #checks} are in the way, and nothing was claimed. */
        BUSY
    }

    static final HeldClaim REDELIVERED = new HeldClaim(Answer.REDELIVERED, List.of());
    static final HeldClaim REFUSED = new HeldClaim(Answer.REFUSED, List.of());

    static HeldClaim claimed(List<UUID> checks) {
        return new HeldClaim(Answer.CLAIMED, checks);
    }

    static HeldClaim busy(List<UUID> checks) {
        return new HeldClaim(Answer.BUSY, checks);
    }

    boolean isClaimed() {
        return answer == Answer.CLAIMED;
    }
}
