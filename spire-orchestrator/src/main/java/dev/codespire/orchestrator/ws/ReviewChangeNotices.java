package dev.codespire.orchestrator.ws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.websockets.next.OpenConnections;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Tells every open reviews list which reviews changed, as {@code {"changed":[ids]}}, at most once per
 * {@value #BATCH_MS} ms. A screen that shows one page cannot tell whether a changed row belongs on it, so it is told
 * only that something changed and reads its page again (the work-item feed works the same way).
 *
 * <p>{@link #changed} is called from every review write, on many consumer threads at once.
 */
@ApplicationScoped
public class ReviewChangeNotices {

    public static final String ENDPOINT_ID = "reviews";
    static final long BATCH_MS = 250;

    private static final Logger LOG = Logger.getLogger(ReviewChangeNotices.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    @Inject
    OpenConnections connections;

    private final Object lock = new Object();
    private Set<String> pending = new TreeSet<>();
    private boolean scheduled;
    private ScheduledExecutorService scheduler;
    private Consumer<String> sender;

    public ReviewChangeNotices() {
    }

    /** For tests: the frames go to {@code sender}, and {@code scheduler} decides when a window ends. */
    ReviewChangeNotices(Consumer<String> sender, ScheduledExecutorService scheduler) {
        this.sender = sender;
        this.scheduler = scheduler;
    }

    @PostConstruct
    void start() {
        scheduler = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("review-notices").factory());
        sender = this::sendToOpenLists;
    }

    @PreDestroy
    void stop() {
        scheduler.shutdownNow();
    }

    /**
     * Names a review whose list row may have changed; the first name in a window starts the window. Never throws: it
     * runs after a committed write, and a notice that cannot go out (the app is stopping) must not fail that write.
     */
    public void changed(String reviewId) {
        synchronized (lock) {
            pending.add(reviewId);
            if (scheduled) {
                return;
            }
            scheduled = true;
        }
        try {
            scheduler.schedule(this::flush, BATCH_MS, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopping) {
            synchronized (lock) {
                scheduled = false;
            }
            LOG.debugf("Review notice for %s not scheduled: the notice timer has stopped", reviewId);
        }
    }

    void flush() {
        Set<String> batch;
        synchronized (lock) {
            batch = pending;
            pending = new TreeSet<>();
            scheduled = false;
        }
        if (batch.isEmpty()) {
            return;
        }
        try {
            sender.accept(frame(batch));
        } catch (RuntimeException failed) {
            // The timer thread must outlive one bad send, or every later window is lost; an open list re-reads on its
            // next notice or reconnect.
            LOG.warnf(failed, "Review notices for %d reviews not sent", batch.size());
        }
    }

    static String frame(Set<String> reviewIds) {
        try {
            return JSON.writeValueAsString(Map.of("changed", reviewIds));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A set of review ids could not be written as JSON", e);
        }
    }

    private void sendToOpenLists(String frame) {
        connections.findByEndpointId(ENDPOINT_ID).forEach(connection -> connection.sendText(frame).subscribe()
                .with(sent -> { }, failure -> LOG.debugf("Review notice not sent: %s", failure.getMessage())));
    }
}
