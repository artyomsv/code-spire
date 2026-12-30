package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.CommentSink.ReviewThreadsUnread;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.worker.adapters.LlmTimeoutBudget;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The limit on when a look may start (artyomsv/code-spire#727). The looks themselves are in ReviewWorkerUncertainPostTest. */
class UncertainPostTest {

    /** The waits are 1, 2 and 4 ms; the clock moves only when a test moves it. */
    private static final long FIRST_WAIT_MS = 1;

    private final AtomicInteger looks = new AtomicInteger();

    @Test
    void responseTimeoutAndFailedReadBackStillRequireConfirmation() {
        assertTrue(UncertainPost.mayBeSaved(new UncheckedIOException(new HttpTimeoutException("TEST timeout"))));
        PostedReview accepted = new PostedReview("TEST-review", null, java.util.Map.of());
        assertTrue(UncertainPost.mayBeSaved(new ReviewThreadsUnread(accepted,
                new UncheckedIOException(new ConnectException("TEST refused")))));
    }

    @Test
    void aLookWhoseWaitWouldEndAfterTheLimitIsNotMade() {
        assertEquals(1, looksWhenTheFirstOneLeaves(1), "the second wait is 2 ms and 1 ms is left");
    }

    @Test
    void aLookThatStillStartsInTimeIsMade() {
        assertEquals(2, looksWhenTheFirstOneLeaves(3), "2 ms fit into 3 ms, the third wait of 4 ms does not");
    }

    /** The wait fits, but the thread wakes up after the limit. */
    @Test
    void aLateWakeUpMakesNoLook() {
        AtomicInteger reads = new AtomicInteger();
        settleFindingNothing(() -> reads.incrementAndGet() <= 2 ? 0 : nanos(LlmTimeoutBudget.REVIEW_LOOK_MS), () -> { });
        assertEquals(0, looks.get());
    }

    /** How many looks are made when the first one ends {@code leftMs} before the limit and finds nothing. */
    private int looksWhenTheFirstOneLeaves(long leftMs) {
        AtomicLong clock = new AtomicLong();
        settleFindingNothing(clock::get, () -> clock.set(nanos(LlmTimeoutBudget.REVIEW_LOOK_MS - leftMs)));
        return looks.get();
    }

    private void settleFindingNothing(LongSupplier clock, Runnable onLook) {
        RuntimeException failure = new UncheckedIOException("TEST post", new IOException("TEST timed out"));
        Supplier<Optional<PostedReview>> look = () -> {
            looks.incrementAndGet();
            onLook.run();
            return Optional.empty();
        };
        RuntimeException thrown = assertThrows(RuntimeException.class, () -> new UncertainPost(FIRST_WAIT_MS, clock)
                .settle(failure, new UncertainPost.Search("TEST-review", List.of(), look)));
        assertTrue(thrown.getMessage().contains("no look found it"), thrown.getMessage());
    }

    private static long nanos(long ms) {
        return Duration.ofMillis(ms).toNanos();
    }
}
