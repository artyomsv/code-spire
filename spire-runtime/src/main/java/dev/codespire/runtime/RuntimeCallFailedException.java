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

    private enum Kind { FAILED, QUOTA_FULL }

    private final Kind kind;

    public RuntimeCallFailedException(String message) {
        this(message, Kind.FAILED);
    }

    private RuntimeCallFailedException(String message, Kind kind) {
        super(message, null, false, true);
        this.kind = kind;
    }

    /** The runtime refused because its quota has no room. The same call may succeed once there is some. */
    public static RuntimeCallFailedException quotaFull(String message) {
        return new RuntimeCallFailedException(message, Kind.QUOTA_FULL);
    }

    public boolean isQuotaFull() {
        return kind == Kind.QUOTA_FULL;
    }
}
