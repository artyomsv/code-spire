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
        return new WorkLimitRaise.Numbers(3600, value, value, value, value, value);
    }

    @Test
    void aNumberThatABrowserCannotReadExactlyIsShownAsTheLargestOne() {
        assertEquals(numbers(LARGEST_IN_A_BROWSER), WorkLimitRaise.Numbers.of(limits(Long.MAX_VALUE)));
        assertEquals(numbers(LARGEST_IN_A_BROWSER), WorkLimitRaise.Numbers.of(limits(LARGEST_IN_A_BROWSER + 1)));
    }

    @Test
    void aNumberThatABrowserReadsExactlyIsNotChanged() {
        assertEquals(numbers(LARGEST_IN_A_BROWSER), WorkLimitRaise.Numbers.of(limits(LARGEST_IN_A_BROWSER)));
        assertEquals(numbers(15), WorkLimitRaise.Numbers.of(limits(15)));
    }

    @Test
    void aRaiseThatNamesNoProfilesIsReadWithNone() throws Exception {
        WorkLimitRaise read = new ObjectMapper().readValue(
                "{\"extraRuns\":5,\"adopted\":false,\"operator\":\"TEST-operator\",\"note\":\"TEST-note\"}", WorkLimitRaise.class);

        assertEquals(new WorkLimitRaise(5, false, null, null, "TEST-operator", "TEST-note", List.of()), read);
    }
}
