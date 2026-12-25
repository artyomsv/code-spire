package dev.codespire.contract.work;

/**
 * An admin's decision to raise the limits of one admitted item (artyomsv/code-spire#755). {@code extraRuns} is state: the
 * total of all grants of the item, which every later event carries. The other components describe the latest raise only.
 */
public record WorkLimitRaise(long extraRuns, boolean adopted, Numbers from, Numbers to, String operator, String note) {
    public WorkLimitRaise {
        if (extraRuns < 0) throw new IllegalArgumentException("Granted runs cannot be negative, but were " + extraRuns);
    }

    /** The six numeric limits, without the protected paths. */
    public record Numbers(long gateTtlSeconds, long maxRunsPerItem, long maxStepsPerPlan, long maxWallClockSeconds,
                          long maxCostMillicents, long maxCallsPerItem) {
        public static Numbers of(WorkPolicyLimits limits) {
            return new Numbers(limits.gateTtlSeconds(), limits.maxRunsPerItem(), limits.maxStepsPerPlan(),
                    limits.maxWallClockSeconds(), limits.maxCostMillicents(), limits.maxCallsPerItem());
        }
    }
}
