package dev.codespire.orchestrator.ws;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * One frame per window, naming each review once. In most cases the window is ended by hand ({@code flush}): the
 * scheduler's only thread is held by a task that never ends, so its own timer can never race the test.
 */
class ReviewChangeNoticesTest {

    private final List<String> frames = new ArrayList<>();
    private final ScheduledExecutorService neverInTime = Executors.newSingleThreadScheduledExecutor();
    private final ReviewChangeNotices notices = new ReviewChangeNotices(frames::add, neverInTime);

    @BeforeEach
    void holdTheTimer() {
        CountDownLatch never = new CountDownLatch(1);
        neverInTime.execute(() -> {
            try {
                never.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
    }

    @AfterEach
    void releaseTheTimer() {
        neverInTime.shutdownNow();
    }

    /** A notice comes after a committed write; a stopped timer must not turn into a failed write. */
    @Test
    void aStoppedTimerNeitherThrowsNorBlocksTheNextWindow() {
        ScheduledExecutorService stopped = Executors.newSingleThreadScheduledExecutor();
        stopped.shutdownNow();
        ReviewChangeNotices stopping = new ReviewChangeNotices(frames::add, stopped);

        assertDoesNotThrow(() -> stopping.changed("review::TEST-WS/a#1"));
        stopping.flush();

        assertEquals(List.of("{\"changed\":[\"review::TEST-WS/a#1\"]}"), frames);
    }

    /** One send that fails is logged; the timer thread lives on and the next window still goes out. */
    @Test
    void aFailedSendDoesNotStopLaterWindows() {
        List<String> sent = new ArrayList<>();
        ReviewChangeNotices flaky = new ReviewChangeNotices(frame -> {
            if (sent.isEmpty() && frame.contains("a#1")) {
                sent.add("TEST-refused");
                throw new IllegalStateException("TEST-connection gone");
            }
            sent.add(frame);
        }, neverInTime);

        flaky.changed("review::TEST-WS/a#1");
        assertDoesNotThrow(flaky::flush);
        flaky.changed("review::TEST-WS/b#2");
        flaky.flush();

        assertEquals(List.of("TEST-refused", "{\"changed\":[\"review::TEST-WS/b#2\"]}"), sent);
    }

    @Test
    void namesEachChangedReviewOnceInOneFrame() {
        notices.changed("review::TEST-WS/b#2");
        notices.changed("review::TEST-WS/a#1");
        notices.changed("review::TEST-WS/b#2");

        notices.flush();

        assertEquals(List.of("{\"changed\":[\"review::TEST-WS/a#1\",\"review::TEST-WS/b#2\"]}"), frames);
    }

    @Test
    void aChangeAfterTheFrameStartsANewWindow() {
        notices.changed("review::TEST-WS/a#1");
        notices.flush();
        notices.changed("review::TEST-WS/c#3");
        notices.flush();

        assertEquals(List.of("{\"changed\":[\"review::TEST-WS/a#1\"]}", "{\"changed\":[\"review::TEST-WS/c#3\"]}"),
                frames);
    }

    @Test
    void noChangeSendsNothing() {
        notices.flush();

        assertEquals(List.of(), frames);
    }

    @Test
    void theWindowEndsByItselfAfterTheBatchTime() throws Exception {
        ScheduledExecutorService realTime = Executors.newSingleThreadScheduledExecutor();
        List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        ReviewChangeNotices timed = new ReviewChangeNotices(sent::add, realTime);

        timed.changed("review::TEST-WS/a#1");
        timed.changed("review::TEST-WS/b#2");
        realTime.shutdown();
        assertEquals(true, realTime.awaitTermination(5, TimeUnit.SECONDS));

        assertEquals(List.of("{\"changed\":[\"review::TEST-WS/a#1\",\"review::TEST-WS/b#2\"]}"), sent);
    }
}
