package dev.codespire.contract.work;

import java.util.List;

/**
 * An admin's decision to raise the limits of one admitted item (artyomsv/code-spire#755). {@code extraRuns}
 * and {@code extraRepairs} are state: the totals of all grants of the item, which every later event carries. The other
 * components describe the latest raise only.
 *
 * @param profiles every profile whose limits took part in {@code to}, not only the one the item shows as selected
 */
public record WorkLimitRaise(long extraRuns, boolean adopted, Numbers from, Numbers to, String operator, String note,
                             List<ProfileRef> profiles, long extraRepairs) {
    /** A raise from before the repairs had a count: it grants none. */
    public WorkLimitRaise(long extraRuns, boolean adopted, Numbers from, Numbers to, String operator, String note, List<ProfileRef> profiles) {
        this(extraRuns, adopted, from, to, operator, note, profiles, 0);
    }

    public WorkLimitRaise {
        if (extraRuns < 0) throw new IllegalArgumentException("Granted runs cannot be negative, but were " + extraRuns);
        if (extraRepairs < 0) throw new IllegalArgumentException("Granted repairs cannot be negative, but were " + extraRepairs);
        profiles = profiles == null ? List.of() : List.copyOf(profiles);
    }

    /** The repairs of an item with {@code granted} more, stopped at the largest number. */
    public static long maxRepairs(long granted) {
        return granted > Long.MAX_VALUE - WorkProgress.REPAIRS_PER_ITEM ? Long.MAX_VALUE : WorkProgress.REPAIRS_PER_ITEM + granted;
    }

    /** One version of a profile, as a person knows it. */
    public record ProfileRef(String name, long version) {
        /** @return null for no profile */
        public static ProfileRef of(WorkPolicy.Profile profile) {
            return profile == null ? null : new ProfileRef(profile.name(), profile.version());
        }
    }

    /**
     * The six numeric limits and the repairs, without the protected paths, as an admin sees and confirms them. A browser reads a JSON number
     * exactly only up to {@link #LARGEST}, so a larger limit is shown, compared and recorded as that.
     *
     * @param maxRepairsPerItem no limit of a policy; 0 in a raise that was recorded before it
     */
    public record Numbers(long gateTtlSeconds, long maxRunsPerItem, long maxStepsPerPlan, long maxWallClockSeconds,
                          long maxCostMillicents, long maxCallsPerItem, long maxRepairsPerItem) {
        /** The numbers from before the repairs had a count; the repairs read as 0. */
        public Numbers(long gateTtlSeconds, long maxRunsPerItem, long maxStepsPerPlan, long maxWallClockSeconds,
                       long maxCostMillicents, long maxCallsPerItem) {
            this(gateTtlSeconds, maxRunsPerItem, maxStepsPerPlan, maxWallClockSeconds, maxCostMillicents, maxCallsPerItem, 0);
        }

        /** 2^53 - 1. */
        public static final long LARGEST = 9_007_199_254_740_991L;

        /** @param maxRepairs {@link WorkItemEvent#maxRepairs()} */
        public static Numbers of(WorkPolicyLimits limits, long maxRepairs) {
            return new Numbers(shown(limits.gateTtlSeconds()), shown(limits.maxRunsPerItem()), shown(limits.maxStepsPerPlan()),
                    shown(limits.maxWallClockSeconds()), shown(limits.maxCostMillicents()), shown(limits.maxCallsPerItem()),
                    shown(maxRepairs));
        }

        private static long shown(long limit) {
            return Math.min(limit, LARGEST);
        }
    }
}
