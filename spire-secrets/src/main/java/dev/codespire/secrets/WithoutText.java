package dev.codespire.secrets;

/**
 * A failure as a log may have it: its class and its stack, never its message. The text of a parser, of a database or of an
 * HTTP client can hold a part of what it read, and next to a build store that is a key or a signed link.
 */
public final class WithoutText extends RuntimeException {

    /** A cause chain can be a circle. */
    private static final int MAX_CAUSES = 5;

    private WithoutText(String type) {
        super(type + " (its message is withheld)");
    }

    /** The causes are named by their class too: which one it was is often all that tells two faults apart. */
    public static WithoutText of(Throwable failure) {
        StringBuilder types = new StringBuilder(failure.getClass().getName());
        Throwable cause = failure.getCause();
        for (int depth = 0; cause != null && depth < MAX_CAUSES; depth++) {
            types.append(", caused by ").append(cause.getClass().getName());
            cause = cause.getCause();
        }
        WithoutText shown = new WithoutText(types.toString());
        shown.setStackTrace(failure.getStackTrace());
        return shown;
    }
}
