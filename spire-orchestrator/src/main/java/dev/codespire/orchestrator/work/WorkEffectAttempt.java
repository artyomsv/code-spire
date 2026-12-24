package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkSourceException;
import dev.codespire.worksource.WriteBoundary;
import io.quarkus.narayana.jta.QuarkusTransaction;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/** One bounded call to the tracker for a row of {@link WorkSourceEffects}, and the way back for a row that was never sent. */
final class WorkEffectAttempt {
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private WorkEffectAttempt() {}

    /** @param queued the encrypted words as they were queued, before the claim settled them */
    record Unsent(UUID id, String itemId, boolean draft, byte[] queued) {}

    static <T> T bounded(Callable<T> call) { return bounded(call, TIMEOUT); }

    /** Every failure means an unknown outcome, except one that came before the write: a failed read, or no answer to one in time. */
    static <T> T bounded(Callable<T> call, Duration timeout) {
        WriteBoundary boundary = new WriteBoundary();
        FutureTask<T> task = new FutureTask<>(() -> boundary.call(call));
        Thread.ofVirtual().start(task);
        try { return task.get(timeout.toMillis(), TimeUnit.MILLISECONDS); }
        catch (Exception failure) {
            // Before the cancel: a read that ends now must not go on to the write.
            WorkSourceException outcome = boundary.stopWaiting();
            task.cancel(true);
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            if (failure instanceof ExecutionException && failure.getCause() instanceof WorkSourceException known && known.nothingWritten()) throw known;
            throw outcome;
        }
    }

    /**
     * No write was sent and none will be, so the claimed row is pending again, with the words as they were queued:
     * the next claim decides again whether its decision still stands. A takeover meanwhile passed over the claimed row,
     * so a draft comment is refused here as {@link WorkItemStore} refuses a pending one.
     */
    static void release(DataSource dataSource, WorkItemStore store, Unsent row) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, row.itemId());
                boolean held = row.draft() && Set.of("suspended", "retired").contains(store.load(row.itemId()).workflowStatus());
                try (PreparedStatement ps = c.prepareStatement("UPDATE work_tracker_outbox SET state=?,payload=?,reason=?,checked_at=now() WHERE effect_id=? AND state='uncertain'")) {
                    ps.setString(1, held ? "refused" : "pending");
                    ps.setBytes(2, row.queued());
                    ps.setString(3, held ? "work_item_invalidated" : null);
                    ps.setObject(4, row.id());
                    ps.executeUpdate();
                }
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }
}
