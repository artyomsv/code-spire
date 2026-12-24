package dev.codespire.worker.pipeline;

import dev.codespire.worker.adapters.LlmTimeoutBudget;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The limit on when a look may start (artyomsv/code-spire#727). The looks themselves are in ReviewWorkerTest. */
class UncertainPostTest {

    /** The waits are 1, 2 and 4 ms; the clock moves only when a look moves it. */
    private static final long FIRST_WAIT_MS = 1;

    @Test
    void aLookWhoseWaitWouldEndAfterTheLimitIsNotMade() {
        assertEquals(1, looksWhenTheFirstOneLeaves(1), "the second wait is 2 ms and 1 ms is left");
    }

    @Test
    void aLookThatStillStartsInTimeIsMade() {
        assertEquals(2, looksWhenTheFirstOneLeaves(3), "2 ms fit into 3 ms, the third wait of 4 ms does not");
    }

    /** How many looks are made when the first one ends {@code leftMs} before the limit and finds nothing. */
    private static int looksWhenTheFirstOneLeaves(long leftMs) {
        AtomicLong clock = new AtomicLong();
        AtomicInteger looks = new AtomicInteger();
        RuntimeException failure = new UncheckedIOException("TEST post", new IOException("TEST timed out"));
        UncertainPost.Search search = new UncertainPost.Search("TEST-review", () -> {
            looks.incrementAndGet();
            clock.set(Duration.ofMillis(LlmTimeoutBudget.REVIEW_LOOK_MS - leftMs).toNanos());
            return Optional.empty();
        }, review -> true);
        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> new UncertainPost(FIRST_WAIT_MS, clock::get).settle(failure, search));
        assertSame(failure, thrown, "the forge answered that it holds no review");
        return looks.get();
    }
}
