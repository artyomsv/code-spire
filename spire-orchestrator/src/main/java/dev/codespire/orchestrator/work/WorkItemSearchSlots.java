package dev.codespire.orchestrator.work;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * How many searches of the Work items list run at the same time (artyomsv/code-spire#644). Each one holds a database
 * connection while it decrypts every item that the filters select, and one change notice repeats the search of every open
 * screen, so without a limit they could take all the connections. A search waits here before it has a connection.
 */
@ApplicationScoped
class WorkItemSearchSlots {
    static final int SEARCHES = 4;
    static final String BUSY = "Too many searches run at the moment. Try again in a few seconds.";
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(3);

    private final Semaphore free = new Semaphore(SEARCHES, true);
    private final Duration wait;

    WorkItemSearchSlots() {
        this(LONGEST_WAIT);
    }

    WorkItemSearchSlots(Duration wait) {
        this.wait = wait;
    }

    /** @throws ServiceUnavailableException when no other search ends in time; the same request may be sent again */
    <T> T run(Supplier<T> search) {
        if (!acquired()) throw new ServiceUnavailableException(Response.status(Response.Status.SERVICE_UNAVAILABLE)
                .header("Retry-After", LONGEST_WAIT.toSeconds()).type(MediaType.TEXT_PLAIN_TYPE).entity(BUSY).build());
        try {
            return search.get();
        } finally {
            free.release();
        }
    }

    private boolean acquired() {
        try {
            return free.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
