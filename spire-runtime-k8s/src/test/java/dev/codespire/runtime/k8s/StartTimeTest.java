package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** When the time after the first proxies begins, and that it begins once. */
class StartTimeTest {

    private static final KubernetesRuntimeConfig CONFIG = MockUnits.shortConfig();
    private static final Duration PROXIES = CONFIG.unitStartTimeout();
    private static final Duration AFTER_THEM = PROXIES.plus(CONFIG.sealDeadline()).plus(CONFIG.initTimeout());

    private final StartTime time = new StartTime(CONFIG);

    /** A removal asks for the end before it knows whether it will remove anything. */
    @Test
    void askingForTheProvisionalEndLeavesTheProxiesTheirOwnTime() {
        long proxiesBy = time.proxiesEnd();

        assertTrue(time.provisionalEnd() > proxiesBy);

        StartTime.Wait wait = time.forProxies(FullNodeWait.never());
        assertEquals(PROXIES, wait.limit());
        assertEquals(proxiesBy, wait.deadline());
    }

    @Test
    void theProxiesThatAreMadeAgainShareTheTimeOfTheAgent() {
        long end = time.provisionalEnd();
        time.begin(end);

        StartTime.Wait wait = time.forProxies(FullNodeWait.never());
        assertEquals(AFTER_THEM, wait.limit());
        assertEquals(end, wait.deadline());
        assertEquals(end, time.forTheAgent(FullNodeWait.never()).deadline());
    }

    @Test
    void theTimeBeginsOnce() {
        long end = time.end();

        time.begin(end + 1);

        assertEquals(end, time.end());
        assertEquals(end, time.provisionalEnd());
    }

    /** A pod on a dead node goes only when the node is back; the create does not wait for that. */
    @Test
    void aRemovalEndsAfterAMinuteOrWithTheCreate() {
        long minute = Duration.ofSeconds(60).toNanos();

        assertEquals(minute, PairRemoval.deadline(0, 10 * minute));
        assertEquals(minute / 2, PairRemoval.deadline(0, minute / 2));
    }
}
