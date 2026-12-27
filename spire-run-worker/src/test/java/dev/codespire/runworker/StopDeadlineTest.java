package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** One clock for the whole stop. */
class StopDeadlineTest {

    private final AtomicLong now = new AtomicLong();

    private final StopDeadline deadline = deadline();

    private StopDeadline deadline() {
        StopDeadline bean = new StopDeadline();
        bean.budget = Duration.ofSeconds(45);
        bean.nanoTime = now::get;
        return bean;
    }

    @Test
    void aLaterPartGoesOnWithWhatIsLeft() {
        deadline.begin();
        now.set(Duration.ofSeconds(40).toNanos());
        deadline.begin();

        assertEquals(Duration.ofSeconds(5), deadline.timeLeft());
    }

    @Test
    void nothingIsLeftAfterTheEnd() {
        deadline.begin();
        now.set(Duration.ofSeconds(46).toNanos());

        assertEquals(Duration.ZERO, deadline.timeLeft());
    }
}
