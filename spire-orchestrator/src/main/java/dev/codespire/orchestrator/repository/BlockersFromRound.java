package dev.codespire.orchestrator.repository;

import dev.codespire.contract.review.ReviewRound;

/**
 * "Only Blockers block from round" (V146, severity ladder): the round of a pull request's review from which a new
 * finding is posted only when it is a Blocker. An open Major from an earlier round still blocks.
 */
public final class BlockersFromRound {

    /** Every repository's threshold unless it chooses another. */
    public static final int DEFAULT = ReviewRound.DEFAULT_BLOCKERS_FROM;

    private BlockersFromRound() {
    }

    /** The checked value of an update, where null means no choice and stays null. */
    static Integer chosen(Integer value) {
        return value == null ? null : parse(value);
    }

    /** The value as stored: null is {@link #DEFAULT}; 0 or 2 to 20 are themselves; anything else is refused. */
    public static int parse(Integer value) {
        if (value == null) {
            return DEFAULT;
        }
        if (ReviewRound.isBlockersFrom(value)) {
            return value;
        }
        throw new IllegalArgumentException("Only Blockers block from round: choose 0 (never) or 2 to 20, not " + value);
    }
}
