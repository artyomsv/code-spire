package dev.codespire.worksource;

import java.util.function.Supplier;

/** Safe capability/read failure. Adapters must not put credentials or tracker bodies in the message. */
public final class WorkSourceException extends RuntimeException {
    private final boolean accessLost;
    private final boolean nothingWritten;

    public WorkSourceException(String safeReason) { this(safeReason, false); }

    /**
     * @param accessLost the tracker itself refused the account: 401, 404, a 403 that is no rate limit, or a 410 of a ticket or of
     *     the ticket list
     */
    public WorkSourceException(String safeReason, boolean accessLost) { this(safeReason, accessLost, false); }

    WorkSourceException(String safeReason, boolean accessLost, boolean nothingWritten) {
        super(safeReason);
        this.accessLost = accessLost;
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
            if (failure instanceof WorkSourceException safe) throw new WorkSourceException(safe.getMessage(), safe.accessLost, true);
            throw new WorkSourceException("The tracker could not be read; no write was sent.", false, true);
        }
    }

    public boolean accessLost() { return accessLost; }

    /** Whether the write may be tried again. False means unknown, never that a write happened. */
    public boolean nothingWritten() { return nothingWritten; }
}
