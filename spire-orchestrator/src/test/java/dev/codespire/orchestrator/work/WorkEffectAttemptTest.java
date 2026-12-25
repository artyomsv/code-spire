package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSourceException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** What the deadline of a tracker call proves, by the place the call had reached. */
class WorkEffectAttemptTest {
    private static final Duration DEADLINE = Duration.ofSeconds(1);

    @Test
    void aDeadlineDuringTheReadsRulesTheWriteOut() throws Exception {
        CountDownLatch answer = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicBoolean written = new AtomicBoolean();

        WorkSourceException failure = assertThrows(WorkSourceException.class, () -> WorkEffectAttempt.bounded(() -> {
            try {
                WorkSourceException.beforeWrite(() -> readDeafToTheCancel(answer));
                written.set(true);
                return "TEST-sent";
            } finally { ended.countDown(); }
        }, DEADLINE));

        assertTrue(failure.nothingWritten());
        answer.countDown();
        assertTrue(ended.await(10, TimeUnit.SECONDS));
        assertFalse(written.get(), "the read ended after the deadline, and its write must not follow");
    }

    @Test
    void aDeadlineDuringTheWriteStaysUnknown() {
        assertFalse(assertThrows(WorkSourceException.class, () -> WorkEffectAttempt.bounded(() -> {
            WorkSourceException.beforeWrite(() -> "TEST-read");
            return neverAnswers();
        }, DEADLINE)).nothingWritten());
    }

    /** A Jira transition does not say where its reads end, so its deadline proves nothing. */
    @Test
    void aDeadlineOfACallThatDeclaresNoReadsStaysUnknown() {
        assertFalse(assertThrows(WorkSourceException.class,
                () -> WorkEffectAttempt.bounded(WorkEffectAttemptTest::neverAnswers, DEADLINE)).nothingWritten());
    }

    private static String neverAnswers() throws InterruptedException {
        new CountDownLatch(1).await();
        return "TEST-unreachable";
    }

    /** The worst read: the cancel does not end it, and it succeeds after the deadline. */
    private static String readDeafToTheCancel(CountDownLatch answer) {
        while (true) {
            try {
                answer.await();
                return "TEST-read";
            } catch (InterruptedException cancelled) { /* deaf on purpose */ }
        }
    }
}
