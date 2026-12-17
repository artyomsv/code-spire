package dev.codespire.orchestrator.repository;

/**
 * "Only Major and above block from round" (V134, round-aware re-review): the round of a pull request's review from
 * which only findings at Major and above are posted and block approval. {@link #NEVER} keeps the repository's "Block approval
 * at" in every round.
 */
public final class MajorBlocksFromRound {

    /** Every repository's threshold unless it chooses another (the operator's decision, 2026-12-17). */
    public static final int DEFAULT = 2;

    /** Never raise the blocking level. */
    public static final int NEVER = 0;

    private MajorBlocksFromRound() {
    }

    /** The checked value of an update, where null means no choice and stays null. */
    static Integer chosen(Integer value) {
        return value == null ? null : parse(value);
    }

    /** The value as stored: null is {@link #DEFAULT}; 0 or 2 to 6 are themselves; anything else is refused. */
    public static int parse(Integer value) {
        if (value == null) {
            return DEFAULT;
        }
        if (value == NEVER || (value >= 2 && value <= 6)) {
            return value;
        }
        throw new IllegalArgumentException("Only Major and above block from round: choose 0 (never) or 2 to 6, not "
                + value);
    }
}
