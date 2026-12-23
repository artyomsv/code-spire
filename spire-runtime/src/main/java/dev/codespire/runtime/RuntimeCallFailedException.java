package dev.codespire.runtime;

/**
 * A call into a runtime arm failed. The message is the arm's own neutral description of what failed (which call,
 * and for an API the answer's code and reason), never the client library's text, which can carry the endpoint, the
 * request path and the raw reply.
 *
 * <p>It carries no cause, and suppression is disabled, so a worker that logs it with its stack trace logs nothing
 * more than this message.
 */
public final class RuntimeCallFailedException extends RuntimeException {

    private final boolean quotaFull;

    public RuntimeCallFailedException(String message) {
        this(message, false);
    }

    private RuntimeCallFailedException(String message, boolean quotaFull) {
        super(message, null, false, true);
        this.quotaFull = quotaFull;
    }

    /** The runtime refused because its quota has no room. The same call may succeed once there is some. */
    public static RuntimeCallFailedException quotaFull(String message) {
        return new RuntimeCallFailedException(message, true);
    }

    public boolean isQuotaFull() {
        return quotaFull;
    }
}
