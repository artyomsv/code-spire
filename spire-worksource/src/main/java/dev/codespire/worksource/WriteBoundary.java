package dev.codespire.worksource;

import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The line between the reads and the write of one call to an adapter, for a caller that does not wait for ever. The
 * adapter crosses it at the end of {@link WorkSourceException#beforeWrite}; the caller closes it when it stops waiting.
 * Only one of them wins, so a caller that closed it first knows that no write was sent and that none will be.
 */
public final class WriteBoundary {
    /** UNDECLARED: the adapter did not say that it only reads, so a write is possible. */
    private enum State { UNDECLARED, READING, CROSSED, CLOSED }

    private static final ScopedValue<WriteBoundary> CURRENT = ScopedValue.newInstance();
    private final AtomicReference<State> state = new AtomicReference<>(State.UNDECLARED);

    /** Runs the adapter call on this thread, with this boundary in force. */
    public <T> T call(Callable<T> call) throws Exception { return ScopedValue.where(CURRENT, this).call(call::call); }

    /** The caller stops waiting. The answer says whether the write is ruled out. */
    public WorkSourceException stopWaiting() {
        boolean closed = state.compareAndSet(State.READING, State.CLOSED);
        return new WorkSourceException(closed ? "The tracker did not answer in time; no write was sent."
                : "Tracker effect outcome is unknown", false, null, closed);
    }

    static void reading() {
        if (CURRENT.isBound()) CURRENT.get().state.compareAndSet(State.UNDECLARED, State.READING);
    }

    /** Refuses the write when the caller has already been told that there is none. */
    static void cross() {
        if (!CURRENT.isBound()) return;
        AtomicReference<State> state = CURRENT.get().state;
        if (!state.compareAndSet(State.READING, State.CROSSED) && state.get() == State.CLOSED)
            throw new WorkSourceException("The caller stopped waiting; no write was sent.");
    }
}
