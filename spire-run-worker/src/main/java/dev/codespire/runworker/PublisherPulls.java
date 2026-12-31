package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand.PublishWorkRun;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.PublisherImages.Fetch;
import dev.codespire.secrets.WithoutText;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/** One local fetch per runtime and exact image. No permit, publisher or store passes to the background task. */
@ApplicationScoped
public class PublisherPulls {
    private static final Logger LOG = Logger.getLogger(PublisherPulls.class);

    enum Decision { PRESENT, DECLINE, FAILED, INSPECTION_FAILED }

    private record Local(PublisherImages runtime, String image) {
        @Override public boolean equals(Object other) {
            return other instanceof Local key && runtime == key.runtime && image.equals(key.image);
        }

        @Override public int hashCode() {
            return 31 * System.identityHashCode(runtime) + image.hashCode();
        }
    }

    private record Pull(UUID id, long started) {
        boolean expired() {
            return System.nanoTime() - started >= PublisherPullRows.LIMIT.toNanos();
        }
    }

    private final ConcurrentHashMap<Local, Pull> active = new ConcurrentHashMap<>();
    private final PublisherPullRows rows;
    private final WorkInHand work;
    private final ExecutorService executor;

    @Inject
    PublisherPulls(DataSource source, WorkInHand work) {
        this.rows = new PublisherPullRows(source);
        this.work = work;
        this.executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("publisher-image-", 0).factory());
    }

    Decision inspect(PublisherImages runtime, PublishWorkRun request, String image) {
        return switch (runtime.inspectPublisherImage(image)) {
            case PRESENT -> Decision.PRESENT;
            case ABSENT -> failure(request, image).isPresent() ? Decision.FAILED : Decision.DECLINE;
            case INSPECTION_FAILED -> Decision.INSPECTION_FAILED;
        };
    }

    Optional<PublisherPullRows.Generation> current(PublishWorkRun request, String image) {
        return rows.current(request, image);
    }

    boolean restored(PublishWorkRun request, String image, UUID generation) {
        return rows.restored(request, image, generation);
    }

    /** Only a successful claim may act on this answer. */
    Optional<Fetch> failure(PublishWorkRun request, String image) {
        return rows.failure(request, image);
    }

    /** True only for a newly committed decline. Report it through the usual decline outbox. */
    boolean decline(PublisherImages runtime, PublishWorkRun request, String image) {
        Local key = new Local(runtime, image);
        Pull candidate = new Pull(UUID.randomUUID(), System.nanoTime());
        AtomicReference<PublisherPullRows.Decline> result = new AtomicReference<>();
        Pull registered = active.compute(key, (ignored, previous) -> {
            Pull pull = previous == null || previous.expired() ? candidate : previous;
            result.set(rows.decline(request, image, pull.id()));
            return result.get() == PublisherPullRows.Decline.REGISTERED ? pull : previous;
        });
        if (registered == candidate) {
            schedule(key, candidate);
        }
        return result.get() != PublisherPullRows.Decline.REFUSED;
    }

    private void schedule(Local key, Pull pull) {
        try {
            executor.execute(() -> {
                if (!work.during("publisher image " + pull.id(), () -> fetch(key, pull))) {
                    complete(key, pull, Fetch.INTERRUPTED);
                }
            });
        } catch (RejectedExecutionException stopped) {
            complete(key, pull, Fetch.INTERRUPTED);
        }
    }

    private void fetch(Local key, Pull pull) {
        Fetch outcome;
        try {
            outcome = pull.expired() ? Fetch.TIMED_OUT : key.runtime().fetchPublisherImage(key.image());
        } catch (RuntimeException ignored) {
            outcome = Fetch.PULL_FAILED;
        }
        complete(key, pull, outcome);
    }

    private void complete(Local key, Pull pull, Fetch outcome) {
        // remove waits for any registration in compute to commit. Later callers cannot join this generation.
        active.remove(key, pull);
        save(pull.id(), outcome);
    }

    void save(UUID generation, Fetch outcome) {
        boolean interrupted = Thread.interrupted();
        try {
            rows.complete(generation, outcome);
        } catch (IllegalStateException unavailable) {
            LOG.warnf(WithoutText.of(unavailable), "Could not save publisher image readiness for pull %s."
                    + " The original pull deadline still applies.", generation);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
