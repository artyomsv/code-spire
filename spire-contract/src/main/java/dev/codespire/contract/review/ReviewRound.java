package dev.codespire.contract.review;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Which round of a pull request's review this is, and the repository's "Only Major and above block from round"
 * threshold (round-aware re-review, spec §1-§3). {@code number} counts the pull request's posted reviews, this one
 * included, from 1. {@code majorBlocksFrom} is {@link #NEVER} or 2 to 6. A command that carries no round (an
 * orchestrator from before rounds) is reviewed as today.
 */
public record ReviewRound(int number, int majorBlocksFrom) {

    /** How a round is reviewed. */
    public enum Mode {
        /** The first review: the whole pull request. */
        FULL,
        /** A later round below the threshold: findings of every severity on the changed lines. */
        DELTA,
        /** From the threshold: as {@link #DELTA}, and only Major and above block. */
        MAJOR_BLOCKS
    }

    /** The threshold value that never raises the blocking level. */
    public static final int NEVER = 0;

    /** The lowest and highest threshold a repository may set, besides {@link #NEVER}. */
    public static final int MIN_THRESHOLD = 2;
    public static final int MAX_THRESHOLD = 6;

    public ReviewRound {
        if (number < 1) {
            throw new IllegalArgumentException("A review round counts from 1, not " + number);
        }
        if (majorBlocksFrom != NEVER && (majorBlocksFrom < MIN_THRESHOLD || majorBlocksFrom > MAX_THRESHOLD)) {
            throw new IllegalArgumentException("A round threshold is 0 (never) or 2 to 6, not " + majorBlocksFrom);
        }
    }

    /** The mode this round is reviewed in. */
    @JsonIgnore
    public Mode mode() {
        if (number <= 1) {
            return Mode.FULL;
        }
        if (majorBlocksFrom == NEVER || number < majorBlocksFrom) {
            return Mode.DELTA;
        }
        return Mode.MAJOR_BLOCKS;
    }

    /** Whether only Major and above block in this round. */
    @JsonIgnore
    public boolean majorBlocks() {
        return mode() == Mode.MAJOR_BLOCKS;
    }
}
