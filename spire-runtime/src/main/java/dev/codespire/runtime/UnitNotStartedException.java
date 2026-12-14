package dev.codespire.runtime;

/**
 * The unit's agent never started. The arm removes what it had created; when it could not, the unit stays discoverable,
 * so the orphan watchdog can. The detail is the run's failure detail, and the only place an operator can read why.
 */
public final class UnitNotStartedException extends RuntimeException {

    private final String detail;

    private final boolean imageProblem;

    private UnitNotStartedException(String detail, boolean imageProblem) {
        super(detail);
        this.detail = detail;
        this.imageProblem = imageProblem;
    }

    /** The runtime could not start the unit: the cause is the runtime, not the image. */
    public static UnitNotStartedException runtime(String detail) {
        return new UnitNotStartedException(detail, false);
    }

    /** A container could not get its image: the cause is the image, not the runtime. */
    public static UnitNotStartedException imageProblem(String detail) {
        return new UnitNotStartedException(detail, true);
    }

    public String detail() {
        return detail;
    }

    /** True when a container could not get its image: the cause is the image, not the runtime. */
    public boolean imageProblem() {
        return imageProblem;
    }
}
