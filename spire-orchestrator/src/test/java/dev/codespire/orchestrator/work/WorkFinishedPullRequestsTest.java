package dev.codespire.orchestrator.work;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which completed items are read next. {@link WorkFinishedPullRequestsIT} has the reads themselves. */
class WorkFinishedPullRequestsTest {
    private static final Instant NOW = Instant.EPOCH;

    @Test
    void onePassTakesAFewItems() {
        assertEquals(List.of("1", "2", "3", "4", "5"), WorkFinishedPullRequests.next(List.of("1", "2", "3", "4", "5", "6"), Map.of(), NOW));
    }

    @Test
    void anItemThatWasNeverAskedForGoesBeforeAllThatFailed() {
        List<String> unread = List.of("1", "2", "3", "4", "5", "never");
        Map<String, Instant> failed = Map.of("1", NOW, "2", NOW, "3", NOW, "4", NOW, "5", NOW);
        assertEquals("never", WorkFinishedPullRequests.next(unread, failed, NOW).getFirst());
    }

    @Test
    void theItemThatWaitedLongestIsRetriedFirst() {
        Map<String, Instant> failed = Map.of("newer", NOW, "older", NOW.minusSeconds(1), "waits", NOW.plusSeconds(1));
        assertEquals(List.of("older", "newer"), WorkFinishedPullRequests.next(List.of("newer", "waits", "older"), failed, NOW));
    }
}
