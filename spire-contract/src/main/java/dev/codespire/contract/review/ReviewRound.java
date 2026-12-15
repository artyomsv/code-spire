package dev.codespire.contract.review;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Which round of a pull request's review this is, the repository's "Only Major and above block from round" threshold
 * and the deployment's round limit (round-aware re-review, spec §1-§3). {@code number} counts the pull request's posted
 * reviews since the last reset, this one included, from 1. {@code majorBlocksFrom} is {@link #NEVER} or 2 to 6.
 * {@code roundLimit} is {@link #NO_LIMIT} or 2 to 20; a command from an orchestrator before the limit carries none and
 * reads as {@link #NO_LIMIT}. A command that carries no round (an orchestrator from before rounds) is reviewed as today.
 */
public record ReviewRound(int number, int majorBlocksFrom, int roundLimit) {

    /** How a round is reviewed. */
    public enum Mode {
        /** The first review: the whole pull request. */
        FULL,
        /** A later round below the threshold: findings of every severity on the changed lines. */
        DELTA,
        /** From the threshold: as {@link #DELTA}, and only Major and above block. */
        MAJOR_BLOCKS,
        /**
         * From the round limit: a new Blocker is posted anywhere, a new Major only on a changed line, and nothing else;
         * only Major and above block, at the repository's level.
         */
        LIMIT
    }

    /** The threshold value that never raises the blocking level. */
    public static final int NEVER = 0;

    /** The lowest and highest threshold a repository may set, besides {@link #NEVER}. */
    public static final int MIN_THRESHOLD = 2;
    public static final int MAX_THRESHOLD = 6;

    /** The round limit value that never stops new findings. */
    public static final int NO_LIMIT = 0;

    /** The lowest and highest round limit, besides {@link #NO_LIMIT}, and the deployment's default. */
    public static final int MIN_LIMIT = 2;
    public static final int MAX_LIMIT = 20;
    public static final int DEFAULT_LIMIT = 8;

    public ReviewRound {
        if (number < 1) {
            throw new IllegalArgumentException("A review round counts from 1, not " + number);
        }
        if (majorBlocksFrom != NEVER && (majorBlocksFrom < MIN_THRESHOLD || majorBlocksFrom > MAX_THRESHOLD)) {
            throw new IllegalArgumentException("A round threshold is 0 (never) or 2 to 6, not " + majorBlocksFrom);
        }
        if (roundLimit != NO_LIMIT && (roundLimit < MIN_LIMIT || roundLimit > MAX_LIMIT)) {
            throw new IllegalArgumentException("A round limit is 0 (never) or 2 to 20, not " + roundLimit);
        }
    }

    /** Convenience: no round limit, every round built before slice 4. Production readers pass the deployment's limit. */
    public ReviewRound(int number, int majorBlocksFrom) {
        this(number, majorBlocksFrom, NO_LIMIT);
    }

    /** Whether {@code limit} is a round limit a deployment may set: {@link #NO_LIMIT}, or 2 to 20. */
    public static boolean isLimit(int limit) {
        return limit == NO_LIMIT || (limit >= MIN_LIMIT && limit <= MAX_LIMIT);
    }

    /** The mode this round is reviewed in. */
    @JsonIgnore
    public Mode mode() {
        if (number <= 1) {
            return Mode.FULL;
        }
        if (roundLimit != NO_LIMIT && number >= roundLimit) {
            return Mode.LIMIT;
        }
        if (majorBlocksFrom == NEVER || number < majorBlocksFrom) {
            return Mode.DELTA;
        }
        return Mode.MAJOR_BLOCKS;
    }

    /** Whether only Major and above block in this round: from the threshold, and at the round limit. */
    @JsonIgnore
    public boolean majorBlocks() {
        return mode() == Mode.MAJOR_BLOCKS || mode() == Mode.LIMIT;
    }

    /** Whether this round is at the round limit: no new finding but a Blocker is posted. */
    @JsonIgnore
    public boolean atLimit() {
        return mode() == Mode.LIMIT;
    }
}
