package dev.codespire.kafka;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.common.TopicPartition;

/** Real interceptor and availability probe, with only the elapsed time under test control. */
public final class ControlClock extends DeliveryTracker {
    private final AtomicLong now;
    private final CountDownLatch readable = new CountDownLatch(1);

    public ControlClock() {
        this(new AtomicLong());
    }

    private ControlClock(AtomicLong now) {
        super(now::get);
        this.now = now;
    }

    @Override
    synchronized void confirmed(TopicPartition partition, Candidate candidate, boolean available) {
        super.confirmed(partition, candidate, available);
        if (candidate.since != null) {
            readable.countDown();
        }
    }

    public void advanceAfterConfirmation() throws InterruptedException {
        if (!readable.await(20, TimeUnit.SECONDS)) {
            throw new AssertionError("the broker record was never confirmed");
        }
        now.addAndGet(BacklogHealth.TIMEOUT);
    }
}
