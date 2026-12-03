package dev.codespire.orchestrator.readmodel;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

/**
 * The filter chips of the reviews list, besides All. Every review falls under exactly one, or a row exists that no chip
 * can reach (a refused review once did). The rule lives here once, as Java and as SQL; {@code ReviewChipTest} holds the
 * known statuses to the dashboard's {@code ReviewStatus} and {@code ReviewChipSqlParityIT} holds the two forms together.
 *
 * <ul>
 *   <li>A review waiting for its checks is on its way: Reviewing.</li>
 *   <li>A degraded run is {@code completed} but produced nothing, so it needs a decision: Needs attention. The flag
 *       outlives the run that set it, so it counts only on a completed review.</li>
 *   <li>A refused review raises no other surface, so it is in Needs attention too.</li>
 *   <li>An observed pull request asks nothing of anyone: Closed (operator's decision, 2026-12-02).</li>
 *   <li>A status this rule does not know is in Needs attention, so a new status is seen, never hidden.</li>
 * </ul>
 */
public enum ReviewChip {
    REVIEWING("reviewing"),
    COMPLETED("completed"),
    NEEDS_ATTENTION("failed"),
    CLOSED("closed");

    /** The filter that is no chip: every row. */
    public static final String ALL = "all";

    public static final Set<String> KNOWN_STATUSES = Set.of("reviewing", "waiting_for_checks", "completed", "failed",
            "refused", "cancelled", "superseded", "skipped", "observed");

    private static final Set<String> REVIEWING_STATUSES = Set.of("reviewing", "waiting_for_checks");
    private static final Set<String> CLOSED_STATUSES = Set.of("cancelled", "superseded", "skipped", "observed");

    /** The same rule over {@code review_status rs}, giving the chip's wire id. */
    public static final String SQL = """
            (CASE WHEN rs.status IN ('reviewing', 'waiting_for_checks') THEN 'reviewing'
                  WHEN rs.status = 'completed' AND NOT rs.degraded THEN 'completed'
                  WHEN rs.status IN ('cancelled', 'superseded', 'skipped', 'observed') THEN 'closed'
                  ELSE 'failed' END)""";

    private final String id;

    ReviewChip(String id) {
        this.id = id;
    }

    /** The wire id the dashboard uses for this chip. */
    public String id() {
        return id;
    }

    public static ReviewChip of(String status, boolean degraded) {
        if (REVIEWING_STATUSES.contains(status)) {
            return REVIEWING;
        }
        if ("completed".equals(status) && !degraded) {
            return COMPLETED;
        }
        if (CLOSED_STATUSES.contains(status)) {
            return CLOSED;
        }
        return NEEDS_ATTENTION;
    }

    /** The chip a filter names; empty for All. An unknown filter is empty too: the caller refuses it. */
    public static Optional<ReviewChip> byId(String id) {
        return Arrays.stream(values()).filter(chip -> chip.id.equals(id)).findFirst();
    }
}
