package dev.codespire.runworker;

import io.smallrye.mutiny.TimeoutException;
import io.smallrye.reactive.messaging.kafka.KafkaClientService;
import io.smallrye.reactive.messaging.kafka.KafkaConsumer;
import io.smallrye.reactive.messaging.kafka.impl.ReactiveKafkaConsumer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jboss.logging.Logger;

/**
 * Takes this worker out of the consumer groups that bring new work. The broker then gives their partitions to another
 * worker, and with them each record that this one read and did not ack.
 *
 * <p>A pause would not do: a paused channel keeps its partition, and a record that waits in it ages until the channel
 * fails. The close commits what was acked, so nothing must be waited for first. A closed channel does not come back.
 */
@ApplicationScoped
public class RunChannels implements dev.codespire.kafka.FetchMonitor.Drain {

    static final List<String> OF_NEW_WORK =
            List.of(RunAckBudget.WORK_CHANNEL, RunAckBudget.REVIEW_CHANNEL, RunAckBudget.SIGN_IN_CHANNEL);

    /** A read that is under way ends within the library's poll timeout, one second. */
    private static final Duration READ_ENDS = Duration.ofSeconds(2);

    /**
     * Longer than the library needs to mark the consumer closed, which is the first thing its close does. The hold does not
     * protect the library's other calls. The close wakes the consumer, and a call that was queued behind the hold fails:
     *
     * <ul>
     *   <li>A commit. The next worker is then given a record that was acked, and its claim refuses it.</li>
     *   <li>The question for the saved place, which comes with the first record since the partition was assigned. The
     *       library then calls the channel failed for good. {@link LeftChannelsAreNoFailure} keeps that out of the
     *       liveness. The record is not lost, and the drain goes on.</li>
     * </ul>
     *
     * <p>Both can be queued during the read that is under way when the hold is asked for, so for about a second and not
     * only for the time of the hold.
     */
    private static final Duration HOLD = Duration.ofMillis(20);

    private static final Logger LOG = Logger.getLogger(RunChannels.class);

    @Inject
    KafkaClientService clients;

    /** A test holds longer, so that a slow host cannot end the hold before the close. */
    Duration hold = HOLD;

    private final Set<String> left = ConcurrentHashMap.newKeySet();

    /** Never throws: a channel that cannot be left must not keep the others, or the rest of the drain. */
    void leaveAll() {
        for (String channel : OF_NEW_WORK) {
            try {
                leave(channel);
            } catch (TimeoutException late) {
                LOG.infof("%s is still closing; the broker gives its partitions away when that ends", channel);
            } catch (RuntimeException failure) {
                // It stays in left: the library marks its consumer closed before anything that can fail, and reads no more.
                LOG.errorf(failure, "%s did not close cleanly; this worker reads nothing more from it, and the broker may give"
                        + " its partitions away only after a while", channel);
            }
        }
    }

    /** Whether this worker closed the channel itself, or closes it now. Nothing that it reports after that is a failure. */
    @Override
    public boolean hasLeft(String channel) {
        return left.contains(channel);
    }

    /** Serialize just the local seek with the leave marker. Never hold this lock over a broker lookup or close. */
    @Override
    public boolean refreshIfActive(String channel, Runnable seek) {
        synchronized (left) {
            if (hasLeft(channel)) {
                return false;
            }
            seek.run();
            return true;
        }
    }

    /** The channel does not exist when its lane is off ({@link BuildLane}). */
    void leave(String channel) {
        KafkaConsumer<Object, Object> consumer = clients.getConsumer(channel);
        if (consumer == null) {
            return;
        }
        // The public interface has no close. LeaveGroupTest holds this against the version in use.
        ReactiveKafkaConsumer<?, ?> reader = (ReactiveKafkaConsumer<?, ?>) consumer;
        holdItsReads(reader);
        synchronized (left) {
            left.add(channel); // Before the close: a call that it breaks may fail at once.
        }
        reader.close();
        LOG.infof("%s is closed: this worker left its consumer group", channel);
    }

    /**
     * The library looks whether its consumer is closed, and then queues the next read. A close between the two makes that
     * read fail, and the library then calls the channel failed. Both steps run on the polling thread, so the close
     * comes while that thread is held.
     */
    private void holdItsReads(ReactiveKafkaConsumer<?, ?> reader) {
        CountDownLatch held = new CountDownLatch(1);
        reader.runOnPollingThread(client -> {
            held.countDown();
            pause(hold);
        }).subscribe().with(done -> { }, closedAlready -> held.countDown());
        try {
            held.await(READ_ENDS.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void pause(Duration time) {
        try {
            Thread.sleep(time);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
