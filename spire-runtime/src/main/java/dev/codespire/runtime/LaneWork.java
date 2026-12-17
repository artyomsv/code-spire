package dev.codespire.runtime;

/** The kinds of run the build lane launches, for an arm that can run some of them and not others. */
public enum LaneWork {

    /** A specification or plan run: read-only, with no write credential, and destroyed with its result. */
    DRAFT,

    /** A run whose publisher pushes as soon as the arm can: {@code /fix} and a manual run. */
    PUSHING_RUN,

    /** A build, a plan step or a land fix: its checkpoint is held, and published later. */
    HELD_BUILD
}
