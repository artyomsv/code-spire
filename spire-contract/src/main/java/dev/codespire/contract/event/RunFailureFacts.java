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
 * @param beforeStart true when the worker refused the run before it made anything for it, so nothing can have been spent;
 *                  null when nobody said so, as an older worker, which is not the same as a run that began
 */
public record RunFailureFacts(String code, String message, String sessionId, String requestId, Boolean pushed,
                              Boolean beforeStart) {

    public static final int MAX_CODE_CHARS = 120;

    /** The only cut of a message: the harness modules hand it over whole, because no scrub finds half of a credential. */
    public static final int MAX_MESSAGE_CHARS = 1_000;

    public static final int MAX_ID_CHARS = 200;

    public static final RunFailureFacts NONE = new RunFailureFacts(null, null, null, null, null);

    /** Of a run that was refused before anything was made for it. */
    public static final RunFailureFacts BEFORE_START = new RunFailureFacts(null, null, null, null, null, true);

    private static final String CUT = "\u2026";

    /** New facts that do not say whether the run began. */
    public RunFailureFacts(String code, String message, String sessionId, String requestId, Boolean pushed) {
        this(code, message, sessionId, requestId, pushed, null);
    }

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
        return new RunFailureFacts(code, message, sessionId, requestId, reached, beforeStart);
    }

    /** Not a getter by its name, or the wire would carry it. */
    public boolean saysBeforeStart() {
        return Boolean.TRUE.equals(beforeStart);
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
