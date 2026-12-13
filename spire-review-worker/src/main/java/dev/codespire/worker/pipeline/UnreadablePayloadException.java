package dev.codespire.worker.pipeline;

/**
 * A sealed idempotency payload that cannot be opened (another keyset, a row moved): lasting, so sending the command
 * again cannot help. A database fault while reading is not this; it stays a plain {@link IllegalStateException} and is
 * retried (review of PR artyomsv/code-spire#542).
 */
final class UnreadablePayloadException extends IllegalStateException {

    UnreadablePayloadException(String message) {
        super(message);
    }
}
