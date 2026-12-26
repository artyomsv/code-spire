package dev.codespire.contract.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class WorkLimitRaiseTest {
    private static final long LARGEST_IN_A_BROWSER = 9_007_199_254_740_991L;

    private static WorkPolicyLimits limits(long value) {
        return new WorkPolicyLimits(3600, value, value, value, value, value, Set.of());
    }

    private static WorkLimitRaise.Numbers numbers(long value) {
        return new WorkLimitRaise.Numbers(3600, value, value, value, value, value, WorkProgress.REPAIRS_PER_ITEM);
    }

    @Test
    void aNumberThatABrowserCannotReadExactlyIsShownAsTheLargestOne() {
        assertEquals(numbers(LARGEST_IN_A_BROWSER), WorkLimitRaise.Numbers.of(limits(Long.MAX_VALUE), WorkProgress.REPAIRS_PER_ITEM));
        assertEquals(numbers(LARGEST_IN_A_BROWSER), WorkLimitRaise.Numbers.of(limits(LARGEST_IN_A_BROWSER + 1), WorkProgress.REPAIRS_PER_ITEM));
        assertEquals(LARGEST_IN_A_BROWSER, WorkLimitRaise.Numbers.of(limits(15), Long.MAX_VALUE).maxRepairsPerItem());
    }

    @Test
    void aNumberThatABrowserReadsExactlyIsNotChanged() {
        assertEquals(numbers(LARGEST_IN_A_BROWSER), WorkLimitRaise.Numbers.of(limits(LARGEST_IN_A_BROWSER), WorkProgress.REPAIRS_PER_ITEM));
        assertEquals(numbers(15), WorkLimitRaise.Numbers.of(limits(15), WorkProgress.REPAIRS_PER_ITEM));
    }

    @Test
    void aRaiseThatNamesNoProfilesAndNoRepairsIsReadWithNone() throws Exception {
        WorkLimitRaise read = new ObjectMapper().readValue(
                "{\"extraRuns\":5,\"adopted\":false,\"operator\":\"TEST-operator\",\"note\":\"TEST-note\"}", WorkLimitRaise.class);

        assertEquals(new WorkLimitRaise(5, false, null, null, "TEST-operator", "TEST-note", List.of(), 0), read);
    }

    @Test
    void aRaiseAndNumbersMadeWithoutRepairsHaveNone() {
        WorkLimitRaise.Numbers numbers = new WorkLimitRaise.Numbers(3600, 5, 20, 7200, 2_000_000, 40);
        List<WorkLimitRaise.ProfileRef> profiles = List.of(new WorkLimitRaise.ProfileRef("TEST-profile", 2));

        assertEquals(new WorkLimitRaise.Numbers(3600, 5, 20, 7200, 2_000_000, 40, 0), numbers);
        assertEquals(new WorkLimitRaise(5, true, numbers, numbers, "TEST-operator", "TEST-note", profiles, 0),
                new WorkLimitRaise(5, true, numbers, numbers, "TEST-operator", "TEST-note", profiles));
    }
}
