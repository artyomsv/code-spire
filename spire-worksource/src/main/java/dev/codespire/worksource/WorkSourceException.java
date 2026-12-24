package dev.codespire.worksource;

/** Safe capability/read failure. Adapters must not put credentials or tracker bodies in the message. */
public final class WorkSourceException extends RuntimeException {
    private final boolean accessLost;

    public WorkSourceException(String safeReason) { this(safeReason, false); }

    /** @param accessLost the tracker itself refused the account: 401, 404, 410, or a 403 that is no rate limit */
    public WorkSourceException(String safeReason, boolean accessLost) {
        super(safeReason);
        this.accessLost = accessLost;
    }

    public boolean accessLost() { return accessLost; }
}
