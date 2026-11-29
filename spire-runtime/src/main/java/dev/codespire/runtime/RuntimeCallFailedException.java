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

    public RuntimeCallFailedException(String message) {
        super(message, null, false, true);
    }
}
