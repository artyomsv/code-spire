package dev.codespire.contract.work;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What a verify attempt found for one checkpoint (M4 verify, spec §3.2). PASSED is the only outcome that
 * may authorize delivery; UNVERIFIED says the checks could not run and must never render as passed.
 */
public record WorkVerification(UUID attemptId, String head, Outcome outcome, String reason, List<CheckResult> checks) {
    public enum Outcome { PASSED, FAILED, UNVERIFIED }

    /** Bounded so an agent-controlled log cannot grow an event, a row or a screen without limit. */
    public static final int MAX_TAIL_CHARS = 64 * 1024;
    /** The item has no check commands, so there was nothing to run. */
    public static final String NO_CHECKS = "no_checks_declared";
    /** The runtime had no room for the checks: free some, or raise its quota, and retry. */
    public static final String QUOTA_FULL = "runtime_quota_full";
    /** The image of a check could not be made or pulled. The check did not run, in the agent image neither. */
    public static final String IMAGE_UNAVAILABLE = "check_image_unavailable";
    public static final Set<String> UNVERIFIED_REASONS = Set.of(NO_CHECKS, "tool_missing", "timed_out",
            "checkpoint_missing", "verify_could_not_run", QUOTA_FULL, IMAGE_UNAVAILABLE,
            // A later plan step's run failed before it was verified (M4 slice 3, decision 7): its start is kept unverified.
            "step_run_failed");
    /**
     * The unverified results a person may accept (ADR-046, amended 2026-12-20): the checkpoint is there and the checks
     * did not run on it. Not a missing checkpoint, which leaves nothing to deliver, and not a failed step run, whose
     * result names the step before it.
     */
    public static final Set<String> ACCEPTABLE_REASONS = Set.of(NO_CHECKS, "tool_missing", "timed_out", "verify_could_not_run",
            QUOTA_FULL, IMAGE_UNAVAILABLE);

    /** @param exitCode null when the container never started */
    public record CheckResult(String command, Integer exitCode, long wallMillis, String outputTail) {
        public CheckResult {
            if (command == null || command.isBlank()) throw new IllegalArgumentException("A check names its command");
            if (wallMillis < 0) throw new IllegalArgumentException("A check cannot take negative time");
            outputTail = outputTail == null ? "" : outputTail;
            if (outputTail.length() > MAX_TAIL_CHARS) throw new IllegalArgumentException("A check tail is over its cap");
        }
    }

    public WorkVerification {
        Objects.requireNonNull(attemptId, "A verification names its attempt");
        Objects.requireNonNull(outcome, "A verification has an outcome");
        if (head == null || !head.matches("[0-9a-f]{40}")) throw new IllegalArgumentException("A verification names its full head");
        checks = List.copyOf(Objects.requireNonNull(checks, "checks"));
        switch (outcome) {
            case PASSED -> {
                if (reason != null) throw new IllegalArgumentException("A passed verification has no reason");
                // Zero runnable checks must never produce the same green as zero failing ones (AUTONOMY.md).
                if (checks.isEmpty() || checks.stream().anyMatch(check -> !Integer.valueOf(0).equals(check.exitCode())))
                    throw new IllegalArgumentException("Passed means every declared check ran and exited 0");
            }
            case FAILED -> {
                if (!"check_failed".equals(reason)) throw new IllegalArgumentException("A failed verification is check_failed");
            }
            case UNVERIFIED -> {
                if (!UNVERIFIED_REASONS.contains(reason)) throw new IllegalArgumentException("Unknown unverified reason " + reason);
            }
        }
    }

    public boolean passed() { return outcome == Outcome.PASSED; }

    /** Whether a person may accept this result as it is; a failed check never is. */
    public boolean acceptable() { return outcome == Outcome.UNVERIFIED && ACCEPTABLE_REASONS.contains(reason); }
}
