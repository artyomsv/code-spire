package dev.codespire.contract.event;

/**
 * What is known about a failed run beside its cause, each fact on its own, so no reader takes the joined detail apart
 * (artyomsv/code-spire#626). Every component may be null: null means that nobody said it, never that it did not happen.
 *
 * <p>The text is the harness's or the vendor's own and is not trusted. The worker removes credentials and email addresses
 * before it builds this record; the bounds are here, so no writer can go round them. A text that is too long is cut. An
 * identifier that is too long is dropped, because a part of one names nothing.
 *
 * @param code      the error code as the harness reported it
 * @param message   the vendor's message as it wrote it
 * @param sessionId the harness's own name for the session
 * @param requestId the vendor's id of the run's last model call
 * @param pushed    whether a commit of this run reached the forge; null when it is not known
 */
public record RunFailureFacts(String code, String message, String sessionId, String requestId, Boolean pushed) {

    public static final int MAX_CODE_CHARS = 120;

    /** The only cut of a message: the harness modules hand it over whole, because no scrub finds half of a credential. */
    public static final int MAX_MESSAGE_CHARS = 1_000;

    public static final int MAX_ID_CHARS = 200;

    public static final RunFailureFacts NONE = new RunFailureFacts(null, null, null, null, null);

    private static final String CUT = "\u2026";

    public RunFailureFacts {
        code = text(code, MAX_CODE_CHARS);
        message = text(message, MAX_MESSAGE_CHARS);
        sessionId = identifier(sessionId);
        requestId = identifier(requestId);
    }

    /** The same facts, or {@link #NONE} for a result of a worker that sent none. */
    public static RunFailureFacts orNone(RunFailureFacts facts) {
        return facts == null ? NONE : facts;
    }

    /** Rebuild carrying whether a commit reached the forge, enumerating the components once. */
    public RunFailureFacts withPushed(Boolean reached) {
        return new RunFailureFacts(code, message, sessionId, requestId, reached);
    }

    private static String text(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String stripped = value.strip();
        if (stripped.length() <= max) {
            return stripped;
        }
        int end = max - CUT.length();
        // Never half of a character: a lone surrogate is not valid text for the store or the wire.
        return stripped.substring(0, Character.isHighSurrogate(stripped.charAt(end - 1)) ? end - 1 : end) + CUT;
    }

    private static String identifier(String value) {
        return value == null || value.isBlank() || value.strip().length() > MAX_ID_CHARS ? null : value.strip();
    }
}
