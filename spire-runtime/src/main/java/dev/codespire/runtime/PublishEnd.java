package dev.codespire.runtime;

import java.util.Objects;

/**
 * How {@link RunRuntime#publish} ended: what the arm knows of its publisher, never what the publisher did. That is in
 * the lines it printed.
 *
 * @param reason why, for {@link State#NOT_STARTED} and {@link State#UNREAD}; empty otherwise
 */
public record PublishEnd(State state, String reason) {

    public enum State {

        /** The publisher ran beside the agent, so there was nothing left to do. */
        BESIDE,

        /** The publisher ran after the agent and ended, and its whole log was handed over. */
        ENDED,

        /** A publisher that outlived its worker is still at work ({@link RunRuntime#abandonedPublication}). */
        RUNNING,

        /** The publisher never ran, so nothing was pushed. */
        NOT_STARTED,

        /**
         * The publisher ran, and how it ended or what it said could not be read: it may have pushed. Lines that were read
         * are handed over.
         */
        UNREAD
    }

    public PublishEnd {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(reason, "reason");
    }

    public static PublishEnd beside() {
        return new PublishEnd(State.BESIDE, "");
    }

    public static PublishEnd ended() {
        return new PublishEnd(State.ENDED, "");
    }

    public static PublishEnd running() {
        return new PublishEnd(State.RUNNING, "");
    }

    public static PublishEnd notStarted(String reason) {
        return new PublishEnd(State.NOT_STARTED, reason);
    }

    public static PublishEnd unread(String reason) {
        return new PublishEnd(State.UNREAD, reason);
    }
}
