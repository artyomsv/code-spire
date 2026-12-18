package dev.codespire.runtime;

/** The kinds of run the build lane launches, for an arm that can run some of them and not others. */
public enum LaneWork {

    /** A specification or plan run: read-only, with no write credential, and destroyed with its result. */
    DRAFT,

    /** A run whose publisher pushes as soon as the arm can: {@code /fix} and a manual run. */
    PUSHING_RUN,

    /** An item's first build, from the base and on a new branch: its checkpoint is held, and published later. */
    HELD_BUILD,
    /**
     * A held build that starts from another run's checkpoint, or works on a branch that was delivered: a later plan step,
     * a retried build, a land fix. It needs what another run kept.
     */
    CONTINUED_BUILD
}
