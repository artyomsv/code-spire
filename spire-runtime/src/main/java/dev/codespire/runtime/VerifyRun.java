package dev.codespire.runtime;

import java.util.List;
import java.util.Objects;

/**
 * What a verify unit observed (M4): whether the checkpoint could be prepared, and each check that ran. An
 * observation, not a verdict; the run worker classifies it into passed, failed or unverified.
 *
 * @param preparedHead the head the prepare container reported, or null when it did not prepare; also set on a
 *     {@link Prepare#NO_ROOM} that came after it
 * @param timedOut whether the time limit stopped prepare or a check
 * @param imageUnavailable whether the last check of the list did not run because its image could not be pulled. The checks
 *     before it keep their results. Never for a check that ran and failed
 */
public record VerifyRun(String preparedHead, Prepare prepare, List<Check> checks, boolean timedOut,
                        boolean imageUnavailable) {
    /**
     * {@code NO_ROOM}: the runtime's quota was full, before the checkpoint was prepared or before its checks could start.
     * {@code NO_IMAGE}: the image of a check could not be made, so nothing was prepared. No runtime says it: the run worker
     * makes the images before it asks one.
     */
    public enum Prepare { PREPARED, CHECKPOINT_MISSING, FAILED, NO_ROOM, NO_IMAGE }

    /**
     * @param exitCode null when the container never started or was killed at the time limit
     * @param tail the last lines of its output, already bounded by the runtime
     */
    public record Check(Integer exitCode, long wallMillis, List<String> tail) {
        public Check {
            tail = List.copyOf(Objects.requireNonNull(tail, "tail"));
            if (wallMillis < 0) throw new IllegalArgumentException("a check cannot take negative time");
        }
    }

    /** What a verify observed whose images were all there, or that did not come so far. */
    public VerifyRun(String preparedHead, Prepare prepare, List<Check> checks, boolean timedOut) {
        this(preparedHead, prepare, checks, timedOut, false);
    }

    /** The same observation, of a verify whose last check had no image. */
    public VerifyRun withImageUnavailable() {
        return new VerifyRun(preparedHead, prepare, checks, timedOut, true);
    }

    public VerifyRun {
        Objects.requireNonNull(prepare, "prepare");
        checks = List.copyOf(Objects.requireNonNull(checks, "checks"));
        if (prepare != Prepare.PREPARED && !checks.isEmpty()) throw new IllegalArgumentException("no check runs on an unprepared checkpoint");
        if (imageUnavailable && (checks.isEmpty() || checks.getLast().exitCode() != null)) {
            throw new IllegalArgumentException("only a check that did not run can lack its image");
        }
    }
}
