package dev.codespire.contract.review;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Which round of a pull request's review this is, and the repository's severity ladder
 * (docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md): what a new finding must be to be
 * posted gets stricter by round. {@code number} counts the pull request's posted reviews since the last reset, this one
 * included, from 1. A command that carries no round (an orchestrator from before rounds) is reviewed as before rounds.
 *
 * @param majorBlocksFrom "Only Major and above block from round": {@link #NEVER} or 2 to 6
 * @param blockersFrom    "Only Blockers block from round": {@link #NEVER} or 2 to 20. An older orchestrator sends its
 *                        round limit under the name {@code roundLimit}, which reads as this
 * @param documentsBlock  whether a finding in a document may hold the pull request
 */
public record ReviewRound(int number, int majorBlocksFrom, @JsonAlias("roundLimit") int blockersFrom,
                          boolean documentsBlock) {

    /** How a round is reviewed. */
    public enum Mode {
        /** The first review: the whole pull request. */
        FULL,
        /** A later round below both thresholds: findings of every severity on the changed lines, a Major anywhere. */
        DELTA,
        /** From the Major threshold: a new Major on a changed line, or a Blocker anywhere. */
        MAJOR_BLOCKS,
        /** From the Blocker threshold: a new Blocker, anywhere. An open Major from an earlier round still blocks. */
        BLOCKERS_ONLY
    }

    /** The threshold value that never takes effect. */
    public static final int NEVER = 0;

    /** The lowest and highest Major threshold a repository may set, besides {@link #NEVER}. */
    public static final int MIN_THRESHOLD = 2;
    public static final int MAX_THRESHOLD = 6;

    /** The lowest and highest Blocker threshold, besides {@link #NEVER}, and the default. */
    public static final int MIN_BLOCKERS_FROM = 2;
    public static final int MAX_BLOCKERS_FROM = 20;
    public static final int DEFAULT_BLOCKERS_FROM = 4;

    public ReviewRound {
        if (number < 1) {
            throw new IllegalArgumentException("A review round counts from 1, not " + number);
        }
        if (majorBlocksFrom != NEVER && (majorBlocksFrom < MIN_THRESHOLD || majorBlocksFrom > MAX_THRESHOLD)) {
            throw new IllegalArgumentException("A round threshold is 0 (never) or 2 to 6, not " + majorBlocksFrom);
        }
        if (!isBlockersFrom(blockersFrom)) {
            throw new IllegalArgumentException("A Blocker threshold is 0 (never) or 2 to 20, not " + blockersFrom);
        }
    }

    /** Convenience: documents do not block, the default. */
    public ReviewRound(int number, int majorBlocksFrom, int blockersFrom) {
        this(number, majorBlocksFrom, blockersFrom, false);
    }

    /** Convenience: no Blocker threshold. */
    public ReviewRound(int number, int majorBlocksFrom) {
        this(number, majorBlocksFrom, NEVER);
    }

    /** Whether {@code round} is a Blocker threshold a repository may set: {@link #NEVER}, or 2 to 20. */
    public static boolean isBlockersFrom(int round) {
        return round == NEVER || (round >= MIN_BLOCKERS_FROM && round <= MAX_BLOCKERS_FROM);
    }

    /** The mode this round is reviewed in. */
    @JsonIgnore
    public Mode mode() {
        if (number <= 1) {
            return Mode.FULL;
        }
        if (blockersFrom != NEVER && number >= blockersFrom) {
            return Mode.BLOCKERS_ONLY;
        }
        if (majorBlocksFrom == NEVER || number < majorBlocksFrom) {
            return Mode.DELTA;
        }
        return Mode.MAJOR_BLOCKS;
    }

    /** Whether open findings below Major no longer block in this round: from either threshold. */
    @JsonIgnore
    public boolean majorBlocks() {
        return mode() == Mode.MAJOR_BLOCKS || mode() == Mode.BLOCKERS_ONLY;
    }

    /** Whether this round posts no new finding but a Blocker. */
    @JsonIgnore
    public boolean blockersOnly() {
        return mode() == Mode.BLOCKERS_ONLY;
    }
}
