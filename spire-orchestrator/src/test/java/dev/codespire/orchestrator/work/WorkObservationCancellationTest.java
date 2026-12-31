package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSource;
import dev.codespire.worksource.WorkSourceException;
import io.quarkus.test.junit.QuarkusTest;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkObservationCancellationTest extends WorkFixture {
    private final CompletableFuture<Thread> blocked = new CompletableFuture<>();
    private final CompletableFuture<Void> release = new CompletableFuture<>();
    private final AtomicInteger calls = new AtomicInteger();

    @Test
    void cancellationBeforeTheTicketAnswersPreventsProbeDispatch() throws Exception {
        try {
            var result = WorkEvidence.closureOnly(() -> trackerBlockedOn(1), issue);
            assertEquals(1, result.reading().requests());
            assertEquals("tracker_unavailable", assertInstanceOf(WorkEvidence.class, result).failure());
        } finally {
            releaseWorker();
        }
        assertEquals(1, calls.get(), "only the ticket was requested");
        assertEquals(0, sourceRefusals());
    }

    @Test
    void aLateListRefusalStillHidesTheSource() throws Exception {
        var result = cancelDuring(() -> trackerBlockedOn(2));
        assertEquals(2, result.reading().requests());
        assertEquals(WorkTitleAccess.Check.INCONCLUSIVE, result.reading().access().check());
        assertEquals(1, sourceRefusals());
    }

    @Test
    void anOpeningRefusalIsKnownBeforeItsVisibilityWriteCompletes() throws Exception {
        var access = new WorkTitleAccess();
        access.dataSource = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> connection());
        var current = sources.get(source).orElseThrow();
        var result = cancelDuring(() -> access.watched(current, this::refuseOpening));
        assertEquals(WorkTitleAccess.Access.OPEN_REFUSED, result.reading().access());
        assertEquals(0, result.reading().requests());
        assertEquals(1, sourceRefusals());
    }

    private WorkSource refuseOpening() {
        throw new WorkSourceException("TEST-refused", true);
    }

    private java.sql.Connection connection() throws java.sql.SQLException {
        if (calls.incrementAndGet() == 2) block(); // First connection reads the clock.
        return dataSource.getConnection();
    }

    private WorkSource trackerBlockedOn(int request) {
        var tracker = new SlowTracker(issue);
        tracker.refuses = true;
        tracker.meanwhile = () -> blockOn(request);
        var access = new WorkTitleAccess();
        access.dataSource = dataSource;
        return access.watched(sources.get(source).orElseThrow(), () -> tracker);
    }

    private void blockOn(int request) {
        if (calls.incrementAndGet() == request) block();
    }

    private void block() {
        blocked.complete(Thread.currentThread());
        release.join();
        Thread.interrupted(); // Simulate a tracker that ignored the interruption.
    }

    private WorkObservation cancelDuring(Supplier<WorkSource> opening) throws Exception {
        var task = new FutureTask<>(() -> WorkEvidence.closureOnly(opening, issue));
        Thread caller = Thread.ofVirtual().start(task);
        try {
            blocked.get(5, TimeUnit.SECONDS);
            caller.interrupt();
            return task.get(5, TimeUnit.SECONDS);
        } finally {
            releaseWorker();
        }
    }

    private void releaseWorker() throws Exception {
        release.complete(null);
        assertTrue(blocked.get(5, TimeUnit.SECONDS).join(Duration.ofSeconds(5)));
    }

    private long sourceRefusals() throws java.sql.SQLException {
        return count("SELECT count(*) FROM work_source WHERE id=? AND titles_refused_at > '-infinity'", source);
    }
}
