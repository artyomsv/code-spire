package dev.codespire.runtime;

/**
 * The runtime will not run this unit; nothing was created. The same spec is refused again, so the worker reports it
 * as a bad command with the runtime's own detail.
 */
public final class UnitRefusedException extends RuntimeException {

    private final String detail;

    public UnitRefusedException(String runId, String detail) {
        super("the runtime refused run " + runId + ": " + detail);
        this.detail = detail;
    }

    /** A short name for why, chosen by the runtime. */
    public String detail() {
        return detail;
    }
}
