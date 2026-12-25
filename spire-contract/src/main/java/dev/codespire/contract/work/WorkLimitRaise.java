package dev.codespire.contract.work;

import java.util.List;

/**
 * An admin's decision to raise the limits of one admitted item (artyomsv/code-spire#755). {@code extraRuns} is state: the
 * total of all grants of the item, which every later event carries. The other components describe the latest raise only.
 *
 * @param profiles every profile whose limits took part in {@code to}, not only the one the item shows as selected
 */
public record WorkLimitRaise(long extraRuns, boolean adopted, Numbers from, Numbers to, String operator, String note,
                             List<ProfileRef> profiles) {
    public WorkLimitRaise {
        if (extraRuns < 0) throw new IllegalArgumentException("Granted runs cannot be negative, but were " + extraRuns);
        profiles = profiles == null ? List.of() : List.copyOf(profiles);
    }

    /** One version of a profile, as a person knows it. */
    public record ProfileRef(String name, long version) {
        /** @return null for no profile */
        public static ProfileRef of(WorkPolicy.Profile profile) {
            return profile == null ? null : new ProfileRef(profile.name(), profile.version());
        }
    }

    /**
     * The six numeric limits, without the protected paths, as an admin sees and confirms them. A browser reads a JSON number
     * exactly only up to {@link #LARGEST}, so a larger limit is shown, compared and recorded as that.
     */
    public record Numbers(long gateTtlSeconds, long maxRunsPerItem, long maxStepsPerPlan, long maxWallClockSeconds,
                          long maxCostMillicents, long maxCallsPerItem) {
        /** 2^53 - 1. */
        public static final long LARGEST = 9_007_199_254_740_991L;

        public static Numbers of(WorkPolicyLimits limits) {
            return new Numbers(shown(limits.gateTtlSeconds()), shown(limits.maxRunsPerItem()), shown(limits.maxStepsPerPlan()),
                    shown(limits.maxWallClockSeconds()), shown(limits.maxCostMillicents()), shown(limits.maxCallsPerItem()));
        }

        private static long shown(long limit) {
            return Math.min(limit, LARGEST);
        }
    }
}
