package dev.codespire.runtime;

/**
 * How far a sign-in unit's start has come, as an arm can see it. Reported through the callback of
 * {@link SignInRuntime#start}, only after the unit was created by that call, each step at most once and never out of
 * order. A step the arm did not see (two reads fell on either side of it) is skipped, not reported late.
 *
 * <p>The names are the wire's step tokens; the caller maps a step by its {@link #name()}. Not every arm sees every
 * step: one with no placement or seal reports only {@link #UNIT_CREATED} and {@link #WAITING_FOR_CODE}.
 */
public enum SignInStep {
    /** The unit exists, and this start owns it. */
    UNIT_CREATED,
    /** The unit is placed on a node. */
    PLACED,
    /** The unit's network seal is being checked. */
    SEAL_RUNNING,
    /** The unit's network seal holds. */
    SEAL_PASSED,
    /** The sign-in command's container is being started; its node may still be downloading the image. */
    TOOL_STARTING,
    /** The sign-in command runs; its output carries the code. */
    WAITING_FOR_CODE
}
