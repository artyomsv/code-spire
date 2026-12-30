package dev.codespire.orchestrator.work;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.jboss.logging.Logger;

/**
 * Runs check repairs beside the review sweep. Reading why checks failed can take 20 seconds and more for each item, and
 * the sweep observes every posted review in turn, so it only offers a check read here and goes on. At most {@link #WORKERS}
 * requests are read at once, and one round at most once in {@link #RETRY}. A request that finds no free worker is offered
 * again by the next sweep.
 */
@ApplicationScoped
public class WorkReviewCheckQueue {
    static final int WORKERS = 2;
    static final Duration RETRY = Duration.ofMinutes(1);
    private static final Logger LOG = Logger.getLogger(WorkReviewCheckQueue.class);

    @Inject WorkReviewCheckRepairs repairs;
    @Inject WorkClock clock;
    private final Semaphore workers = new Semaphore(WORKERS);
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private final Map<String, Instant> nextTry = new ConcurrentHashMap<>();

    /** @return whether a worker took the skip now */
    boolean offer(WorkReviewCheckRepairs.Skip skip) {
        return offer(skip, () -> repairs.repair(skip));
    }

    synchronized boolean offer(WorkReviewCheckRepairs.Skip skip, Runnable read) {
        Instant now = clock.now();
        nextTry.values().removeIf(at -> !at.isAfter(now));
        // The attempt and the round: a recheck or a new skip of the same item is a new question.
        String key = skip.item().progress().attemptId() + ":" + skip.observed().round();
        if (nextTry.containsKey(key) || running.contains(key) || !workers.tryAcquire()) return false;
        running.add(key);
        nextTry.put(key, now.plus(RETRY));
        Thread.ofVirtual().name("review-check-repair").start(() -> run(key, skip, read));
        return true;
    }

    private void run(String key, WorkReviewCheckRepairs.Skip skip, Runnable read) {
        try {
            read.run();
        } catch (RuntimeException failure) {
            // The type only: a forge error can quote its response.
            LOG.warnf("work item %s: the checks of its review could not be handled (%s); tried again in %d s",
                    skip.item().workItemId(), failure.getClass().getSimpleName(), RETRY.toSeconds());
        } finally {
            running.remove(key);
            workers.release();
        }
    }
}
