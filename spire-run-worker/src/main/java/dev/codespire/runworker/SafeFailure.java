package dev.codespire.runworker;

/** Drop messages, suppressed exceptions and causes that may include remote output. */
final class SafeFailure {
    private SafeFailure() {}

    static Throwable of(Throwable failure) {
        var safe = new Exception(failure.getClass().getName());
        safe.setStackTrace(failure.getStackTrace());
        return safe;
    }
}
