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
