package dev.codespire.contract.event;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** What a run's results refuse when they are made: the rules of a ready run, and the one about usage that all share. */
final class RunResultRules {

    private static final String FULL_HEAD = "[0-9a-f]{40}";

    private RunResultRules() {
    }

    static void requireIdentity(String runId, dev.codespire.contract.work.WorkRunBinding work, String head) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("A ready run needs its identity");
        }
        Objects.requireNonNull(work, "A ready run needs its work binding");
        if (head == null || !head.matches(FULL_HEAD)) {
            throw new IllegalArgumentException("A ready run needs its full checkpoint head");
        }
    }

    static List<String> paths(List<String> changedPaths) {
        return List.copyOf(Objects.requireNonNull(changedPaths, "changedPaths"));
    }

    /**
     * Null is "not measured". An empty map would make "measured nothing" and "measured, and it was all zero" the same
     * value: the fabricated zero that ADR-023 exists to prevent, arriving through the wire instead of the ledger.
     */
    static Map<String, Long> usage(Map<String, Long> tokenUsage) {
        if (tokenUsage == null) {
            return null;
        }
        if (tokenUsage.isEmpty()) {
            throw new IllegalArgumentException("An empty usage map is not a measurement; use null for unknown");
        }
        return Map.copyOf(tokenUsage);
    }

    /** A result written before the list existed reads as empty. */
    static List<RunResult.EgressAttempt> egress(List<RunResult.EgressAttempt> egress) {
        return egress == null ? List.of() : List.copyOf(egress);
    }

    static void requireOneEnd(String pushedRef, List<RunResult.BlockedChange> blocked) {
        if (pushedRef != null && !blocked.isEmpty()) {
            throw new IllegalArgumentException(
                    "a run cannot have both pushed and been refused: " + pushedRef + " / " + blocked);
        }
    }

    /**
     * "Read the logs" is not a failure cause (FR-F9). A failure with no named cause reaches an operator as a row that says
     * only that something went wrong.
     */
    static void requireCause(String cause) {
        if (cause == null || cause.isBlank()) {
            throw new IllegalArgumentException("a failed run must name its cause");
        }
    }

    static void requireTime(long activeWallSeconds) {
        if (activeWallSeconds < 0) {
            throw new IllegalArgumentException("Active wall time cannot be negative");
        }
    }

    /** A build that committed nothing stands where it started; from the base, the orchestrator checks the base. */
    static void requireStart(String startFromHead, String head, boolean empty) {
        if (startFromHead == null) {
            return;
        }
        if (!startFromHead.matches(FULL_HEAD)) {
            throw new IllegalArgumentException("A start head is a full checkpoint head");
        }
        if (empty && !head.equals(startFromHead)) {
            throw new IllegalArgumentException("An empty ready reports its start " + startFromHead + ", not " + head);
        }
    }
}
