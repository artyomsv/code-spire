package dev.codespire.worksource;

import java.time.Instant;
import java.util.function.Supplier;

/** Safe capability/read failure. Adapters must not put credentials or tracker bodies in the message. */
public final class WorkSourceException extends RuntimeException {
    private final boolean accessLost;
    private final boolean nothingWritten;
    /** When the tracker takes requests again, or null when a rate limit was not the reason. */
    private final Instant retryAt;

    public WorkSourceException(String safeReason) { this(safeReason, false, null); }

    public WorkSourceException(String safeReason, boolean accessLost) { this(safeReason, accessLost, null); }

    public WorkSourceException(String safeReason, Instant retryAt) { this(safeReason, false, retryAt); }

    /**
     * @param accessLost the tracker itself refused the account: 401, 404, a 403 that is no rate limit, or a 410 of a ticket or of
     *     the ticket list
     * @param retryAt when the tracker takes requests again, or null when a rate limit was not the reason
     */
    public WorkSourceException(String safeReason, boolean accessLost, Instant retryAt) { this(safeReason, accessLost, retryAt, false); }

    WorkSourceException(String safeReason, boolean accessLost, Instant retryAt, boolean nothingWritten) {
        super(safeReason);
        this.accessLost = accessLost;
        this.retryAt = retryAt;
        this.nothingWritten = nothingWritten;
    }

    /**
     * Runs the reads an adapter makes before a write. A failure here proves that the write was never sent, and so does a
     * caller that stopped waiting before the reads ended: see {@link WriteBoundary}.
     */
    public static <T> T beforeWrite(Supplier<T> reads) {
        WriteBoundary.reading();
        try {
            T read = reads.get();
            WriteBoundary.cross();
            return read;
        }
        catch (RuntimeException failure) {
            if (failure instanceof WorkSourceException safe) throw new WorkSourceException(safe.getMessage(), safe.accessLost, safe.retryAt, true);
            throw new WorkSourceException("The tracker could not be read; no write was sent.", false, null, true);
        }
    }

    public boolean accessLost() { return accessLost; }

    /** Whether the write may be tried again. False means unknown, never that a write happened. */
    public boolean nothingWritten() { return nothingWritten; }

    public Instant retryAt() { return retryAt; }

    /** The time a failure carries, or null: for a caller that catches more than this type. */
    public static Instant retryAtOf(Throwable failure) {
        return failure instanceof WorkSourceException safe ? safe.retryAt : null;
    }
}
